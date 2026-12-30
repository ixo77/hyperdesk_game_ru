package dev.hyperdesk

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import dev.hyperdesk.shell.ShellClient

class DeskService : AccessibilityService(), DisplayManager.DisplayListener {
    companion object {
        @Volatile var instance: DeskService? = null
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var dm: DisplayManager
    var desk: Desk? = null
        private set
    /** On Android 17 the desk runs on a desktop display that this bridge shows on the monitor. */
    private var bridge: Bridge? = null

    private val packages = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: android.content.Intent) {
            Apps.load(this@DeskService, changed = i.data?.schemeSpecificPart) { handler.post { desk?.refresh() } }
        }
    }

    private val onHelper: () -> Unit = { bridge?.onHelperConnected(); desk?.onHelperConnected() }
    private val refresh = Runnable { desk?.refresh() }
    private val tick = object : Runnable {
        override fun run() {
            desk?.refresh()
            // No helper yet (fresh boot, or it was killed): start it through Wireless debugging, quietly.
            if ((desk != null || bridge != null) && !ShellClient.connected) Adb.start(this@DeskService, quiet = true)
            handler.postDelayed(this, 2500)
        }
    }

    override fun onServiceConnected() {
        instance = this
        Prefs.init(this)
        Apps.load(this)
        dm = getSystemService(DisplayManager::class.java)
        dm.registerDisplayListener(this, handler)
        // Keep the start menu's app list current as apps are installed, updated and removed.
        registerReceiver(packages, android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_PACKAGE_ADDED)
            addAction(android.content.Intent.ACTION_PACKAGE_REMOVED)
            addAction(android.content.Intent.ACTION_PACKAGE_CHANGED)
            addAction(android.content.Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        })
        ShellClient.onConnected.add(onHelper)
        motionOn = false
        syncDisplays()
        if (desk?.bigActive == true) setGamepadMotion(true)
    }

    private var motionOn = false

    /**
     * Request gamepad axes (d-pad as AXIS_HAT_X/Y, sticks) for the BigScreen launcher. While requested, the
     * system stops delivering these motion events to apps (see AccessibilityService.onMotionEvent docs), so
     * this is switched on only while the launcher is on screen and off the moment it hands over to an app.
     */
    fun setGamepadMotion(on: Boolean) {
        if (motionOn == on) return
        try {
            val si = serviceInfo ?: AccessibilityServiceInfo()
            si.motionEventSources = if (on) android.view.InputDevice.SOURCE_GAMEPAD or android.view.InputDevice.SOURCE_JOYSTICK else 0
            si.flags = if (on) si.flags or AccessibilityServiceInfo.FLAG_SEND_MOTION_EVENTS
                       else si.flags and AccessibilityServiceInfo.FLAG_SEND_MOTION_EVENTS.inv()
            serviceInfo = si
            motionOn = on
            android.util.Log.d("HyperDesk", "motionEventSources on=$on flags=${si.flags} sources=${si.motionEventSources}")
        } catch (e: Exception) {
            android.util.Log.w("HyperDesk", "motionEventSources: $e")
        }
    }

    /** Gamepad axes (d-pad as HAT, left stick) — routed to the BigScreen launcher. */
    private var motionLogAt = 0L
    override fun onMotionEvent(event: android.view.MotionEvent) {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - motionLogAt > 250) {
            motionLogAt = now
            android.util.Log.d("HyperDesk", "svcMotion action=${event.action} src=${event.source} hat=${event.getAxisValue(android.view.MotionEvent.AXIS_HAT_X)},${event.getAxisValue(android.view.MotionEvent.AXIS_HAT_Y)} x=${event.getAxisValue(android.view.MotionEvent.AXIS_X)} y=${event.getAxisValue(android.view.MotionEvent.AXIS_Y)} big=${desk?.bigActive}")
        }
        val d = desk ?: return
        if (d.bigActive) d.bigMotion(event)
    }

    override fun onDestroy() {
        instance = null
        ShellClient.onConnected.remove(onHelper)
        handler.removeCallbacksAndMessages(null)
        try { dm.unregisterDisplayListener(this) } catch (_: Exception) {}
        try { unregisterReceiver(packages) } catch (_: Exception) {}
        desk?.stop()
        desk = null
        bridge?.stop()
        bridge = null
        super.onDestroy()
    }

    private fun isDesktopDisplay(d: Display) =
        d.displayId != Display.DEFAULT_DISPLAY && d.flags and Display.FLAG_PRESENTATION != 0 && d.flags and Display.FLAG_PRIVATE == 0

    /**
     * Android 17 keeps external monitors in mirroring mode, where apps may not open. There the desk runs on a
     * desktop display of HyperDesk's own, shown on the monitor by a [Bridge].
     */
    private fun needsBridge() = android.os.Build.VERSION.SDK_INT >= 37

    fun syncDisplays() {
        val monitor = dm.displays.firstOrNull(::isDesktopDisplay)
        if (bridge != null && bridge?.monitor?.displayId != monitor?.displayId) {
            bridge?.stop()
            bridge = null
        }
        var target = monitor
        if (monitor != null && needsBridge()) {
            val b = bridge ?: Bridge(this, monitor) { handler.post { syncDisplays() } }.also { bridge = it; it.start() }
            target = b.displayId.takeIf { it > 0 }?.let { dm.getDisplay(it) }
            if (b.displayId > 0 && target == null) b.displayLost()
        }
        handler.removeCallbacks(tick)
        if (monitor != null) handler.postDelayed(tick, 2500)
        val current = desk
        if (current?.id == target?.displayId) return
        current?.stop()
        desk = null
        if (target != null) {
            try {
                desk = Desk(this, target, captureId = monitor?.displayId ?: target.displayId).also { it.start() }
            } catch (e: Exception) {
                android.util.Log.e("HyperDesk", "failed to start desk", e)
            }
        }
    }

    /** A click just landed somewhere on the monitor: re-read the window stack now and a few frames later. */
    fun burstRefresh() {
        desk?.refresh()
        for (d in longArrayOf(35, 90, 180)) handler.postDelayed({ desk?.refresh() }, d)
    }

    /** Paste [text] into the focused text field on the given display (for characters that have no key). */
    fun pasteOn(displayId: Int, text: String) {
        try {
            val node = (windowsOnAllDisplays.get(displayId) ?: emptyList()).firstNotNullOfOrNull {
                it.root?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT)
            } ?: return
            val clip = getSystemService(android.content.ClipboardManager::class.java)
            clip.setPrimaryClip(android.content.ClipData.newPlainText("", text))
            node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_PASTE)
        } catch (_: Exception) {
        }
    }

    /** Tear the desk down and build it again (after the monitor's density changed). */
    fun restartDesk() {
        desk?.stop()
        desk = null
        syncDisplays()
    }

    fun scheduleRefresh(delay: Long = 30) {
        handler.removeCallbacks(refresh)
        handler.postDelayed(refresh, delay)
    }

    override fun onDisplayAdded(displayId: Int) = syncDisplays()
    override fun onDisplayRemoved(displayId: Int) = syncDisplays()
    override fun onDisplayChanged(displayId: Int) {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val d = desk ?: return
        when (event?.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED, AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                // A text field picked on the monitor: bring up the phone's keyboard if there is no real one.
                if (event.displayId != d.id || event.packageName == packageName) return
                val editable = try { event.source?.isEditable == true } catch (_: Exception) { false }
                d.onFieldFocus(editable, clicked = event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED)
            }
            else -> scheduleRefresh()
        }
    }

    /** True when a real alphabetic keyboard (USB or Bluetooth) is attached. */
    fun hasHardwareKeyboard(): Boolean {
        val im = getSystemService(android.hardware.input.InputManager::class.java)
        return im.inputDeviceIds.any { id ->
            val dev = im.getInputDevice(id) ?: return@any false
            !dev.isVirtual && dev.keyboardType == android.view.InputDevice.KEYBOARD_TYPE_ALPHABETIC &&
                dev.supportsSource(android.view.InputDevice.SOURCE_KEYBOARD) && !dev.name.contains("HyperDesk")
        }
    }

    override fun onInterrupt() {}

    // ---- desktop keyboard shortcuts ----

    private var metaAlone = false

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val d = desk ?: return false
        val down = event.action == KeyEvent.ACTION_DOWN
        val code = event.keyCode
        val repeat = event.repeatCount > 0
        // Режим приставки: геймпад и клавиатура управляют лаунчером.
        if (d.bigActive && d.bigKey(code, down, repeat)) return true
        if (code == KeyEvent.KEYCODE_META_LEFT || code == KeyEvent.KEYCODE_META_RIGHT) {
            if (down) {
                if (event.repeatCount == 0) metaAlone = true
            } else if (metaAlone) {
                metaAlone = false
                d.toggleMenu()
            }
            return true
        }
        if (down) metaAlone = false

        // Alt+Tab: Tab steps while Alt is held, releasing Alt switches, Esc cancels.
        if (code == KeyEvent.KEYCODE_TAB && event.isAltPressed) {
            if (down) d.switchNext(event.isShiftPressed)
            return true
        }
        if ((code == KeyEvent.KEYCODE_ALT_LEFT || code == KeyEvent.KEYCODE_ALT_RIGHT) && !down && d.switcherOpen) {
            d.switchCommit()
            return false
        }
        if (code == KeyEvent.KEYCODE_ESCAPE && d.switcherOpen) {
            if (down) d.switchCancel()
            return true
        }

        if (code == KeyEvent.KEYCODE_F11 || (event.isMetaPressed && code == KeyEvent.KEYCODE_F)) {
            if (down && event.repeatCount == 0) {
                if (d.fullscreenId != -1) d.exitFullscreen() else d.focusedTask()?.let { d.toggleFullscreen(it) }
            }
            return true
        }

        if (event.isMetaPressed) {
            val action: (() -> Unit)? = when {
                code == KeyEvent.KEYCODE_DPAD_LEFT -> ({ d.focusedTask()?.let { d.snap(it, true) } })
                code == KeyEvent.KEYCODE_DPAD_RIGHT -> ({ d.focusedTask()?.let { d.snap(it, false) } })
                code == KeyEvent.KEYCODE_DPAD_UP -> ({ d.focusedTask()?.let { d.toggleMaximize(it) } })
                code == KeyEvent.KEYCODE_DPAD_DOWN -> ({ d.focusedTask()?.let { d.minimize(it) } })
                code == KeyEvent.KEYCODE_D -> ({ d.showDesktop() })
                code == KeyEvent.KEYCODE_S && event.isShiftPressed -> ({ d.screenshot() })
                code == KeyEvent.KEYCODE_A -> ({ d.toggleQuick() })
                code in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 -> ({ d.launchIndex(code - KeyEvent.KEYCODE_1) })
                else -> null
            }
            if (action != null) {
                if (down && event.repeatCount == 0) action()
                return true
            }
        }
        if (event.isAltPressed && code == KeyEvent.KEYCODE_F4) {
            if (down && event.repeatCount == 0) d.focusedTask()?.let { d.close(it) }
            return true
        }
        return false
    }
}
