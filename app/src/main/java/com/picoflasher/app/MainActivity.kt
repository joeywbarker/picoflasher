package com.picoflasher.app

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private lateinit var usbManager: UsbManager
    private lateinit var deviceDot: View
    private lateinit var deviceTitle: TextView
    private lateinit var deviceStatus: TextView
    private lateinit var deviceDetected: TextView
    private lateinit var boardSpinner: Spinner
    private lateinit var bootHint: TextView
    private lateinit var fileTitle: TextView
    private lateinit var fileStatus: TextView
    private lateinit var banner: LinearLayout
    private lateinit var bannerTitle: TextView
    private lateinit var bannerDetail: TextView
    private lateinit var logView: TextView
    private lateinit var rebootButton: Button
    private lateinit var flashButton: Button
    private lateinit var chooseButton: Button
    private lateinit var progressBar: ProgressBar
    private lateinit var progressText: TextView

    private val worker = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private var current: DeviceInfo? = null
    private var detection: Detection? = null
    private var firmware: Uf2File? = null
    private var firmwareName: String? = null
    private var busy = false
    private var autoFlash = false
    private var pendingAction: ((UsbDevice) -> Unit)? = null
    private val askedPermissionFor = mutableSetOf<String>()

    private val selectedBoard: Board? get() = boardSpinner.selectedItem as? Board

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    val device = intent.usbDevice()
                    val action = pendingAction
                    pendingAction = null
                    if (granted && device != null) action?.invoke(device) else log("USB permission denied.")
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> { log("Device connected."); refreshDevice() }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> { log("Device disconnected or rebooting."); refreshDevice() }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager

        deviceDot = findViewById(R.id.deviceDot)
        deviceTitle = findViewById(R.id.deviceTitle)
        deviceStatus = findViewById(R.id.deviceStatus)
        deviceDetected = findViewById(R.id.deviceDetected)
        boardSpinner = findViewById(R.id.boardSpinner)
        bootHint = findViewById(R.id.bootHint)
        fileTitle = findViewById(R.id.fileTitle)
        fileStatus = findViewById(R.id.fileStatus)
        banner = findViewById(R.id.banner)
        bannerTitle = findViewById(R.id.bannerTitle)
        bannerDetail = findViewById(R.id.bannerDetail)
        logView = findViewById(R.id.log)
        rebootButton = findViewById(R.id.rebootButton)
        flashButton = findViewById(R.id.flashButton)
        chooseButton = findViewById(R.id.chooseButton)
        progressBar = findViewById(R.id.progress)
        progressText = findViewById(R.id.progressText)

        setupBoardPicker()
        findViewById<Button>(R.id.scanButton).setOnClickListener { refreshDevice(verbose = true) }
        chooseButton.setOnClickListener { pickFile() }
        findViewById<Button>(R.id.codeButton).setOnClickListener {
            startActivityForResult(Intent(this, EditorActivity::class.java)
                .putExtra(EditorActivity.EXTRA_BOARD, selectedBoard?.id), REQUEST_EDITOR)
        }
        findViewById<Button>(R.id.micropythonButton).setOnClickListener { installMicroPython() }
        rebootButton.setOnClickListener { current?.let { withPermission(it.device, ::rebootToBootsel) } }
        flashButton.setOnClickListener { confirmAndFlash() }
        findViewById<TextView>(R.id.logToggle).setOnClickListener {
            val show = logView.visibility != View.VISIBLE
            logView.visibility = if (show) View.VISIBLE else View.GONE
            (it as TextView).text = if (show) "Activity log  ▾" else "Activity log  ▸"
        }

        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(usbReceiver, filter)
        }

        log("Ready. Connect a board with a USB-C OTG cable.")
        refreshDevice()
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) refreshDevice()
        if (intent?.action == ACTION_FLASH) {
            val from = intent.getStringExtra(EXTRA_SOURCE)
            log(if (from == "com.picoslot.app") "Pico Slot rebooted the board into BOOTSEL. Waiting for its boot drive…"
                else "Waiting for a board in BOOTSEL…")
            intent.data?.let { loadFirmware(it) }
            waitForBootDrive()
        }
        intent?.data?.let { if (intent.action == Intent.ACTION_VIEW) loadFirmware(it) }
    }

    /** After a hand-off the boot drive appears a moment later: look every 250 ms for up to 5 s. */
    private fun waitForBootDrive(tries: Int = 20) {
        refreshDevice()
        if (current?.inBootsel == true || current?.hasDrive == true) return log("Boot drive found. Choose a .uf2 file and tap Flash.")
        if (tries > 0) deviceDot.postDelayed({ if (!isDestroyed) waitForBootDrive(tries - 1) }, 250)
        else log("No boot drive yet. If the board didn't switch, hold BOOTSEL and replug it.")
    }

    override fun onDestroy() {
        unregisterReceiver(usbReceiver)
        worker.shutdown()
        super.onDestroy()
    }

    // ---- Board picker ----

    private fun setupBoardPicker() {
        val adapter = ArrayAdapter(this, R.layout.spinner_item, Boards.all)
        adapter.setDropDownViewResource(R.layout.spinner_dropdown)
        boardSpinner.adapter = adapter
        Boards.byId(prefs.getString(PREF_BOARD, null))?.let { boardSpinner.setSelection(Boards.all.indexOf(it)) }
        boardSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val board = Boards.all[position]
                prefs.edit().putString(PREF_BOARD, board.id).apply()
                bootHint.text = "To flash by hand: hold ${board.bootButton} while plugging in. " +
                    "If the board has a RESET button, you can instead hold ${board.bootButton}, tap RESET, then let go."
                updateCheck()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun selectBoard(board: Board) {
        val i = Boards.all.indexOf(board)
        if (i >= 0 && boardSpinner.selectedItemPosition != i) boardSpinner.setSelection(i)
    }

    // ---- Device ----

    private fun refreshDevice(verbose: Boolean = false) {
        val info = PicoDevices.findBest(usbManager)
        val previous = current
        current = info
        if (info == null) {
            setDot(R.color.idle)
            deviceTitle.text = "Waiting for a board"
            deviceStatus.text = getString(R.string.no_device)
        } else {
            setDot(if (info.inBootsel || info.hasDrive) R.color.ok else R.color.note)
            deviceTitle.text = if (info.inBootsel) "${info.chip.label.substringBefore(" (")} boot drive" else info.title
            deviceStatus.text = "${info.modeText}\n${info.chip.label} · %04X:%04X".format(info.device.vendorId, info.device.productId)
            if (previous?.device?.deviceName != info.device.deviceName) identify(info)
        }
        showDetection()
        if (autoFlash && !busy && firmware != null && info != null && (info.inBootsel || info.hasDrive)) {
            autoFlash = false
            log("Board is in BOOTSEL. Flashing the compiled firmware…")
            confirmAndFlash()
        }
        if (verbose) {
            val list = usbManager.deviceList.values
            log(if (list.isEmpty()) "No USB devices seen. Check the OTG adapter (some phones need OTG turned on in Settings)."
                else "USB devices: " + list.joinToString { "%04X:%04X".format(it.vendorId, it.productId) })
            info?.let { identify(it) }
        }
        updateCheck()
    }

    /** Works out which board is connected, asking for USB access first if that's needed. */
    private fun identify(info: DeviceInfo) {
        if (info.inBootsel && !usbManager.hasPermission(info.device)) {
            if (askedPermissionFor.add(info.device.deviceName)) withPermission(info.device) { identify(info) }
            return
        }
        worker.execute {
            val found = PicoDevices.identify(usbManager, info)
            runOnUiThread {
                if (found != null) {
                    detection = found
                    log("Detected ${found.board.name} from the ${found.how}.")
                    found.firmware?.let { log("Current firmware: ${it.summary()}") }
                    selectBoard(found.board)
                } else if (info.inBootsel && detection?.board?.chip != info.chip) {
                    detection = null
                }
                showDetection()
                updateCheck()
            }
        }
    }

    private fun showDetection() {
        val d = detection
        if (d == null || current == null) {
            deviceDetected.visibility = View.GONE
        } else {
            deviceDetected.visibility = View.VISIBLE
            deviceDetected.text = "Looks like a ${d.board.name} (from the ${d.how})."
        }
    }

    private fun setDot(colorRes: Int) {
        val bg = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(getColor(colorRes)) }
        deviceDot.background = bg
    }

    private fun updateButtons() {
        val d = current
        rebootButton.isEnabled = !busy && d?.canRebootToBootsel == true
        flashButton.isEnabled = !busy && firmware != null && (d?.inBootsel == true || d?.hasDrive == true)
        chooseButton.isEnabled = !busy
        findViewById<Button>(R.id.micropythonButton).isEnabled = !busy
        boardSpinner.isEnabled = !busy
        flashButton.text = when {
            busy -> "Working…"
            firmware == null -> "Choose a firmware file"
            d == null -> "Connect a board"
            !(d.inBootsel || d.hasDrive) -> "Put the board in BOOTSEL"
            else -> getString(R.string.flash)
        }
    }

    // ---- Compatibility ----

    private fun currentCheck(): Compatibility? {
        val uf2 = firmware ?: return null
        return Compatibility.check(uf2, firmwareName, selectedBoard, current?.chip ?: Chip.UNKNOWN)
    }

    private fun updateCheck() {
        val c = currentCheck()
        if (c == null) {
            banner.visibility = View.GONE
        } else {
            banner.visibility = View.VISIBLE
            val color = getColor(when (c.level) {
                Compatibility.Level.OK -> R.color.ok
                Compatibility.Level.NOTE -> R.color.note
                Compatibility.Level.WARN -> R.color.warn
                Compatibility.Level.DANGER -> R.color.danger
            })
            banner.background = GradientDrawable().apply {
                cornerRadius = 16 * resources.displayMetrics.density
                setColor(Color.argb(28, Color.red(color), Color.green(color), Color.blue(color)))
                setStroke((1 * resources.displayMetrics.density).toInt().coerceAtLeast(1), color)
            }
            val icon = when (c.level) {
                Compatibility.Level.OK -> "✓"
                Compatibility.Level.NOTE -> "ℹ"
                else -> "⚠"
            }
            bannerTitle.text = "$icon  ${c.title}"
            bannerTitle.setTextColor(color)
            bannerDetail.text = c.detail
        }
        updateButtons()
    }

    private fun confirmAndFlash() {
        val device = current?.device ?: return
        val c = currentCheck() ?: return
        if (!c.needsConfirm) {
            withPermission(device, ::flash)
            return
        }
        val board = selectedBoard?.name ?: "your board"
        AlertDialog.Builder(this)
            .setTitle(c.title)
            .setMessage("${c.detail}\n\nFlashing the wrong firmware won't damage the board, and you can always re-flash " +
                "the right one from BOOTSEL. Flash this file to $board anyway?")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Flash anyway") { _, _ -> withPermission(device, ::flash) }
            .show()
    }

    // ---- File picking ----

    private fun pickFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*" // .uf2 has no registered MIME type
        }
        startActivityForResult(intent, REQUEST_PICK_FILE)
    }

    @Deprecated("Platform API; this app avoids AndroidX on purpose")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_PICK_FILE && resultCode == RESULT_OK) data?.data?.let { loadFirmware(it) }
        if (requestCode == REQUEST_EDITOR && resultCode == RESULT_OK &&
            data?.getBooleanExtra(EditorActivity.EXTRA_INSTALL_MICROPYTHON, false) == true) installMicroPython()
        if (requestCode == REQUEST_EDITOR && resultCode == RESULT_OK) data?.data?.let {
            loadFirmware(it, autoFlash = data.getBooleanExtra(EditorActivity.EXTRA_AUTOFLASH, false))
        }
    }

    /** After compiling: get the board into BOOTSEL if needed, then flash without more taps. */
    private fun startAutoFlash() {
        val d = current
        when {
            d == null -> log("Compiled. Connect the board and it will flash automatically.")
            d.inBootsel || d.hasDrive -> { autoFlash = false; confirmAndFlash() }
            d.canRebootToBootsel -> { log("Compiled. Switching the board to BOOTSEL…"); withPermission(d.device, ::rebootToBootsel) }
            else -> log("Compiled. Hold ${selectedBoard?.bootButton ?: "BOOT"} and replug the board; it will flash automatically.")
        }
    }

    /** One tap: download the right MicroPython for the selected board, then flash it like a compiled sketch. */
    private fun installMicroPython() {
        if (busy) return
        val board = selectedBoard
        val chip = current?.chip ?: Chip.UNKNOWN
        log("Getting MicroPython for ${board?.name ?: "your board"}…")
        fileTitle.text = "MicroPython"
        fileStatus.text = "Downloading from micropython.org…"
        worker.execute {
            try {
                val file = MicroPythonFirmware.download(board, chip, cacheDir) { msg -> runOnUiThread { fileStatus.text = msg; log(msg) } }
                runOnUiThread { loadFirmware(Uri.fromFile(file), autoFlash = true) }
            } catch (e: Exception) {
                runOnUiThread {
                    fileTitle.text = getString(R.string.no_file)
                    fileStatus.text = e.message ?: "Could not download MicroPython."
                    log(fileStatus.text.toString())
                }
            }
        }
    }

    private fun loadFirmware(uri: Uri, autoFlash: Boolean = false) {
        this.autoFlash = autoFlash
        val name = displayName(uri)
        worker.execute {
            try {
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw IllegalArgumentException("Could not read the file.")
                val uf2 = Uf2File.parse(bytes)
                val info = uf2.binaryInfo // parse off the UI thread
                runOnUiThread {
                    firmware = uf2
                    firmwareName = name
                    fileTitle.text = name
                    val built = Compatibility.fileBoard(uf2, name)?.first?.name
                    fileStatus.text = buildString {
                        append("${uf2.payloadBytes / 1024} KB · ${uf2.familyNames()}")
                        append("\nBuilt for: ${built ?: info?.board ?: "unknown board"}")
                        info?.programName?.let { append("\nProgram: $it${info.version?.let { v -> " $v" } ?: ""}") }
                    }
                    log("Loaded $name (${info?.summary() ?: "no embedded details"}).")
                    updateCheck()
                    if (this.autoFlash) startAutoFlash()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    firmware = null
                    fileTitle.text = getString(R.string.no_file)
                    fileStatus.text = e.message ?: "Could not load the file."
                    log("Could not load $name: ${e.message}")
                    updateCheck()
                }
            }
        }
    }

    private fun displayName(uri: Uri): String =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: uri.lastPathSegment ?: "firmware.uf2"

    // ---- USB actions ----

    private fun withPermission(device: UsbDevice, action: (UsbDevice) -> Unit) {
        if (usbManager.hasPermission(device)) {
            action(device)
            return
        }
        pendingAction = action
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(packageName)
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        usbManager.requestPermission(device, PendingIntent.getBroadcast(this, 0, intent, flags))
    }

    private fun rebootToBootsel(device: UsbDevice) {
        runBusy("Asking the board to enter BOOTSEL…") {
            val msg = PicoDevices.rebootToBootsel(usbManager, device)
            "$msg Wait for the boot drive to appear, then allow USB access if asked."
        }
    }

    /** The write runs in [FlashService] (foreground + wake lock), so the screen or an app switch can't cut it off. */
    private fun flash(device: UsbDevice) {
        val uf2 = firmware ?: return
        if (FlashService.running) return log("A flash is already running.")
        startBusy("Flashing $firmwareName to ${selectedBoard?.name ?: "board"}…")
        FlashService.run(this, FlashService.Job(
            title = "Flashing ${firmwareName ?: "firmware"}",
            work = { progress -> PicoDevices.flash(usbManager, device, uf2, { msg -> runOnUiThread { log(msg) } }, progress) },
            onProgress = { p ->
                runOnUiThread {
                    progressBar.progress = (p * 1000).toInt()
                    progressText.text = "${(p * 100).toInt()}%"
                }
            },
            onDone = { result -> runOnUiThread { finishBusy(result) } },
        ))
    }

    private fun runBusy(start: String, work: () -> String) {
        startBusy(start)
        worker.execute {
            val result = try { work() } catch (e: Exception) { "Error: ${e.message}" }
            runOnUiThread { finishBusy(result) }
        }
    }

    private fun startBusy(start: String) {
        busy = true
        progressBar.progress = 0
        progressText.text = ""
        updateButtons()
        log(start)
    }

    private fun finishBusy(result: String) {
        if (isDestroyed) return
        busy = false
        log(result)
        progressText.text = if (result.startsWith("Error")) "Failed. See the log below." else "Done"
        refreshDevice()
    }

    private fun log(msg: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        logView.append("$time  $msg\n")
    }

    private fun Intent.usbDevice(): UsbDevice? =
        if (Build.VERSION.SDK_INT >= 33) getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        else @Suppress("DEPRECATION") getParcelableExtra(UsbManager.EXTRA_DEVICE)

    companion object {
        private const val ACTION_USB_PERMISSION = "com.picoflasher.app.USB_PERMISSION"
        /** Launch intent other apps (Pico Slot) use to hand a board over after sending it to BOOTSEL. */
        const val ACTION_FLASH = "com.picoflasher.action.FLASH"
        const val EXTRA_SOURCE = "source"
        private const val REQUEST_PICK_FILE = 1
        private const val REQUEST_EDITOR = 2
        private const val PREF_BOARD = "board"
    }
}
