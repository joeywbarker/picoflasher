package com.picoflasher.pintester

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Pico Pin Tester: drive and read any GPIO of a bare Pico from the phone, over USB.
 * Pins are shown as their printed GP labels, laid out like the board seen from above with the USB plug at the top.
 */
class MainActivity : Activity() {

    private enum class Link { NONE, BOOTSEL, TESTER, OTHER }

    private lateinit var usbManager: UsbManager
    private val worker = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())

    // Touched only on the worker thread.
    private var serial: PinSerial? = null

    // UI thread state.
    private var device: UsbDevice? = null
    private var link = Link.NONE
    private var firmwareVersion: String? = null
    private var state = CharArray(30) { '-' }
    private val pulls = HashMap<Int, String>() // pins the app put on a pull-up/pull-down, for the label
    private var selected = -1
    private var lastDrive: String? = null // "HIGH" or "LOW": what Prev/Next repeats
    private var polling = false
    private var pendingInstall = false // flash the tester firmware as soon as a Pico in BOOTSEL is reachable
    private var flashing = false
    private var problem: String? = null // why the last connection attempt didn't find the tester firmware
    private var resumed = false
    private var segIndex = -1 // segment test: index into SEGMENTS of the lit segment, -1 = not running

    private val cells = HashMap<Int, TextView>()
    private val logLines = java.util.ArrayDeque<String>()
    private lateinit var statusTitle: TextView
    private lateinit var statusDetail: TextView
    private lateinit var actionButton: Button
    private lateinit var retryButton: Button
    private lateinit var controls: LinearLayout
    private lateinit var selectedLabel: TextView
    private lateinit var pulseMs: EditText
    private lateinit var onePin: CheckBox
    private lateinit var prevButton: Button
    private lateinit var nextButton: Button
    private lateinit var logView: TextView
    private lateinit var segLabel: TextView

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) refresh()
                    else log("USB permission denied. Unplug and plug in the Pico to ask again.")
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> { log("Pico connected."); refresh() }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> { log("Pico disconnected or rebooting."); disconnect(); refresh() }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
        setContentView(buildUi())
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
        log("Ready. Plug the Pico into the phone with a USB-C OTG cable.")
        if (FirmwareProvider.bundledVersion(this) == null) log("This build has no tester firmware inside (built without the GitHub workflow).")
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        refresh()
        schedulePoll()
    }

    override fun onPause() {
        super.onPause()
        resumed = false
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) refresh()
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterReceiver(usbReceiver)
        worker.execute { serial?.close(); serial = null }
        worker.shutdown()
    }

    // ---------------------------------------------------------------- USB

    /** Finds the Pico and works out what it is running. */
    private fun refresh() {
        val dev = usbManager.deviceList.values.firstOrNull { it.vendorId == RPI_VID }
        if (dev == null) return setLink(null, Link.NONE)
        if (!PinSerial.hasSerial(dev)) {
            // A Pico with no USB serial port: in BOOTSEL (the boot drive), as every new Pico is.
            if (!flashing) setLink(dev, Link.BOOTSEL)
            if (pendingInstall && !flashing) startFlash(dev)
            return
        }
        if (link == Link.TESTER && device?.deviceName == dev.deviceName) return
        if (!usbManager.hasPermission(dev)) {
            val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val intent = Intent(ACTION_USB_PERMISSION).setPackage(packageName)
            usbManager.requestPermission(dev, PendingIntent.getBroadcast(this, 0, intent, flags))
            return
        }
        worker.execute {
            serial?.close()
            serial = null
            var why: String? = null
            val (newLink, version) = try {
                val s = PinSerial.open(usbManager, dev)
                // The board may still be starting up: ask INFO for up to 3 s.
                var reply = ""
                var err: String? = null
                for (i in 0 until 6) {
                    try {
                        reply = s.command("INFO", 500)
                        err = null
                    } catch (e: IOException) {
                        err = e.message
                    }
                    if (reply.startsWith("OK PINTEST")) break
                }
                if (reply.startsWith("OK PINTEST")) {
                    serial = s
                    Link.TESTER to Regex("fw=(\\S+)").find(reply)?.groupValues?.get(1)
                } else {
                    s.close()
                    why = if (reply.isNotEmpty()) "It answered \"${reply.take(60)}\" instead of the tester firmware's reply."
                        else "It sent no answer in 3 s (${err ?: "no data"})."
                    Link.OTHER to null
                }
            } catch (e: IOException) {
                why = "Could not open its USB serial port: ${e.message} Another app, such as Pico Slot, may be holding " +
                    "the Pico. Close that app (swipe it away in recent apps), then tap Check again."
                Link.OTHER to null
            }
            ui.post {
                problem = why
                why?.let { log(it) }
                firmwareVersion = version
                setLink(dev, newLink)
                if (newLink == Link.TESTER) {
                    log("Tester firmware v$version is running. Tap a pin.")
                    pulls.clear()
                    schedulePoll()
                }
            }
        }
    }

    private fun disconnect() {
        worker.execute { serial?.close(); serial = null }
        setLink(null, Link.NONE)
    }

    private fun setLink(dev: UsbDevice?, newLink: Link) {
        device = dev
        link = newLink
        if (newLink != Link.TESTER) state = CharArray(30) { '-' }
        val bundled = FirmwareProvider.bundledVersion(this)
        when (newLink) {
            Link.NONE -> status("No Pico connected",
                "Plug the Pico into the phone with a USB-C OTG cable. A new Pico shows up as a boot drive; " +
                    "hold BOOTSEL while plugging in to get that on a used one.", null)
            Link.BOOTSEL -> status("Pico in BOOTSEL (boot drive)",
                "No tester firmware running yet. Tap below to flash it from this app (a few seconds). " +
                    "Allow USB access if Android asks.",
                "Install tester firmware" + (bundled?.let { " v$it" } ?: "")) { installFirmware() }
            Link.TESTER -> {
                val v = firmwareVersion ?: "unknown"
                if (bundled != null && v != bundled) status("Tester firmware v$v",
                    "This app carries tester firmware v$bundled. Update so the commands match.",
                    "Update tester firmware") { pendingInstall = true; rebootToBootsel(viaCommand = true) }
                else status("Tester firmware v$v", "Connected. Tap a pin, then a button. Changes happen on the board right away.", null)
            }
            Link.OTHER -> status("Tester firmware not found",
                (problem ?: "It doesn't answer like the tester firmware.") +
                    "\n\nIf the tester firmware isn't on this Pico, tap Install: it replaces what is on the Pico.",
                "Install tester firmware" + (bundled?.let { " v$it" } ?: "")) { confirmReplace() }
        }
        retryButton.visibility = if (newLink == Link.OTHER || newLink == Link.NONE) View.VISIBLE else View.GONE
        controls.alpha = if (newLink == Link.TESTER) 1f else 0.4f
        renderPins()
    }

    private fun confirmReplace() {
        AlertDialog.Builder(this)
            .setTitle("Replace the firmware on this Pico?")
            .setMessage("The tester firmware will replace whatever this Pico runs now. To get the old program back you have to install it again.\n\nIf this is the slot machine's Pico, use a different Pico.")
            .setPositiveButton("Install") { _, _ -> pendingInstall = true; rebootToBootsel(viaCommand = false) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun rebootToBootsel(viaCommand: Boolean) {
        val dev = device ?: return
        worker.execute {
            val msg = try {
                if (viaCommand) {
                    serial?.command("BOOTSEL")
                    serial?.close()
                    serial = null
                } else PinSerial.touch1200(usbManager, dev)
                "Asked the Pico to switch to BOOTSEL; the firmware installs as soon as it does. If nothing happens in a few " +
                    "seconds, unplug it, hold the BOOTSEL button and plug it in again."
            } catch (e: IOException) {
                "Could not switch it (${e.message}). Unplug the Pico, hold the BOOTSEL button and plug it in again."
            }
            ui.post { log(msg); ui.postDelayed({ refresh() }, 1500) }
        }
    }

    private fun installFirmware() {
        val dev = device ?: return
        if (FirmwareProvider.bundledVersion(this) == null) return log("This build has no tester firmware inside.")
        pendingInstall = true
        startFlash(dev)
    }

    /** Flashes the bundled tester firmware onto a Pico in BOOTSEL, asking for USB access first if needed. */
    private fun startFlash(dev: UsbDevice) {
        if (flashing) return
        if (!usbManager.hasPermission(dev)) {
            log("Asking for USB access to the boot drive…")
            val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val intent = Intent(ACTION_USB_PERMISSION).setPackage(packageName)
            usbManager.requestPermission(dev, PendingIntent.getBroadcast(this, 0, intent, flags))
            return
        }
        flashing = true
        val v = FirmwareProvider.bundledVersion(this)
        status("Installing tester firmware v$v…", "Keep the Pico plugged in.", null)
        log("Flashing tester firmware v$v…")
        worker.execute {
            val msg = try {
                val bytes = assets.open(FirmwareProvider.ASSET).use { it.readBytes() }
                Flasher.flash(usbManager, dev, bytes) { pct -> ui.post { statusDetail.text = "Keep the Pico plugged in. $pct%" } }
            } catch (e: Exception) {
                "Install failed: ${e.message}"
            }
            ui.post {
                flashing = false
                pendingInstall = false
                log(msg)
                status(if (msg.startsWith("Install failed")) "Install failed" else "Firmware installed",
                    if (msg.startsWith("Install failed")) msg else "$msg Allow USB access if Android asks.", null)
                // The Pico comes back as a new USB device; the attach broadcast refreshes too.
                ui.postDelayed({ refresh() }, 2500)
            }
        }
    }

    // ---------------------------------------------------------------- pin commands

    private fun send(vararg lines: String, after: (() -> Unit)? = null) {
        if (link != Link.TESTER) return log("Connect a Pico running the tester firmware first.")
        worker.execute {
            val s = serial ?: return@execute
            try {
                for (line in lines) {
                    val reply = s.command(line)
                    ui.post { log("$line → $reply") }
                    if (reply.startsWith("ERR")) break
                }
                val st = s.command("STATE")
                ui.post { applyState(st); after?.invoke() }
            } catch (e: IOException) {
                ui.post { log("Lost the Pico: ${e.message}"); disconnect(); refresh() }
            }
        }
    }

    /** Pins other than [pin] that are being driven now: they get switched off first when "one pin at a time" is on. */
    private fun othersOff(pin: Int): Array<String> =
        if (!onePin.isChecked) emptyArray()
        else (0 until 30).filter { it != pin && (state[it] == 'H' || state[it] == 'L') }.map { "IN GP$it" }.toTypedArray()

    private fun drive(cmd: String) {
        val p = selected
        if (p < 0) return log("Tap a pin first.")
        when (cmd) {
            "HIGH", "LOW" -> lastDrive = cmd
        }
        pulls.remove(p)
        val line = if (cmd == "PULSE") "PULSE GP$p ${pulseMs.text.toString().toIntOrNull()?.coerceIn(1, 10000) ?: 500}" else "$cmd GP$p"
        send(*othersOff(p), line)
        updateStepButtons()
    }

    private fun setInput(cmd: String) {
        val p = selected
        if (p < 0) return log("Tap a pin first.")
        if (cmd == "IN") pulls.remove(p) else pulls[p] = cmd
        send("$cmd GP$p")
    }

    /**
     * Segment test: lights one display segment at a time. OFF first (every pin back to input, so no other
     * segment can light), then LOW on the segment's GP pin (common anode on 3V3: LOW lights it).
     */
    private fun segmentStep(dir: Int) {
        if (link != Link.TESTER) return log("Connect a Pico running the tester firmware first.")
        segIndex = if (segIndex < 0) (if (dir > 0) 0 else SEGMENTS.lastIndex) else (segIndex + dir + SEGMENTS.size) % SEGMENTS.size
        val seg = SEGMENTS[segIndex]
        pulls.clear()
        select(seg.gp)
        segLabel.text = "${segIndex + 1}/${SEGMENTS.size}: GP${seg.gp} LOW → ${seg.name} should light (display pin ${seg.displayPin})"
        send("OFF", "LOW GP${seg.gp}")
    }

    private fun segmentStop() {
        segIndex = -1
        segLabel.text = SEG_HELP
        pulls.clear()
        send("OFF")
    }

    private fun step(dir: Int) {
        val i = USABLE.indexOf(selected)
        val next = USABLE[if (i < 0) 0 else (i + dir + USABLE.size) % USABLE.size]
        select(next)
        lastDrive?.let { if (link == Link.TESTER) drive(it) }
    }

    private fun applyState(reply: String) {
        if (!reply.startsWith("OK STATE ")) return
        val s = reply.removePrefix("OK STATE ")
        if (s.length == 30) state = s.toCharArray()
        renderPins()
    }

    private fun schedulePoll() {
        if (polling) return
        polling = true
        ui.postDelayed({
            polling = false
            if (!resumed || isDestroyed) return@postDelayed
            if (link == Link.TESTER) worker.execute {
                val s = serial ?: return@execute
                try {
                    val st = s.command("STATE")
                    ui.post { applyState(st) }
                } catch (e: IOException) {
                    ui.post { log("Lost the Pico: ${e.message}"); disconnect(); refresh() }
                }
            }
            schedulePoll()
        }, 300)
    }

    // ---------------------------------------------------------------- UI

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun color(id: Int) = resources.getColor(id, theme)

    private fun box(fill: Int, stroke: Int = Color.TRANSPARENT, strokeDp: Int = 0) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(8).toFloat()
        if (strokeDp > 0) setStroke(dp(strokeDp), stroke)
    }

    private fun text(s: String, size: Float, colorId: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color(colorId))
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setTextColor(color(R.color.text))
        background = box(color(R.color.card), color(R.color.card_stroke), 1)
        stateListAnimator = null
        setOnClickListener { onClick() }
    }

    private fun row(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        for (v in views) addView(v, LinearLayout.LayoutParams(0, dp(46), 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = box(color(R.color.card), color(R.color.card_stroke), 1)
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(24))
        }
        fun add(v: View, top: Int = 10) = root.addView(v, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(top) })

        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "unknown"
        add(text("Pico Pin Tester", 22f, R.color.text, bold = true), 0)
        add(text("App v$version", 12f, R.color.text_dim), 2)

        val statusCard = card()
        statusTitle = text("", 16f, R.color.text, bold = true)
        statusDetail = text("", 13f, R.color.text_dim)
        actionButton = button("") {}.apply { setTextColor(Color.WHITE); background = box(color(R.color.accent)) }
        statusCard.addView(statusTitle)
        statusCard.addView(statusDetail, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) })
        statusCard.addView(actionButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(46)).apply { topMargin = dp(10) })
        retryButton = button("Check again") { link = Link.NONE; refresh() }
        statusCard.addView(retryButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(46)).apply { topMargin = dp(6) })
        add(statusCard)

        add(text("⚠ Never connect 5 V to a GP pin. Put a 220 Ω–1 kΩ resistor in series with every LED or display segment. " +
            "Common-anode display: common pin to 3V3(OUT), segment through its resistor to a GP pin, then LOW lights it.",
            12f, R.color.warn))

        // Controls
        controls = card()
        selectedLabel = text("Tap a pin below", 16f, R.color.text, bold = true)
        controls.addView(selectedLabel)
        controls.addView(row(button("HIGH (3.3 V)") { drive("HIGH") }, button("LOW (0 V)") { drive("LOW") }, button("Toggle") { drive("TOGGLE") }))
        pulseMs = EditText(this).apply {
            setText("500")
            inputType = InputType.TYPE_CLASS_NUMBER
            setTextColor(color(R.color.text))
            gravity = Gravity.CENTER
            background = box(color(R.color.bg), color(R.color.card_stroke), 1)
        }
        val msLabel = text("ms", 13f, R.color.text_dim).apply { gravity = Gravity.CENTER_VERTICAL }
        controls.addView(row(button("Pulse") { drive("PULSE") }, pulseMs, msLabel))
        controls.addView(row(button("Off (input)") { setInput("IN") }, button("Pull-up") { setInput("UP") }, button("Pull-down") { setInput("DOWN") }))
        prevButton = button("◀ Prev pin") { step(-1) }
        nextButton = button("Next pin ▶") { step(1) }
        controls.addView(row(prevButton, nextButton))
        onePin = CheckBox(this).apply {
            text = "One pin at a time (switch the last pin off first)"
            isChecked = true
            setTextColor(color(R.color.text))
        }
        controls.addView(onePin)
        controls.addView(row(button("All pins off") { pulls.clear(); send("OFF") }))
        add(controls)

        val seg = card()
        seg.addView(text("Display segment test", 16f, R.color.text, bold = true))
        segLabel = text(SEG_HELP, 13f, R.color.text_dim)
        seg.addView(segLabel, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) })
        seg.addView(row(button("◀ Prev segment") { segmentStep(-1) }, button("Next segment ▶") { segmentStep(1) }))
        seg.addView(row(button("Stop (all off)") { segmentStop() }))
        add(seg)

        add(text("BOARD, SEEN FROM ABOVE, USB PLUG AT THE TOP", 11f, R.color.text_dim), 14)
        add(buildBoard(), 4)

        add(text("LOG", 11f, R.color.text_dim), 14)
        logView = text("", 12f, R.color.text_dim).apply { typeface = Typeface.MONOSPACE }
        add(logView, 4)

        return ScrollView(this).apply { addView(root) }
    }

    /** The Pico's two pin rows in board order (top to bottom), by their printed labels. */
    private fun buildBoard(): View {
        val left = listOf("GP0", "GP1", "GND", "GP2", "GP3", "GP4", "GP5", "GND", "GP6", "GP7",
            "GP8", "GP9", "GND", "GP10", "GP11", "GP12", "GP13", "GND", "GP14", "GP15")
        val right = listOf("VBUS", "VSYS", "GND", "3V3_EN", "3V3(OUT)", "ADC_VREF", "GP28", "GND", "GP27", "GP26",
            "RUN", "GP22", "GND", "GP21", "GP20", "GP19", "GP18", "GND", "GP17", "GP16")
        val board = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = box(Color.parseColor("#0E3B2A"))
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        for (i in left.indices) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val middle = text(when (i) { 0 -> "USB"; 1 -> "▲"; 9 -> "Pico"; else -> "" }, 12f, R.color.text_dim).apply { gravity = Gravity.CENTER }
            r.addView(cell(left[i]), LinearLayout.LayoutParams(0, dp(44), 1f).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) })
            r.addView(middle, LinearLayout.LayoutParams(0, dp(44), 0.7f))
            r.addView(cell(right[i]), LinearLayout.LayoutParams(0, dp(44), 1f).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) })
            board.addView(r)
        }
        val led = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        led.addView(text("On-board LED:", 12f, R.color.text_dim).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.END },
            LinearLayout.LayoutParams(0, dp(44), 1.7f).apply { rightMargin = dp(6) })
        led.addView(cell("GP25"), LinearLayout.LayoutParams(0, dp(44), 1f).apply { setMargins(dp(2), dp(6), dp(2), dp(2)) })
        board.addView(led)
        return board
    }

    private fun cell(label: String): View {
        val pin = if (label.startsWith("GP")) label.removePrefix("GP").toInt() else -1
        return text(label, 13f, if (pin >= 0) R.color.text else R.color.idle, bold = pin >= 0).apply {
            gravity = Gravity.CENTER
            if (pin >= 0) {
                cells[pin] = this
                setOnClickListener { select(pin) }
            } else {
                background = box(Color.parseColor("#0B2E21"))
            }
        }
    }

    private fun select(pin: Int) {
        selected = pin
        selectedLabel.text = "GP$pin selected" + if (pin == 25) " (on-board LED)" else ""
        updateStepButtons()
        renderPins()
    }

    private fun updateStepButtons() {
        val d = lastDrive
        prevButton.text = if (d != null) "◀ Prev pin, $d" else "◀ Prev pin"
        nextButton.text = if (d != null) "Next pin ▶, $d" else "Next pin ▶"
    }

    private fun renderPins() {
        for ((pin, v) in cells) {
            val st = state[pin]
            val (label, fill) = when (st) {
                'H' -> "HIGH" to color(R.color.warn)
                'L' -> "LOW" to color(R.color.note)
                '0', '1' -> "${pulls[pin] ?: "in"} $st" to color(R.color.card)
                else -> "" to color(R.color.card)
            }
            v.text = if (label.isEmpty()) "GP$pin" else "GP$pin\n$label"
            v.textSize = if (label.isEmpty()) 13f else 11f
            v.setTextColor(if (st == 'H' || st == 'L') Color.BLACK else color(R.color.text))
            v.background = if (pin == selected) box(fill, color(R.color.accent), 3) else box(fill, color(R.color.card_stroke), 1)
        }
    }

    private fun status(title: String, detail: String, action: String?, onAction: (() -> Unit)? = null) {
        statusTitle.text = title
        statusDetail.text = detail
        actionButton.visibility = if (action == null) View.GONE else View.VISIBLE
        actionButton.text = action ?: ""
        actionButton.setOnClickListener { onAction?.invoke() }
    }

    private fun log(msg: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        logLines.addFirst("$time  $msg") // newest first
        while (logLines.size > 40) logLines.removeLast()
        logView.text = logLines.joinToString("\n")
    }

    companion object {
        private const val RPI_VID = 0x2E8A
        private const val ACTION_USB_PERMISSION = "com.picoflasher.pintester.USB_PERMISSION"

        /** Pins the tester can drive, in GP order: everything on the Pico's edge plus the on-board LED. */
        private val USABLE = (0..22).toList() + listOf(25, 26, 27, 28)

        private class Segment(val gp: Int, val displayPin: Int, val name: String)

        /**
         * The spare Pico's 7-segment display (common anode, pins 3 and 8 to 3V3(OUT), 510 Ω per segment).
         * Display pins 1, 2, 4, 5, 6, 7, 9, 10 wired in that order to GP11, 12, 13, 16, 17, 18, 19, 20.
         */
        private val SEGMENTS = listOf(
            Segment(11, 1, "DP (dot)"),
            Segment(12, 2, "lower right"),
            Segment(13, 4, "bottom"),
            Segment(16, 5, "lower left"),
            Segment(17, 6, "middle"),
            Segment(18, 7, "upper left"),
            Segment(19, 9, "top"),
            Segment(20, 10, "upper right"),
        )
        private const val SEG_HELP = "Lights one segment at a time on GP11–13 and GP16–20 (LOW = on, the rest off). " +
            "Assumes display pins 1, 2, 4, 5, 6, 7, 9, 10 go to GP11, 12, 13, 16, 17, 18, 19, 20 in that order."
    }
}
