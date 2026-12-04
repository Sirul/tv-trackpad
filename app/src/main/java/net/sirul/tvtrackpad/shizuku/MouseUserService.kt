package net.sirul.tvtrackpad.shizuku

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.annotation.Keep
import net.sirul.tvtrackpad.IMouseService
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.lang.reflect.Method
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.system.exitProcess

/**
 * Shizuku UserService running with shell (UID 2000) privileges.
 *
 * Responsibilities:
 * - Renders the external display cursor directly via SurfaceFlinger (SurfaceControl)
 *   at layer Int.MAX_VALUE so the pointer draws above the taskbar, app drawer, and
 *   SystemUI without requiring any AccessibilityService.
 * - Injects pixel-synchronized SOURCE_MOUSE MotionEvents and KeyEvents directly
 *   into the external display (HDMI/TV) with cached reflection for 120Hz+ low latency.
 * - Launches media apps and captures PNG screenshots of the external display.
 */
@Keep
class MouseUserService(private val injectedContext: Context?) : IMouseService.Stub() {

    @Keep
    constructor() : this(null)

    companion object {
        private const val TAG = "MouseUserService"
        private const val INJECT_INPUT_EVENT_MODE_ASYNC = 0
        private const val SHELL_PACKAGE = "com.android.shell"
        private const val HELPER_PROCESS_TAG = "mouse_direct"
        private const val APP_PACKAGE_PREFIX = "net.sirul.tvtrackpad"
    }

    private val lock = Any()
    @Volatile
    private var active: Boolean = false
    @Volatile
    private var targetDisplayId: Int = -1

    private var displayWidth: Float = 1920f
    private var displayHeight: Float = 1080f
    private var cursorX: Float = 960f
    private var cursorY: Float = 540f
    private var downTime: Long = 0L
    private var lastButtons: Int = 0

    // Cached reflection handles (avoid per-event reflection overhead at 120Hz+)
    @Volatile
    private var cachedInputManager: Any? = null
    @Volatile
    private var cachedInjectMethod: Method? = null
    @Volatile
    private var cachedSetDisplayIdMethod: Method? = null
    @Volatile
    private var cachedSetActionButtonMethod: Method? = null

    // Shell-side SurfaceFlinger cursor overlay
    @Volatile
    private var cachedShellContext: Context? = null
    private var shellOverlay: SurfaceFlingerCursorOverlay? = null
    @Volatile
    private var shellOverlayAttached: Boolean = false
    @Volatile
    private var activeOverlayLayer: String = "NONE"
    @Volatile
    private var lastOverlayDetail: String = ""

    // Coalesced UI cursor updates posted to the shell Looper
    @Volatile
    private var pendingUiX: Float = 960f
    @Volatile
    private var pendingUiY: Float = 540f
    @Volatile
    private var pendingUiPressed: Boolean = false
    private val uiUpdateScheduled = AtomicBoolean(false)

    private val uiHandler: Handler by lazy {
        val looper = Looper.getMainLooper()
            ?: HandlerThread("TVTrackpadCursor").apply { start() }.looper
        Handler(looper)
    }

    private val uiCursorUpdateRunnable = Runnable {
        uiUpdateScheduled.set(false)
        val overlay = shellOverlay ?: return@Runnable
        if (overlay.isAttached) {
            overlay.moveTo(pendingUiX, pendingUiY)
            overlay.setPressed(pendingUiPressed)
        }
    }

    init {
        reapStaleHelpers()
        runCatching {
            HiddenApiBypass.addHiddenApiExemptions("")
        }.onFailure {
            Log.w(TAG, "HiddenApiBypass skipped: ${it.message}")
        }
    }

    override fun destroy() {
        stopMouse()
        exitProcess(0)
    }

    override fun startMouse(displayId: Int, width: Int, height: Int, cursorScale: Float): String {
        val attachResult = if (displayId >= 0) {
            attachShellOverlaySync(displayId, cursorScale)
        } else {
            detachShellOverlaySync()
            SurfaceFlingerCursorOverlay.AttachResult(false, "NONE", width, height, "")
        }

        val finalWidth = if (attachResult.attached) attachResult.width else max(1, width)
        val finalHeight = if (attachResult.attached) attachResult.height else max(1, height)

        synchronized(lock) {
            val sameDisplay = (targetDisplayId == displayId && active)
            val prevW = displayWidth
            val prevH = displayHeight

            targetDisplayId = displayId
            displayWidth = max(1, finalWidth).toFloat()
            displayHeight = max(1, finalHeight).toFloat()

            if (sameDisplay && prevW > 0f && prevH > 0f) {
                cursorX = ((cursorX / prevW) * displayWidth).coerceIn(0f, displayWidth - 1f)
                cursorY = ((cursorY / prevH) * displayHeight).coerceIn(0f, displayHeight - 1f)
            } else {
                cursorX = displayWidth / 2f
                cursorY = displayHeight / 2f
            }

            lastButtons = 0
            active = true
            shellOverlayAttached = attachResult.attached
            activeOverlayLayer = attachResult.layerName
            lastOverlayDetail = attachResult.detail.replace('|', '/')

            if (attachResult.attached) {
                scheduleUiCursorUpdate(cursorX, cursorY, false)
            }
        }

        val safeDetail = lastOverlayDetail
        return "OK|$activeOverlayLayer|$finalWidth|$finalHeight|$safeDetail"
    }

    override fun stopMouse() {
        synchronized(lock) {
            active = false
            lastButtons = 0
            targetDisplayId = -1
            shellOverlayAttached = false
            activeOverlayLayer = "NONE"
            lastOverlayDetail = ""
        }
        detachShellOverlaySync()
    }

    override fun isMouseActive(): Boolean = active

    override fun sendDirectMouseAt(buttons: Int, x: Float, y: Float, vScroll: Float, hScroll: Float) {
        synchronized(lock) {
            if (!active) return
            val clampedX = x.coerceIn(0f, displayWidth - 1f)
            val clampedY = y.coerceIn(0f, displayHeight - 1f)
            val moved = (clampedX != cursorX || clampedY != cursorY)
            cursorX = clampedX
            cursorY = clampedY

            val now = SystemClock.uptimeMillis()
            val prevButtons = lastButtons
            val buttonState = toMotionButtonState(buttons)
            val dispId = targetDisplayId

            val pressed = buttons and prevButtons.inv()
            val released = prevButtons and buttons.inv()

            if (pressed != 0) {
                if (prevButtons == 0) {
                    downTime = now
                    injectMouseMotion(MotionEvent.ACTION_DOWN, downTime, now, cursorX, cursorY, buttonState, 0f, 0f, dispId, 0)
                }
                val actionBtn = toMotionButtonState(pressed)
                injectMouseMotion(MotionEvent.ACTION_BUTTON_PRESS, downTime, now, cursorX, cursorY, buttonState, 0f, 0f, dispId, actionBtn)
            }

            if (moved) {
                val action = if (buttons != 0) MotionEvent.ACTION_MOVE else MotionEvent.ACTION_HOVER_MOVE
                val dTime = if (buttons != 0) downTime else now
                injectMouseMotion(action, dTime, now, cursorX, cursorY, buttonState, 0f, 0f, dispId, 0)
            }

            if (vScroll != 0f || hScroll != 0f) {
                injectMouseMotion(
                    MotionEvent.ACTION_SCROLL, now, now, cursorX, cursorY, buttonState,
                    hScroll, vScroll, dispId, 0
                )
            }

            if (released != 0) {
                val actionBtn = toMotionButtonState(released)
                injectMouseMotion(MotionEvent.ACTION_BUTTON_RELEASE, downTime, now, cursorX, cursorY, buttonState, 0f, 0f, dispId, actionBtn)
                if (buttons == 0) {
                    injectMouseMotion(MotionEvent.ACTION_UP, downTime, now, cursorX, cursorY, 0, 0f, 0f, dispId, 0)
                }
            }

            lastButtons = buttons

            if (shellOverlayAttached) {
                scheduleUiCursorUpdate(cursorX, cursorY, buttons != 0)
            }
        }
    }

    override fun setCursorScale(scale: Float) {
        if (!shellOverlayAttached) return
        uiHandler.post {
            shellOverlay?.setScale(scale)
        }
    }

    override fun setCursorVisible(visible: Boolean, animate: Boolean) {
        if (!shellOverlayAttached) return
        uiHandler.post {
            shellOverlay?.setVisible(visible, animate)
        }
    }

    override fun setCursorPosition(x: Float, y: Float) {
        synchronized(lock) {
            if (!active) return
            cursorX = x.coerceIn(0f, displayWidth - 1f)
            cursorY = y.coerceIn(0f, displayHeight - 1f)
            if (shellOverlayAttached) {
                scheduleUiCursorUpdate(cursorX, cursorY, lastButtons != 0)
            }
        }
    }

    override fun updateDisplaySize(width: Int, height: Int) {
        synchronized(lock) {
            displayWidth = max(1, width).toFloat()
            displayHeight = max(1, height).toFloat()
            cursorX = cursorX.coerceIn(0f, displayWidth - 1f)
            cursorY = cursorY.coerceIn(0f, displayHeight - 1f)
        }
    }

    override fun injectKeyEvent(keyCode: Int, displayId: Int): Boolean {
        return try {
            val downTime = SystemClock.uptimeMillis()
            val down = KeyEvent(
                downTime, downTime, KeyEvent.ACTION_DOWN, keyCode, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD
            )
            if (displayId >= 0) {
                setEventDisplayId(down, displayId)
            }
            val ok1 = injectInputEventInternal(down)
            // Real 12ms gap between DOWN and UP prevents external-display apps from dropping rapid key presses
            runCatching { Thread.sleep(12L) }
            val upTime = SystemClock.uptimeMillis()
            val up = KeyEvent(
                downTime, upTime, KeyEvent.ACTION_UP, keyCode, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD
            )
            if (displayId >= 0) {
                setEventDisplayId(up, displayId)
            }
            val ok2 = injectInputEventInternal(up)
            ok1 && ok2
        } catch (t: Throwable) {
            Log.e(TAG, "injectKeyEvent failed for keyCode=$keyCode", t)
            false
        }
    }

    override fun injectText(text: String?, displayId: Int): Boolean {
        if (text.isNullOrEmpty()) return true
        return try {
            val kcm = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
            val events = kcm.getEvents(text.toCharArray()) ?: return false
            for (ev in events) {
                if (displayId >= 0) {
                    setEventDisplayId(ev, displayId)
                }
                injectInputEventInternal(ev)
            }
            true
        } catch (t: Throwable) {
            Log.e(TAG, "injectText failed", t)
            false
        }
    }

    override fun getStatusInfo(): String {
        val activeFlag = if (active) 1 else 0
        return "${Process.myUid()}|$activeFlag|$targetDisplayId|${displayWidth.toInt()}|${displayHeight.toInt()}|$activeOverlayLayer|$lastOverlayDetail"
    }

    override fun grantOverlayPermission(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        return runShell(arrayOf("appops", "set", packageName, "SYSTEM_ALERT_WINDOW", "allow")).first == 0
    }

    override fun launchAppOnDisplay(packageName: String?, displayId: Int): Boolean {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty()) return false

        // Resolve the MAIN/LAUNCHER activity component for the package
        val (_, resolveOut) = runShell(
            arrayOf(
                "cmd", "package", "resolve-activity", "--brief",
                "-a", "android.intent.action.MAIN",
                "-c", "android.intent.category.LAUNCHER",
                pkg
            )
        )
        val component = resolveOut.lineSequence()
            .map { it.trim() }
            .lastOrNull { it.contains('/') && !it.startsWith("priority=") }

        val targetArgs = if (displayId >= 0) {
            listOf("--display", displayId.toString())
        } else {
            emptyList()
        }

        if (component != null) {
            // Try with fullscreen windowingMode (1 = WINDOWING_MODE_FULLSCREEN) first
            val cmdFull = buildList {
                add("am"); add("start")
                addAll(targetArgs)
                add("--windowingMode"); add("1")
                add("-a"); add("android.intent.action.MAIN")
                add("-c"); add("android.intent.category.LAUNCHER")
                add("-f"); add("0x10200000")
                add("-n"); add(component)
            }.toTypedArray()
            val (code1, out1) = runShell(cmdFull)
            if (code1 == 0 && !out1.contains("Error:", ignoreCase = true)) {
                return true
            }

            // Fallback without --windowingMode
            val cmdBasic = buildList {
                add("am"); add("start")
                addAll(targetArgs)
                add("-a"); add("android.intent.action.MAIN")
                add("-c"); add("android.intent.category.LAUNCHER")
                add("-f"); add("0x10200000")
                add("-n"); add(component)
            }.toTypedArray()
            val (code2, out2) = runShell(cmdBasic)
            return code2 == 0 && !out2.contains("Error:", ignoreCase = true)
        }

        // Last-resort fallback using monkey if no explicit launcher component was resolved
        val (code3, _) = runShell(arrayOf("monkey", "-p", pkg, "-c", "android.intent.category.LAUNCHER", "1"))
        return code3 == 0
    }

    override fun captureDisplayScreenshot(displayId: Int, outFd: ParcelFileDescriptor?): String {
        if (outFd == null) return "missing output fd"
        return try {
            val physId = resolvePhysicalDisplayId(displayId)
            val cmd = if (!physId.isNullOrBlank()) {
                arrayOf("screencap", "-d", physId, "-p")
            } else if (displayId <= 0) {
                arrayOf("screencap", "-p")
            } else {
                runCatching { outFd.close() }
                return "physical display id not found for #$displayId"
            }

            val proc = Runtime.getRuntime().exec(cmd)
            var totalBytes = 0L
            val header = ByteArray(4)
            var headerRead = 0

            ParcelFileDescriptor.AutoCloseOutputStream(outFd).use { out ->
                proc.inputStream.use { inp ->
                    val buf = ByteArray(16384)
                    while (true) {
                        val n = inp.read(buf)
                        if (n <= 0) break
                        if (headerRead < 4) {
                            val toCopy = minOf(4 - headerRead, n)
                            System.arraycopy(buf, 0, header, headerRead, toCopy)
                            headerRead += toCopy
                        }
                        out.write(buf, 0, n)
                        totalBytes += n
                    }
                    out.flush()
                }
            }

            val errText = runCatching {
                BufferedReader(InputStreamReader(proc.errorStream)).use { it.readText().trim() }
            }.getOrDefault("")
            val exitCode = proc.waitFor()

            val isPng = headerRead == 4 &&
                header[0] == 0x89.toByte() &&
                header[1] == 0x50.toByte() &&
                header[2] == 0x4E.toByte() &&
                header[3] == 0x47.toByte()

            if (exitCode == 0 && totalBytes > 128 && isPng) {
                ""
            } else {
                "screencap failed (code=$exitCode, bytes=$totalBytes): $errText"
            }
        } catch (t: Throwable) {
            runCatching { outFd.close() }
            Log.e(TAG, "captureDisplayScreenshot failed", t)
            t.message ?: "screenshot failed"
        }
    }

    /**
     * Resolves Android's logical DisplayManager displayId (e.g. 315) to SurfaceFlinger's
     * unsigned 64-bit physical display ID required by `screencap -d`.
     */
    private fun resolvePhysicalDisplayId(displayId: Int): String? {
        val shellCtx = resolveShellContext()
        val dm = shellCtx?.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val display = dm?.getDisplay(displayId)
        val displayName = display?.name

        if (display != null) {
            runCatching {
                val diClass = Class.forName("android.view.DisplayInfo")
                val di = diClass.getDeclaredConstructor().newInstance()
                val ok = Display::class.java.getMethod("getDisplayInfo", diClass)
                    .invoke(display, di) as? Boolean ?: false
                if (ok) {
                    val uniqueId = diClass.getField("uniqueId").get(di) as? String
                    if (!uniqueId.isNullOrBlank() && uniqueId.startsWith("local:")) {
                        val candidate = uniqueId.removePrefix("local:").trim()
                        if (candidate.all { it.isDigit() } && candidate.isNotEmpty()) {
                            return candidate
                        }
                    }
                    val addr = diClass.getField("address").get(di)
                    if (addr != null) {
                        val getPhys = runCatching { addr.javaClass.getMethod("getPhysicalDisplayId") }.getOrNull()
                        val rawLong = getPhys?.invoke(addr) as? Long
                        if (rawLong != null) {
                            return java.lang.Long.toUnsignedString(rawLong)
                        }
                    }
                }
            }
        }

        // Fallback: parse `dumpsys SurfaceFlinger --display-id`
        val (code, out) = runShell(arrayOf("dumpsys", "SurfaceFlinger", "--display-id"))
        if (code == 0 && out.isNotBlank()) {
            val regex = Regex("""Display\s+(\d+)\s+\(.*?\):.*?(?:displayName="(.*?)")?""")
            val parsed = out.lineSequence().mapNotNull { line ->
                val m = regex.find(line) ?: return@mapNotNull null
                val id = m.groupValues[1]
                val name = m.groupValues.getOrNull(2).orEmpty()
                id to name
            }.toList()

            if (!displayName.isNullOrBlank()) {
                parsed.firstOrNull { it.second.equals(displayName, ignoreCase = true) }?.let {
                    return it.first
                }
            }
            if (displayId == Display.DEFAULT_DISPLAY) {
                return parsed.firstOrNull()?.first
            }
            if (parsed.size >= 2) {
                return parsed.last().first
            }
        }
        return null
    }

    /**
     * Kills any orphaned previous MouseUserService process left behind after an
     * APK upgrade or abrupt app termination so stale helpers never linger.
     */
    private fun reapStaleHelpers() {
        runCatching {
            val selfPid = Process.myPid()
            var reaped = 0
            File("/proc").listFiles()?.forEach { entry ->
                val pid = entry.name.toIntOrNull() ?: return@forEach
                if (pid == selfPid) return@forEach
                val cmdline = runCatching {
                    File(entry, "cmdline").readText().replace('\u0000', ' ').trim()
                }.getOrNull() ?: return@forEach
                if (cmdline.contains(APP_PACKAGE_PREFIX) && cmdline.contains(HELPER_PROCESS_TAG)) {
                    runCatching {
                        Process.killProcess(pid)
                        reaped++
                        Log.w(TAG, "Reaped stale helper pid=$pid ($cmdline)")
                    }
                }
            }
            if (reaped > 0) {
                Log.i(TAG, "Reaped $reaped stale helper process(es)")
            }
        }.onFailure {
            Log.w(TAG, "reapStaleHelpers skipped: ${it.message}")
        }
    }

    private fun scheduleUiCursorUpdate(x: Float, y: Float, pressed: Boolean) {
        pendingUiX = x
        pendingUiY = y
        pendingUiPressed = pressed
        if (uiUpdateScheduled.compareAndSet(false, true)) {
            uiHandler.post(uiCursorUpdateRunnable)
        }
    }

    private fun attachShellOverlaySync(displayId: Int, cursorScale: Float): SurfaceFlingerCursorOverlay.AttachResult {
        var result = SurfaceFlingerCursorOverlay.AttachResult(false, "NONE", 1920, 1080, "timeout")
        runOnUiSync(2000L) {
            val shellCtx = resolveShellContext()
            if (shellCtx == null) {
                result = SurfaceFlingerCursorOverlay.AttachResult(false, "NONE", 1920, 1080, "no shell context")
                return@runOnUiSync
            }
            val dm = shellCtx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            val display = dm?.getDisplay(displayId)
            if (display == null) {
                shellOverlay?.detach()
                result = SurfaceFlingerCursorOverlay.AttachResult(false, "NONE", 1920, 1080, "display #$displayId missing")
                return@runOnUiSync
            }
            val overlay = shellOverlay ?: SurfaceFlingerCursorOverlay(uiHandler).also { shellOverlay = it }
            result = overlay.attachToDisplay(
                display = display,
                initialScale = cursorScale,
                preservePosition = false
            )
        }
        return result
    }

    private fun detachShellOverlaySync() {
        runOnUiSync(1000L) {
            shellOverlay?.detach()
        }
    }

    private fun runOnUiSync(timeoutMs: Long, block: () -> Unit) {
        if (Looper.myLooper() == uiHandler.looper) {
            runCatching(block)
            return
        }
        val latch = CountDownLatch(1)
        uiHandler.post {
            try {
                runCatching(block)
            } finally {
                latch.countDown()
            }
        }
        runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }
    }

    private fun resolveShellContext(): Context? {
        cachedShellContext?.let { return it }

        val base: Context? = injectedContext ?: runCatching {
            val atClass = Class.forName("android.app.ActivityThread")
            val current = atClass.getMethod("currentActivityThread").invoke(null)
                ?: atClass.getMethod("systemMain").invoke(null)
            atClass.getMethod("getSystemContext").invoke(current) as? Context
        }.onFailure {
            Log.w(TAG, "ActivityThread systemContext lookup failed: ${it.message}")
        }.getOrNull()

        if (base == null) return null

        val shellCtx = runCatching {
            base.createPackageContext(SHELL_PACKAGE, Context.CONTEXT_IGNORE_SECURITY)
        }.onFailure {
            Log.w(TAG, "createPackageContext($SHELL_PACKAGE) failed: ${it.message}")
        }.getOrElse { base }

        cachedShellContext = shellCtx
        return shellCtx
    }

    private fun runShell(cmd: Array<String>): Pair<Int, String> {
        return try {
            val proc = Runtime.getRuntime().exec(cmd)
            val out = BufferedReader(InputStreamReader(proc.inputStream)).use { it.readText() }
            val code = proc.waitFor()
            code to out
        } catch (t: Throwable) {
            -1 to (t.message ?: "")
        }
    }

    private fun toMotionButtonState(mask: Int): Int {
        var state = 0
        if ((mask and 1) != 0) state = state or MotionEvent.BUTTON_PRIMARY
        if ((mask and 2) != 0) state = state or MotionEvent.BUTTON_SECONDARY
        if ((mask and 4) != 0) state = state or MotionEvent.BUTTON_TERTIARY
        if ((mask and 8) != 0) state = state or MotionEvent.BUTTON_BACK
        if ((mask and 16) != 0) state = state or MotionEvent.BUTTON_FORWARD
        return state
    }

    private fun injectMouseMotion(
        action: Int,
        downTime: Long,
        eventTime: Long,
        x: Float,
        y: Float,
        buttonState: Int,
        hScroll: Float,
        vScroll: Float,
        displayId: Int,
        actionButton: Int
    ) {
        val props = arrayOf(MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_MOUSE
        })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
            pressure = if (buttonState != 0) 1.0f else 0.0f
            size = 1.0f
            if (action == MotionEvent.ACTION_SCROLL) {
                setAxisValue(MotionEvent.AXIS_HSCROLL, hScroll)
                setAxisValue(MotionEvent.AXIS_VSCROLL, vScroll)
            }
        })
        val ev = MotionEvent.obtain(
            downTime, eventTime, action, 1, props, coords,
            0, buttonState, 1.0f, 1.0f, 0, 0,
            InputDevice.SOURCE_MOUSE, 0
        )
        try {
            if (actionButton != 0) {
                setMotionActionButton(ev, actionButton)
            }
            if (displayId >= 0) {
                setEventDisplayId(ev, displayId)
            }
            injectInputEventInternal(ev)
        } finally {
            ev.recycle()
        }
    }

    private fun getIInputManager(): Any? {
        cachedInputManager?.let { return it }
        val smClass = Class.forName("android.os.ServiceManager")
        val getService = smClass.getMethod("getService", String::class.java)
        val binder = getService.invoke(null, "input") as? IBinder ?: return null
        val stubClass = Class.forName("android.hardware.input.IInputManager\$Stub")
        val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
        val im = asInterface.invoke(null, binder)
        cachedInputManager = im
        return im
    }

    private fun setMotionActionButton(event: MotionEvent, actionButton: Int) {
        runCatching {
            val m = cachedSetActionButtonMethod ?: MotionEvent::class.java.getMethod(
                "setActionButton",
                Int::class.javaPrimitiveType
            ).also { cachedSetActionButtonMethod = it }
            m.invoke(event, actionButton)
        }
    }

    private fun setEventDisplayId(event: InputEvent, displayId: Int) {
        runCatching {
            val m = cachedSetDisplayIdMethod ?: InputEvent::class.java.getMethod(
                "setDisplayId",
                Int::class.javaPrimitiveType
            ).also { cachedSetDisplayIdMethod = it }
            m.invoke(event, displayId)
        }
    }

    private fun injectInputEventInternal(event: InputEvent): Boolean {
        val im = getIInputManager() ?: return false
        val m = cachedInjectMethod ?: im.javaClass.getMethod(
            "injectInputEvent",
            InputEvent::class.java,
            Int::class.javaPrimitiveType
        ).also { cachedInjectMethod = it }
        return m.invoke(im, event, INJECT_INPUT_EVENT_MODE_ASYNC) as? Boolean ?: false
    }
}
