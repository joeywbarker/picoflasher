package com.picoflasher.app

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.method.ScrollingMovementMethod
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import java.io.File
import java.util.concurrent.Executors

/** Code editor: Arduino sketches compiled to UF2 in the cloud, or MicroPython sent straight to the board. */
class EditorActivity : Activity() {

    private lateinit var usbManager: UsbManager
    private lateinit var code: EditText
    private lateinit var project: EditText
    private lateinit var console: TextView
    private lateinit var primary: Button
    private lateinit var modeArduino: TextView
    private lateinit var modePython: TextView
    private lateinit var pythonRow: View
    private lateinit var sendRow: View
    private lateinit var sendText: EditText
    /** Repo path of the file open in the editor, if it came from GitHub. */
    private var repoPath: String? = null

    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private val worker = Executors.newSingleThreadExecutor()
    private var mode = CodeMode.ARDUINO
    private var board: Board? = null
    private var busy = false
    private var pendingUsb: ((UsbDevice) -> Unit)? = null
    @Volatile private var python: MicroPython? = null

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            val action = pendingUsb
            pendingUsb = null
            if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) && device != null) action?.invoke(device)
            else say("USB permission denied.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_editor)
        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
        code = findViewById(R.id.code)
        project = findViewById(R.id.project)
        console = findViewById(R.id.console)
        primary = findViewById(R.id.primary)
        modeArduino = findViewById(R.id.modeArduino)
        modePython = findViewById(R.id.modePython)
        pythonRow = findViewById(R.id.pythonRow)
        sendRow = findViewById(R.id.sendRow)
        sendText = findViewById(R.id.sendText)
        console.movementMethod = ScrollingMovementMethod()

        board = Boards.byId(intent.getStringExtra(EXTRA_BOARD))
        findViewById<TextView>(R.id.boardLine).text = board?.let { "for ${it.name}" } ?: "Pick a board on the main screen first"

        findViewById<View>(R.id.back).setOnClickListener { finish() }
        findViewById<View>(R.id.settings).setOnClickListener { showSettings() }
        findViewById<View>(R.id.templates).setOnClickListener { pickTemplate() }
        modeArduino.setOnClickListener { switchMode(CodeMode.ARDUINO) }
        modePython.setOnClickListener { switchMode(CodeMode.MICROPYTHON) }
        primary.setOnClickListener { if (mode == CodeMode.ARDUINO) compile() else withSerial { runPython(it) } }
        findViewById<View>(R.id.save).setOnClickListener { withSerial { savePython(it) } }
        findViewById<View>(R.id.stop).setOnClickListener { stopPython() }
        findViewById<View>(R.id.send).setOnClickListener { withSerial { sendLine(it) } }
        findViewById<View>(R.id.openRepo).setOnClickListener { repoMenu() }
        findViewById<View>(R.id.getMicroPython).setOnClickListener {
            say("Download the MicroPython .uf2 for your board, then flash it from the main screen.")
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://micropython.org/download/?port=rp2")))
        }

        val filter = IntentFilter(ACTION_USB_PERMISSION)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(permissionReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(permissionReceiver, filter)

        switchMode(CodeMode.values().getOrNull(prefs.getInt(PREF_MODE, 0)) ?: CodeMode.ARDUINO)
    }

    override fun onPause() {
        saveLocal()
        super.onPause()
    }

    override fun onDestroy() {
        unregisterReceiver(permissionReceiver)
        worker.execute { python?.close(); python = null }
        worker.shutdown()
        super.onDestroy()
    }

    // ---- Modes, files, templates ----

    private fun projectName() = project.text.toString().ifBlank { "sketch" }

    private fun localFile(m: CodeMode = mode, name: String = projectName()) =
        File(File(filesDir, "code").apply { mkdirs() }, "$name.${m.ext}")

    private fun saveLocal() {
        if (mode == CodeMode.ARDUINO) prefs.edit().putString(PREF_PROJECT, projectName()).apply()
        localFile().writeText(code.text.toString())
    }

    private fun switchMode(m: CodeMode) {
        if (::code.isInitialized && code.text.isNotEmpty()) saveLocal()
        mode = m
        prefs.edit().putInt(PREF_MODE, m.ordinal).apply()
        val active = getColor(R.color.text)
        val dim = getColor(R.color.text_dim)
        modeArduino.setTextColor(if (m == CodeMode.ARDUINO) active else dim)
        modePython.setTextColor(if (m == CodeMode.MICROPYTHON) active else dim)
        modeArduino.setBackgroundResource(if (m == CodeMode.ARDUINO) R.drawable.bg_button_primary else 0)
        modePython.setBackgroundResource(if (m == CodeMode.MICROPYTHON) R.drawable.bg_button_primary else 0)
        pythonRow.visibility = if (m == CodeMode.MICROPYTHON) View.VISIBLE else View.GONE
        sendRow.visibility = pythonRow.visibility
        project.isEnabled = m == CodeMode.ARDUINO
        project.setText(if (m == CodeMode.ARDUINO) prefs.getString(PREF_PROJECT, "blink") else "main")
        val f = localFile()
        code.setText(if (f.exists()) f.readText() else Templates.forMode(m).first { it.asset == null }.code)
        updatePrimary()
        console.text = if (m == CodeMode.ARDUINO)
            "Tap Compile & flash: your code is compiled on GitHub for ${board?.name ?: "your board"} (about a minute), then flashed.\n"
        else
            "The board must be running MicroPython (tap Get MicroPython to install it). Run sends your code over USB and shows its output.\n"
    }

    private fun updatePrimary() {
        primary.isEnabled = !busy
        primary.text = when {
            busy -> "Working…"
            mode == CodeMode.ARDUINO -> "Compile & flash"
            else -> "▶  Run on board"
        }
    }

    private fun pickTemplate() {
        val list = Templates.forMode(mode)
        AlertDialog.Builder(this)
            .setTitle("Start from a template")
            .setItems(list.map { it.name }.toTypedArray()) { _, i ->
                val t = list[i]
                saveLocal()
                if (mode == CodeMode.ARDUINO) project.setText(t.project)
                code.setText(t.load(this))
                say("Loaded the ${t.name} template.")
            }
            .show()
    }

    private fun showSettings(then: (() -> Unit)? = null) {
        val view = layoutInflater.inflate(R.layout.dialog_settings, null)
        val repo = view.findViewById<EditText>(R.id.repo)
        val token = view.findViewById<EditText>(R.id.token)
        repo.setText(prefs.getString(PREF_REPO, DEFAULT_REPO))
        token.setText(prefs.getString(PREF_TOKEN, ""))
        view.findViewById<View>(R.id.tokenLink).setOnClickListener {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/settings/personal-access-tokens/new")))
        }
        AlertDialog.Builder(this)
            .setTitle("GitHub build settings")
            .setView(view)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                prefs.edit().putString(PREF_REPO, repo.text.toString().trim())
                    .putString(PREF_TOKEN, token.text.toString().trim()).apply()
                then?.invoke()
            }
            .show()
    }

    // ---- Arduino: cloud compile ----

    private fun compile() {
        val b = board ?: return say("Pick your board on the main screen first.")
        val token = prefs.getString(PREF_TOKEN, "").orEmpty()
        if (token.isBlank()) return showSettings { compile() }
        val repo = prefs.getString(PREF_REPO, DEFAULT_REPO).orEmpty()
        val name = projectName()
        val source = code.text.toString()
        saveLocal()
        setBusy(true)
        worker.execute {
            try {
                val sketchDir = repoPath?.takeIf { it.endsWith(".ino") }?.substringBeforeLast('/', "")
                    ?.takeIf { it.isNotEmpty() && it.substringAfterLast('/') == name } ?: "firmware/$name"
                val uf2 = GitHubBuilder(token, repo).build(sketchDir, source, Boards.arduinoId(b)) { say(it) }
                val out = File(cacheDir, Boards.firmwareFileName(name, b))
                out.writeBytes(uf2)
                runOnUiThread {
                    setBusy(false)
                    say("Compiled ${uf2.size / 1024} KB. Flashing…")
                    setResult(RESULT_OK, Intent().setData(Uri.fromFile(out)).putExtra(EXTRA_AUTOFLASH, true))
                    finish()
                }
            } catch (e: GitHubBuilder.BuildFailed) {
                val errors = e.log.lines().filter { it.contains("error", true) }.take(12).joinToString("\n")
                say("${e.message}\n${errors.ifBlank { e.log.takeLast(1500) }}")
                runOnUiThread { setBusy(false) }
            } catch (e: Exception) {
                say("Error: ${e.message}")
                runOnUiThread { setBusy(false) }
            }
        }
    }

    // ---- MicroPython: live ----

    private fun withSerial(action: (UsbDevice) -> Unit) {
        val device = usbManager.deviceList.values.firstOrNull { MicroPython.hasSerial(it) }
            ?: return say("No board with a USB serial port found. Is MicroPython installed and the board plugged in?")
        if (usbManager.hasPermission(device)) return action(device)
        pendingUsb = action
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        usbManager.requestPermission(device,
            PendingIntent.getBroadcast(this, 1, Intent(ACTION_USB_PERMISSION).setPackage(packageName), flags))
    }

    private fun session(device: UsbDevice): MicroPython =
        python ?: MicroPython.open(usbManager, device).also { python = it }

    private fun runPython(device: UsbDevice) {
        val src = code.text.toString()
        saveLocal()
        setBusy(true)
        say("▶ Running…")
        worker.execute {
            val result = try {
                session(device).run(src, 20_000) { out -> runOnUiThread { console.append(out) } }
            } catch (e: Exception) {
                python?.close(); python = null
                "Error: ${e.message}"
            }
            say(result)
            runOnUiThread { setBusy(false) }
        }
    }

    private fun savePython(device: UsbDevice) {
        val src = code.text.toString()
        saveLocal()
        setBusy(true)
        say("Saving as main.py…")
        worker.execute {
            val result = try {
                session(device).saveAsMain(src)
                python?.close(); python = null // the soft reset restarts the board's USB serial
                "Saved. It now runs every time the board powers up."
            } catch (e: Exception) {
                python?.close(); python = null
                "Error: ${e.message}"
            }
            say(result)
            runOnUiThread { setBusy(false) }
        }
    }

    private fun sendLine(device: UsbDevice) {
        val line = sendText.text.toString()
        if (line.isBlank()) return
        sendText.setText("")
        say("> $line")
        worker.execute {
            val reply = try { session(device).send(line) } catch (e: Exception) { python?.close(); python = null; "Error: ${e.message}" }
            if (reply.isNotBlank()) say(reply.trimEnd())
        }
    }

    // ---- GitHub files ----

    private fun builder(): GitHubBuilder? {
        val token = prefs.getString(PREF_TOKEN, "").orEmpty()
        if (token.isBlank()) { showSettings(); return null }
        return GitHubBuilder(token, prefs.getString(PREF_REPO, DEFAULT_REPO).orEmpty())
    }

    private fun repoMenu() {
        val items = mutableListOf("Open a file from GitHub")
        repoPath?.let { items += "Save to GitHub ($it)" }
        items += "Change repo or token"
        AlertDialog.Builder(this)
            .setTitle(prefs.getString(PREF_REPO, DEFAULT_REPO))
            .setItems(items.toTypedArray()) { _, i ->
                when {
                    i == 0 -> openFromRepo()
                    items[i].startsWith("Save") -> saveToRepo()
                    else -> showSettings()
                }
            }
            .show()
    }

    private fun openFromRepo() {
        val gh = builder() ?: return
        say("Listing code files…")
        worker.execute {
            try {
                val files = gh.listCodeFiles()
                runOnUiThread {
                    if (files.isEmpty()) return@runOnUiThread say("No .py or .ino files in the repo.")
                    AlertDialog.Builder(this).setTitle("Open from GitHub")
                        .setItems(files.toTypedArray()) { _, i -> loadRepoFile(gh, files[i]) }.show()
                }
            } catch (e: Exception) { say("Error: ${e.message}") }
        }
    }

    private fun loadRepoFile(gh: GitHubBuilder, path: String) {
        worker.execute {
            try {
                val text = gh.readFile(path)
                runOnUiThread {
                    saveLocal()
                    switchMode(if (path.endsWith(".py")) CodeMode.MICROPYTHON else CodeMode.ARDUINO)
                    if (path.endsWith(".ino")) project.setText(path.substringAfterLast('/').removeSuffix(".ino"))
                    code.setText(text)
                    repoPath = path
                    say("Opened $path.")
                }
            } catch (e: Exception) { say("Error: ${e.message}") }
        }
    }

    private fun saveToRepo() {
        val gh = builder() ?: return
        val path = repoPath ?: return
        val text = code.text.toString()
        say("Saving $path to GitHub…")
        worker.execute {
            try { gh.writeFile(path, text, "Update $path from Pico Flasher"); say("Saved to GitHub.") }
            catch (e: Exception) { say("Error: ${e.message}") }
        }
    }

    private fun stopPython() {
        Thread { runCatching { python?.stop() } }.start()
        say("■ Stop sent.")
    }

    private fun setBusy(b: Boolean) {
        busy = b
        updatePrimary()
    }

    private fun say(msg: String) {
        runOnUiThread { console.append("$msg\n") }
    }

    companion object {
        const val EXTRA_BOARD = "board"
        const val EXTRA_AUTOFLASH = "autoflash"
        private const val ACTION_USB_PERMISSION = "com.picoflasher.app.EDITOR_USB_PERMISSION"
        private const val PREF_MODE = "editor_mode"
        private const val PREF_PROJECT = "editor_project"
        private const val PREF_REPO = "github_repo"
        private const val PREF_TOKEN = "github_token"
        private const val DEFAULT_REPO = "joeywbarker/picoflasher"
    }
}
