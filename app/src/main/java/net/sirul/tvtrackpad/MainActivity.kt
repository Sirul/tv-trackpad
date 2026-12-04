package net.sirul.tvtrackpad

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.view.Display
import android.view.HapticFeedbackConstants
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.switchmaterial.SwitchMaterial
import net.sirul.tvtrackpad.shizuku.MouseUserService
import net.sirul.tvtrackpad.ui.ExternalCursorOverlay
import net.sirul.tvtrackpad.ui.TrackpadView
import rikka.shizuku.Shizuku
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.widget.LinearLayout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    companion object {
        private const val REQ_SHIZUKU_PERMISSION = 1001
        private const val PREFS_NAME = "tv_trackpad_prefs"
        private const val KEY_SENSITIVITY = "sensitivity"
        private const val KEY_SCROLL_SENS = "scroll_sensitivity"
        private const val KEY_ACCEL = "acceleration"
        private const val KEY_NATURAL_SCROLL = "natural_scroll"
        private const val KEY_DISPLAY_MODE = "display_mode"
        private const val KEY_CURSOR_SCALE = "cursor_scale"
        private const val KEY_AUTO_HIDE_SEC = "auto_hide_sec"
        private const val KEY_CUSTOM_MEDIA_APPS = "custom_media_apps"

        private const val MODE_AUTO_EXTERNAL = -2
        private const val DEFAULT_AUTO_HIDE_SEC = 5
        private const val DEFAULT_CURSOR_SCALE = 1.0f
        private const val CLIP_LABEL_TEMP = "TVTrackpadTempPaste"
        private const val REPEAT_INITIAL_DELAY_MS = 350L
        private const val REPEAT_INTERVAL_MS = 95L
        private const val RELEASES_URL = "https://github.com/Sirul/tv-trackpad/releases"

        private val AUTO_HIDE_OPTIONS_SEC = intArrayOf(0, 3, 5, 10, 30)

        // Curated streaming & media packages declared in AndroidManifest <queries>
        private val CURATED_MEDIA_APPS = listOf(
            "com.netflix.mediaclient" to "Netflix",
            "com.google.android.youtube" to "YouTube",
            "com.amazon.avod.thirdpartyclient" to "Prime Video",
            "com.disney.disneyplus" to "Disney+",
            "com.wbd.stream" to "Max",
            "com.hbo.hbonow" to "HBO",
            "com.movistarplus.android" to "Movistar+",
            "com.telefonica.yomvi" to "Movistar+",
            "com.skyshowtime.skyshowtime.google" to "SkyShowtime",
            "com.apple.atve.androidtv.appletv" to "Apple TV",
            "com.cbs.app" to "Paramount+",
            "com.filmin.android" to "Filmin",
            "com.atresplayer.android" to "Atresplayer",
            "es.rtve.play" to "RTVE Play",
            "com.rtve.actualidad" to "RTVE Play",
            "com.mitele.android" to "Mitele",
            "com.plexapp.android" to "Plex",
            "org.xbmc.kodi" to "Kodi",
            "org.jellyfin.mobile" to "Jellyfin",
            "com.stremio.one" to "Stremio",
            "org.videolan.vlc" to "VLC",
            "tv.twitch.android.app" to "Twitch",
            "com.spotify.music" to "Spotify",
            "com.google.android.apps.youtube.music" to "YT Music",
            "com.crunchyroll.crunchyroid" to "Crunchyroll",
            "tv.pluto.android" to "Pluto TV",
            "com.dazn" to "DAZN",
            "com.courville.nova" to "Nova Video"
        )
    }

    private data class MediaAppEntry(
        val packageName: String,
        val label: String,
        val icon: Drawable?,
        val isCustom: Boolean
    )

    // Views
    private lateinit var rootContainer: View
    private lateinit var topBar: View
    private lateinit var statusDot: View
    private lateinit var statusTitle: TextView
    private lateinit var statusSubtitle: TextView
    private lateinit var btnAction: MaterialButton
    private lateinit var btnScreenshot: MaterialButton
    private lateinit var btnOled: MaterialButton
    private lateinit var btnSettings: MaterialButton
    private lateinit var keyboardBar: View
    private lateinit var editSendText: EditText
    private lateinit var btnBackspace: MaterialButton
    private lateinit var btnSendText: MaterialButton
    private lateinit var trackpadView: TrackpadView
    private lateinit var btnLeftClick: MaterialButton
    private lateinit var btnRightClick: MaterialButton
    private lateinit var mediaAppsSection: View
    private lateinit var mediaAppsContainer: LinearLayout
    private lateinit var mediaControlsSection: View
    private lateinit var btnMediaRewind: MaterialButton
    private lateinit var btnMediaPlayPause: MaterialButton
    private lateinit var btnMediaForward: MaterialButton
    private lateinit var btnVolDown: MaterialButton
    private lateinit var btnVolMute: MaterialButton
    private lateinit var btnVolUp: MaterialButton
    private lateinit var btnRemoteMode: MaterialButton
    private lateinit var btnBack: MaterialButton
    private lateinit var btnApps: MaterialButton
    private lateinit var btnRecents: MaterialButton
    private lateinit var btnKeyboard: MaterialButton
    private lateinit var mouseButtonsRow: View
    private lateinit var navRow: View

    private var isRemoteMode = false
    private val customMediaApps = mutableListOf<Pair<String, String>>()

    // Fallback app-side visual cursor overlay (used only if shell system overlay is unavailable)
    private lateinit var fallbackCursorOverlay: ExternalCursorOverlay

    // Shizuku & IPC
    private val ipcExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var mouseService: IMouseService? = null
    private var isServiceBound = false
    @Volatile
    private var currentButtonsMask = 0

    // Zero-lag coalescing accumulator for high-rate 120Hz+ touch moves
    private val moveLock = Any()
    private var pendingVScroll = 0f
    private var pendingHScroll = 0f
    private var pendingDirectX = 0f
    private var pendingDirectY = 0f
    private var hasPendingDirectPos = false
    private var flushScheduled = false

    // Display & cursor state
    private lateinit var displayManager: DisplayManager
    private var selectedDisplayPref: Int = MODE_AUTO_EXTERNAL
    private var activeTargetDisplayId: Int = -1
    private var screenWidth: Int = 1920
    private var screenHeight: Int = 1080
    private var cursorX: Float = 960f
    private var cursorY: Float = 540f
    private var cursorScale: Float = DEFAULT_CURSOR_SCALE
    private var isCursorLocateBoosted: Boolean = false
    private var autoHideSec: Int = DEFAULT_AUTO_HIDE_SEC
    private var shellOverlayActive: Boolean = false
    private var activeShellLayerName: String = "NONE"
    private var isActivityForeground: Boolean = false
    private var isCursorVisible: Boolean = true
    private var oledMode = false
    private var pendingOverlayPermissionAction = false

    private val autoHideRunnable = Runnable {
        if (isActivityForeground && currentButtonsMask == 0) {
            applyCursorVisible(visible = false, animate = true)
        }
    }

    private val cursorLocateRestoreRunnable = Runnable {
        if (isCursorLocateBoosted) {
            isCursorLocateBoosted = false
            applyEffectiveCursorScale(cursorScale)
        }
    }

    private val displayChangeDebounceRunnable = Runnable {
        if (mouseService != null && isServiceBound) {
            startVirtualMouse(preservePosition = true)
        }
    }

    private val userServiceArgs: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(packageName, MouseUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("mouse_direct")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (service != null && service.pingBinder()) {
                mouseService = IMouseService.Stub.asInterface(service)
                isServiceBound = true
                startVirtualMouse(preservePosition = false)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            mouseService = null
            isServiceBound = false
            shellOverlayActive = false
            activeShellLayerName = "NONE"
            runOnUiThread {
                mainHandler.removeCallbacks(autoHideRunnable)
                mainHandler.removeCallbacks(cursorLocateRestoreRunnable)
                isCursorLocateBoosted = false
                fallbackCursorOverlay.detach()
                updateStatus(
                    dotColorRes = R.color.accent_amber,
                    title = getString(R.string.status_disconnected_title),
                    subtitle = getString(R.string.status_disconnected_sub),
                    actionLabel = getString(R.string.btn_connect)
                )
            }
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        runOnUiThread { checkShizukuAndBind() }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        mouseService = null
        isServiceBound = false
        shellOverlayActive = false
        activeShellLayerName = "NONE"
        runOnUiThread {
            mainHandler.removeCallbacks(autoHideRunnable)
            mainHandler.removeCallbacks(cursorLocateRestoreRunnable)
            isCursorLocateBoosted = false
            fallbackCursorOverlay.detach()
            updateStatus(
                dotColorRes = R.color.accent_red,
                title = getString(R.string.status_shizuku_stopped_title),
                subtitle = getString(R.string.status_shizuku_stopped_sub),
                actionLabel = getString(R.string.btn_retry)
            )
        }
    }

    private val permissionResultListener = Shizuku.OnRequestPermissionResultListener { reqCode, grantResult ->
        if (reqCode == REQ_SHIZUKU_PERMISSION) {
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                bindMouseService()
            } else {
                updateStatus(
                    dotColorRes = R.color.accent_red,
                    title = getString(R.string.status_permission_denied_title),
                    subtitle = getString(R.string.status_permission_denied_sub),
                    actionLabel = getString(R.string.btn_authorize)
                )
            }
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = onDisplaysChanged()
        override fun onDisplayRemoved(displayId: Int) = onDisplaysChanged()
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != activeTargetDisplayId || mouseService == null || !isServiceBound) {
                return
            }
            val (newW, newH) = getDisplayDimensions(displayId)
            if (newW != screenWidth || newH != screenHeight) {
                mainHandler.removeCallbacks(displayChangeDebounceRunnable)
                mainHandler.postDelayed(displayChangeDebounceRunnable, 150L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        displayManager = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        fallbackCursorOverlay = ExternalCursorOverlay(applicationContext)

        bindViews()
        applyWindowInsets()
        loadPreferences()
        setupTrackpad()
        setupButtons()

        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionResultListener)
        displayManager.registerDisplayListener(displayListener, mainHandler)

        checkShizukuAndBind()
    }

    override fun onStart() {
        super.onStart()
        isActivityForeground = true
        wakeCursor(animate = false)
    }

    override fun onResume() {
        super.onResume()
        if (pendingOverlayPermissionAction && Settings.canDrawOverlays(this)) {
            pendingOverlayPermissionAction = false
            if (mouseService != null && isServiceBound) {
                startVirtualMouse(preservePosition = true)
            }
        }
    }

    override fun onStop() {
        isActivityForeground = false
        mainHandler.removeCallbacks(autoHideRunnable)
        mainHandler.removeCallbacks(cursorLocateRestoreRunnable)
        if (isCursorLocateBoosted) {
            isCursorLocateBoosted = false
            applyEffectiveCursorScale(cursorScale)
        }
        // Release any held mouse button so nothing remains stuck when leaving the app
        if (currentButtonsMask != 0) {
            currentButtonsMask = 0
            if (!shellOverlayActive) {
                fallbackCursorOverlay.setPressed(false)
            }
            sendButtonStateImmediate()
        }
        applyCursorVisible(visible = false, animate = false)
        super.onStop()
    }

    private fun applyWindowInsets() {
        val basePadding = (12 * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime()
            )
            v.setPadding(
                basePadding + bars.left,
                basePadding + bars.top,
                basePadding + bars.right,
                basePadding + bars.bottom
            )
            insets
        }
        ViewCompat.requestApplyInsets(rootContainer)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(autoHideRunnable)
        mainHandler.removeCallbacks(cursorLocateRestoreRunnable)
        mainHandler.removeCallbacks(displayChangeDebounceRunnable)
        fallbackCursorOverlay.detach()
        displayManager.unregisterDisplayListener(displayListener)
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeRequestPermissionResultListener(permissionResultListener)

        val svc = mouseService
        mouseService = null
        shellOverlayActive = false
        activeShellLayerName = "NONE"
        if (svc != null) {
            runCatching { svc.stopMouse() }
        }
        if (isServiceBound) {
            runCatching { Shizuku.unbindUserService(userServiceArgs, serviceConnection, true) }
            isServiceBound = false
        }
        ipcExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun bindViews() {
        rootContainer = findViewById(R.id.rootContainer)
        topBar = findViewById(R.id.topBar)
        statusDot = findViewById(R.id.statusDot)
        statusTitle = findViewById(R.id.statusTitle)
        statusSubtitle = findViewById(R.id.statusSubtitle)
        btnAction = findViewById(R.id.btnAction)
        btnScreenshot = findViewById(R.id.btnScreenshot)
        btnOled = findViewById(R.id.btnOled)
        btnSettings = findViewById(R.id.btnSettings)
        keyboardBar = findViewById(R.id.keyboardBar)
        editSendText = findViewById(R.id.editSendText)
        btnBackspace = findViewById(R.id.btnBackspace)
        btnSendText = findViewById(R.id.btnSendText)
        trackpadView = findViewById(R.id.trackpadView)
        btnLeftClick = findViewById(R.id.btnLeftClick)
        btnRightClick = findViewById(R.id.btnRightClick)
        mediaAppsSection = findViewById(R.id.mediaAppsSection)
        mediaAppsContainer = findViewById(R.id.mediaAppsContainer)
        mediaControlsSection = findViewById(R.id.mediaControlsSection)
        btnMediaRewind = findViewById(R.id.btnMediaRewind)
        btnMediaPlayPause = findViewById(R.id.btnMediaPlayPause)
        btnMediaForward = findViewById(R.id.btnMediaForward)
        btnVolDown = findViewById(R.id.btnVolDown)
        btnVolMute = findViewById(R.id.btnVolMute)
        btnVolUp = findViewById(R.id.btnVolUp)
        btnRemoteMode = findViewById(R.id.btnRemoteMode)
        btnBack = findViewById(R.id.btnBack)
        btnApps = findViewById(R.id.btnApps)
        btnRecents = findViewById(R.id.btnRecents)
        btnKeyboard = findViewById(R.id.btnKeyboard)
        mouseButtonsRow = findViewById(R.id.mouseButtonsRow)
        navRow = findViewById(R.id.navRow)
    }

    private fun loadPreferences() {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        trackpadView.sensitivity = prefs.getFloat(KEY_SENSITIVITY, 1.6f)
        trackpadView.scrollSensitivity = prefs.getFloat(KEY_SCROLL_SENS, 1.0f)
        trackpadView.accelerationEnabled = prefs.getBoolean(KEY_ACCEL, true)
        trackpadView.naturalScroll = prefs.getBoolean(KEY_NATURAL_SCROLL, true)
        selectedDisplayPref = prefs.getInt(KEY_DISPLAY_MODE, MODE_AUTO_EXTERNAL)
        cursorScale = prefs.getFloat(KEY_CURSOR_SCALE, DEFAULT_CURSOR_SCALE).coerceIn(0.6f, 2.5f)
        autoHideSec = prefs.getInt(KEY_AUTO_HIDE_SEC, DEFAULT_AUTO_HIDE_SEC)

        customMediaApps.clear()
        val rawCustom = prefs.getString(KEY_CUSTOM_MEDIA_APPS, "").orEmpty()
        for (line in rawCustom.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val sep = trimmed.indexOf('|')
            if (sep > 0) {
                val pkg = trimmed.substring(0, sep).trim()
                val label = trimmed.substring(sep + 1).trim()
                if (pkg.isNotEmpty()) {
                    customMediaApps.add(pkg to label.ifEmpty { pkg.substringAfterLast('.') })
                }
            } else {
                customMediaApps.add(trimmed to trimmed.substringAfterLast('.'))
            }
        }
    }

    private fun saveCustomMediaApps() {
        val serialized = customMediaApps.joinToString("\n") { "${it.first}|${it.second}" }
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
            .putString(KEY_CUSTOM_MEDIA_APPS, serialized)
            .apply()
    }

    private fun savePreferences() {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
            .putFloat(KEY_SENSITIVITY, trackpadView.sensitivity)
            .putFloat(KEY_SCROLL_SENS, trackpadView.scrollSensitivity)
            .putBoolean(KEY_ACCEL, trackpadView.accelerationEnabled)
            .putBoolean(KEY_NATURAL_SCROLL, trackpadView.naturalScroll)
            .putInt(KEY_DISPLAY_MODE, selectedDisplayPref)
            .putFloat(KEY_CURSOR_SCALE, cursorScale)
            .putInt(KEY_AUTO_HIDE_SEC, autoHideSec)
            .apply()
    }

    private fun setupTrackpad() {
        trackpadView.listener = object : TrackpadView.Listener {
            override fun onInteraction() {
                wakeCursor(animate = false)
            }

            override fun onLocateCursor() {
                triggerCursorLocateBoost()
            }

            override fun onMove(dx: Int, dy: Int) {
                wakeCursor(animate = false)
                cursorX = (cursorX + dx.toFloat()).coerceIn(0f, (screenWidth - 1).toFloat())
                cursorY = (cursorY + dy.toFloat()).coerceIn(0f, (screenHeight - 1).toFloat())
                if (!shellOverlayActive) {
                    fallbackCursorOverlay.moveTo(cursorX, cursorY)
                }
                enqueueDirectUpdate(x = cursorX, y = cursorY)
            }

            override fun onScroll(vScroll: Float, hScroll: Float) {
                wakeCursor(animate = false)
                enqueueDirectUpdate(
                    x = cursorX,
                    y = cursorY,
                    vScroll = vScroll,
                    hScroll = hScroll
                )
            }

            override fun onButtonDown(buttonMask: Int) {
                currentButtonsMask = currentButtonsMask or buttonMask
                wakeCursor(animate = false)
                if (!shellOverlayActive) {
                    fallbackCursorOverlay.setPressed(currentButtonsMask != 0)
                }
                sendButtonStateImmediate()
            }

            override fun onButtonUp(buttonMask: Int) {
                currentButtonsMask = currentButtonsMask and buttonMask.inv()
                if (!shellOverlayActive) {
                    fallbackCursorOverlay.setPressed(currentButtonsMask != 0)
                }
                sendButtonStateImmediate()
                wakeCursor(animate = false)
            }

            override fun onClick(buttonMask: Int) {
                wakeCursor(animate = false)
                val clickX = cursorX
                val clickY = cursorY
                if (!shellOverlayActive) {
                    fallbackCursorOverlay.setPressed(true)
                    mainHandler.postDelayed({ fallbackCursorOverlay.setPressed(currentButtonsMask != 0) }, 90)
                }

                ipcExecutor.execute {
                    val svc = mouseService ?: return@execute
                    runCatching {
                        val downMask = currentButtonsMask or buttonMask
                        svc.sendDirectMouseAt(downMask, clickX, clickY, 0f, 0f)
                        Thread.sleep(20)
                        svc.sendDirectMouseAt(currentButtonsMask, clickX, clickY, 0f, 0f)
                    }
                }
            }
        }
    }

    private fun wakeCursor(animate: Boolean = false) {
        if (!isActivityForeground) return
        if (!isCursorVisible) {
            applyCursorVisible(visible = true, animate = animate)
        }
        rescheduleAutoHide()
    }

    private fun rescheduleAutoHide() {
        mainHandler.removeCallbacks(autoHideRunnable)
        if (isActivityForeground && autoHideSec > 0 && currentButtonsMask == 0) {
            mainHandler.postDelayed(autoHideRunnable, autoHideSec * 1000L)
        }
    }

    private fun applyCursorVisible(visible: Boolean, animate: Boolean) {
        isCursorVisible = visible
        if (shellOverlayActive) {
            ipcExecutor.execute {
                val svc = mouseService ?: return@execute
                runCatching { svc.setCursorVisible(visible, animate) }
            }
        } else if (fallbackCursorOverlay.isAttached) {
            fallbackCursorOverlay.setVisible(visible, animate)
        }
    }

    private fun applyCursorScale(scale: Float) {
        val clamped = scale.coerceIn(0.6f, 2.5f)
        cursorScale = clamped
        isCursorLocateBoosted = false
        mainHandler.removeCallbacks(cursorLocateRestoreRunnable)
        applyEffectiveCursorScale(clamped)
    }

    private fun applyEffectiveCursorScale(effectiveScale: Float) {
        val clamped = effectiveScale.coerceIn(0.6f, 4.2f)
        if (shellOverlayActive) {
            ipcExecutor.execute {
                val svc = mouseService ?: return@execute
                runCatching { svc.setCursorScale(clamped) }
            }
        } else if (fallbackCursorOverlay.isAttached) {
            fallbackCursorOverlay.setScale(clamped)
        }
    }

    private fun triggerCursorLocateBoost() {
        wakeCursor(animate = false)
        val boosted = (cursorScale * 2.3f).coerceIn(2.0f, 3.8f)
        if (!isCursorLocateBoosted) {
            isCursorLocateBoosted = true
            applyEffectiveCursorScale(boosted)
            trackpadView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
        mainHandler.removeCallbacks(cursorLocateRestoreRunnable)
        mainHandler.postDelayed(cursorLocateRestoreRunnable, 1100L)
    }

    private fun enqueueDirectUpdate(x: Float, y: Float, vScroll: Float = 0f, hScroll: Float = 0f) {
        var shouldSchedule = false
        synchronized(moveLock) {
            pendingDirectX = x
            pendingDirectY = y
            hasPendingDirectPos = true
            pendingVScroll += vScroll
            pendingHScroll += hScroll
            if (!flushScheduled) {
                flushScheduled = true
                shouldSchedule = true
            }
        }
        if (shouldSchedule) {
            scheduleFlush()
        }
    }

    private fun scheduleFlush() {
        ipcExecutor.execute {
            while (true) {
                val dirX: Float
                val dirY: Float
                val sendV: Float
                val sendH: Float

                synchronized(moveLock) {
                    if (!hasPendingDirectPos && pendingVScroll == 0f && pendingHScroll == 0f) {
                        flushScheduled = false
                        return@execute
                    }
                    dirX = pendingDirectX
                    dirY = pendingDirectY
                    sendV = pendingVScroll
                    sendH = pendingHScroll
                    hasPendingDirectPos = false
                    pendingVScroll = 0f
                    pendingHScroll = 0f
                }

                val svc = mouseService ?: continue
                runCatching {
                    svc.sendDirectMouseAt(currentButtonsMask, dirX, dirY, sendV, sendH)
                }
            }
        }
    }

    private fun sendButtonStateImmediate() {
        val buttons = currentButtonsMask
        val x = cursorX
        val y = cursorY
        ipcExecutor.execute {
            val svc = mouseService ?: return@execute
            runCatching {
                svc.sendDirectMouseAt(buttons, x, y, 0f, 0f)
            }
        }
    }

    private fun captureExternalScreenshot() {
        val targetId = activeTargetDisplayId
        if (targetId < 0) {
            Toast.makeText(this, R.string.toast_screenshot_no_display, Toast.LENGTH_SHORT).show()
            return
        }
        val svc = mouseService
        if (svc == null) {
            Toast.makeText(this, R.string.toast_screenshot_failed, Toast.LENGTH_SHORT).show()
            return
        }

        btnScreenshot.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        btnScreenshot.isEnabled = false
        btnScreenshot.alpha = 0.5f

        val wasVisible = isCursorVisible
        val useShellOverlay = shellOverlayActive
        if (wasVisible && !useShellOverlay && fallbackCursorOverlay.isAttached) {
            fallbackCursorOverlay.setVisible(false, animate = false)
        }

        ipcExecutor.execute {
            var pendingUri: Uri? = null
            var errorMsg = "unknown"
            try {
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "TVTrackpad_$stamp.png")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(
                        MediaStore.Images.Media.RELATIVE_PATH,
                        "${Environment.DIRECTORY_PICTURES}/TVTrackpad"
                    )
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                pendingUri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                val uri = pendingUri ?: throw IllegalStateException("MediaStore insert returned null")

                if (wasVisible) {
                    if (useShellOverlay) {
                        runCatching { svc.setCursorVisible(false, false) }
                    }
                    runCatching { Thread.sleep(70) }
                }

                val pfd = contentResolver.openFileDescriptor(uri, "w")
                    ?: throw IllegalStateException("Could not open MediaStore fd")
                errorMsg = pfd.use { fd ->
                    svc.captureDisplayScreenshot(targetId, fd)
                }

                if (errorMsg.isEmpty()) {
                    val doneValues = ContentValues().apply {
                        put(MediaStore.Images.Media.IS_PENDING, 0)
                    }
                    contentResolver.update(uri, doneValues, null, null)
                } else {
                    runCatching { contentResolver.delete(uri, null, null) }
                }
            } catch (t: Throwable) {
                errorMsg = t.message ?: t.javaClass.simpleName
                pendingUri?.let { uri -> runCatching { contentResolver.delete(uri, null, null) } }
            } finally {
                if (wasVisible && useShellOverlay && isActivityForeground) {
                    runCatching { svc.setCursorVisible(true, false) }
                }
                val succeeded = errorMsg.isEmpty()
                runOnUiThread {
                    btnScreenshot.isEnabled = true
                    btnScreenshot.alpha = 1f
                    if (wasVisible && isActivityForeground) {
                        if (!shellOverlayActive && fallbackCursorOverlay.isAttached) {
                            fallbackCursorOverlay.setVisible(true, animate = false)
                        }
                        isCursorVisible = true
                        rescheduleAutoHide()
                    }
                    Toast.makeText(
                        this,
                        if (succeeded) R.string.toast_screenshot_saved else R.string.toast_screenshot_failed,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupButtons() {
        btnAction.setOnClickListener {
            if (pendingOverlayPermissionAction) {
                openOverlayPermissionSettings()
            } else {
                checkShizukuAndBind()
            }
        }
        btnScreenshot.setOnClickListener { captureExternalScreenshot() }
        btnSettings.setOnClickListener { showSettingsDialog() }
        btnOled.setOnClickListener { toggleOledMode() }

        // Holdable physical-style mouse buttons (supports click & drag with two hands)
        setupHoldableMouseButton(btnLeftClick, TrackpadView.BTN_LEFT)
        setupHoldableMouseButton(btnRightClick, TrackpadView.BTN_RIGHT)

        // Android-style 5-icon bottom bar: Remote | Back | Apps | Recents | Keyboard
        btnRemoteMode.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            toggleRemoteMode()
        }
        btnBack.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            injectKey(KeyEvent.KEYCODE_BACK)
        }
        btnApps.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            injectKey(KeyEvent.KEYCODE_ALL_APPS)
        }
        btnRecents.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            injectKey(KeyEvent.KEYCODE_APP_SWITCH)
        }

        // TV / Media controls (Volume +/- support hold-to-repeat)
        btnMediaRewind.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            injectKey(KeyEvent.KEYCODE_MEDIA_REWIND)
        }
        btnMediaPlayPause.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            injectKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        }
        btnMediaForward.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            injectKey(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
        }

        setupRepeatableKeyButton(btnVolDown, KeyEvent.KEYCODE_VOLUME_DOWN)
        btnVolMute.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            injectKey(KeyEvent.KEYCODE_VOLUME_MUTE)
        }
        setupRepeatableKeyButton(btnVolUp, KeyEvent.KEYCODE_VOLUME_UP)

        // Keyboard bar toggle
        btnKeyboard.setOnClickListener {
            val showing = keyboardBar.visibility == View.VISIBLE
            if (showing) {
                keyboardBar.visibility = View.GONE
                hideSoftKeyboard()
            } else {
                keyboardBar.visibility = View.VISIBLE
                editSendText.requestFocus()
                showSoftKeyboard()
            }
        }

        btnBackspace.setOnClickListener {
            injectKey(KeyEvent.KEYCODE_DEL)
        }

        btnSendText.setOnClickListener { sendPendingText(pressEnter = false) }

        editSendText.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                sendPendingText(pressEnter = true)
                true
            } else false
        }

        refreshMediaAppStrip()
    }

    private fun toggleRemoteMode() {
        isRemoteMode = !isRemoteMode
        if (isRemoteMode) {
            mediaAppsSection.visibility = View.VISIBLE
            mediaControlsSection.visibility = View.VISIBLE
            btnRemoteMode.setIconResource(R.drawable.ic_touchpad)
            btnRemoteMode.contentDescription = getString(R.string.btn_trackpad)
            val accent = ContextCompat.getColor(this, R.color.accent_blue)
            btnRemoteMode.iconTint = ColorStateList.valueOf(accent)
            btnRemoteMode.strokeColor = ColorStateList.valueOf(accent)
            refreshMediaAppStrip()
        } else {
            mediaAppsSection.visibility = View.GONE
            mediaControlsSection.visibility = View.GONE
            btnRemoteMode.setIconResource(R.drawable.ic_remote)
            btnRemoteMode.contentDescription = getString(R.string.btn_remote)
            val primary = ContextCompat.getColor(this, R.color.text_primary)
            btnRemoteMode.iconTint = ColorStateList.valueOf(primary)
            btnRemoteMode.strokeColor = btnBack.strokeColor
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupRepeatableKeyButton(button: MaterialButton, keyCode: Int) {
        var repeatRunnable: Runnable? = null
        button.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    injectKey(keyCode)
                    val r = object : Runnable {
                        override fun run() {
                            if (v.isPressed) {
                                injectKey(keyCode)
                                mainHandler.postDelayed(this, REPEAT_INTERVAL_MS)
                            }
                        }
                    }
                    repeatRunnable = r
                    mainHandler.postDelayed(r, REPEAT_INITIAL_DELAY_MS)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    repeatRunnable?.let { mainHandler.removeCallbacks(it) }
                    repeatRunnable = null
                    true
                }
                else -> false
            }
        }
    }

    private fun refreshMediaAppStrip() {
        mediaAppsContainer.removeAllViews()
        val entries = mutableListOf<MediaAppEntry>()
        val seenPkgs = HashSet<String>()

        // 1. Auto-detect installed curated media apps declared in <queries> (no QUERY_ALL_PACKAGES needed)
        for ((pkg, fallbackLabel) in CURATED_MEDIA_APPS) {
            if (!seenPkgs.add(pkg)) continue
            val appInfo = runCatching { packageManager.getApplicationInfo(pkg, 0) }.getOrNull()
                ?: continue
            val label = runCatching { packageManager.getApplicationLabel(appInfo).toString() }
                .getOrNull()?.takeIf { it.isNotBlank() } ?: fallbackLabel
            val icon = runCatching { packageManager.getApplicationIcon(appInfo) }.getOrNull()
            entries.add(MediaAppEntry(pkg, label, icon, isCustom = false))
        }

        // 2. Append user-added custom apps
        for ((pkg, customLabel) in customMediaApps) {
            if (!seenPkgs.add(pkg)) continue
            val appInfo = runCatching { packageManager.getApplicationInfo(pkg, 0) }.getOrNull()
            val label = customLabel.ifBlank {
                appInfo?.let { runCatching { packageManager.getApplicationLabel(it).toString() }.getOrNull() }
                    ?: pkg.substringAfterLast('.')
            }
            val icon = appInfo?.let { runCatching { packageManager.getApplicationIcon(it) }.getOrNull() }
            entries.add(MediaAppEntry(pkg, label, icon, isCustom = true))
        }

        val density = resources.displayMetrics.density
        val chipHeight = (40 * density).toInt()
        val chipMarginEnd = (8 * density).toInt()
        val iconSizePx = (20 * density).toInt()

        for (entry in entries) {
            val btn = MaterialButton(this).apply {
                text = entry.label
                textSize = 12f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                isAllCaps = false
                insetTop = 0
                insetBottom = 0
                minWidth = 0
                minimumWidth = 0
                setPadding((12 * density).toInt(), 0, (12 * density).toInt(), 0)
                cornerRadius = (12 * density).toInt()
                backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(this@MainActivity, R.color.surface_elevated)
                )
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                if (entry.icon != null) {
                    icon = entry.icon
                    iconSize = iconSizePx
                    iconTint = null
                    iconPadding = (6 * density).toInt()
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    chipHeight
                ).apply {
                    marginEnd = chipMarginEnd
                }
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    launchMediaAppOnTv(entry)
                }
                if (entry.isCustom) {
                    setOnLongClickListener {
                        showRemoveCustomAppDialog(entry)
                        true
                    }
                }
            }
            mediaAppsContainer.addView(btn)
        }

        // "+" button to add any custom package manually
        val btnAdd = MaterialButton(
            this,
            null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            contentDescription = getString(R.string.remote_add_app)
            if (entries.isEmpty()) {
                text = getString(R.string.remote_add_app)
                textSize = 12f
                isAllCaps = false
                iconPadding = (6 * density).toInt()
                setPadding((12 * density).toInt(), 0, (12 * density).toInt(), 0)
            } else {
                iconPadding = 0
                setPadding(0, 0, 0, 0)
                iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            }
            setIconResource(R.drawable.ic_add)
            iconSize = (20 * density).toInt()
            iconTint = ColorStateList.valueOf(
                ContextCompat.getColor(this@MainActivity, R.color.accent_blue)
            )
            insetTop = 0
            insetBottom = 0
            minWidth = (40 * density).toInt()
            minimumWidth = (40 * density).toInt()
            cornerRadius = (12 * density).toInt()
            layoutParams = LinearLayout.LayoutParams(
                if (entries.isEmpty()) LinearLayout.LayoutParams.WRAP_CONTENT else chipHeight,
                chipHeight
            )
            setOnClickListener { showAddCustomAppDialog() }
        }
        mediaAppsContainer.addView(btnAdd)
    }

    private fun launchMediaAppOnTv(entry: MediaAppEntry) {
        val targetId = activeTargetDisplayId
        Toast.makeText(
            this,
            getString(R.string.remote_launching_app, entry.label),
            Toast.LENGTH_SHORT
        ).show()
        ipcExecutor.execute {
            val svc = mouseService ?: return@execute
            val ok = runCatching { svc.launchAppOnDisplay(entry.packageName, targetId) }
                .getOrDefault(false)
            if (!ok) {
                runOnUiThread {
                    Toast.makeText(
                        this,
                        getString(R.string.remote_launch_failed, entry.label),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun showAddCustomAppDialog() {
        val density = resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (12 * density).toInt(), pad, 0)
        }
        val editPkg = EditText(this).apply {
            hint = getString(R.string.remote_add_app_hint_pkg)
            isSingleLine = true
        }
        val editName = EditText(this).apply {
            hint = getString(R.string.remote_add_app_hint_name)
            isSingleLine = true
        }
        val txtTip = TextView(this).apply {
            text = getString(R.string.remote_add_app_tip)
            textSize = 12f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
            setPadding(0, (8 * density).toInt(), 0, 0)
        }
        container.addView(editPkg)
        container.addView(editName)
        container.addView(txtTip)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.remote_add_app_title)
            .setView(container)
            .setPositiveButton(R.string.remote_add) { _, _ ->
                val pkg = editPkg.text?.toString()?.trim().orEmpty()
                if (pkg.contains('.')) {
                    val label = editName.text?.toString()?.trim().orEmpty()
                        .ifEmpty { pkg.substringAfterLast('.') }
                    customMediaApps.removeAll { it.first == pkg }
                    customMediaApps.add(pkg to label)
                    saveCustomMediaApps()
                    refreshMediaAppStrip()
                }
            }
            .setNegativeButton(R.string.settings_cancel, null)
            .show()
    }

    private fun showRemoveCustomAppDialog(entry: MediaAppEntry) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.remote_remove_app_title)
            .setMessage(getString(R.string.remote_remove_app_msg, entry.label))
            .setPositiveButton(R.string.remote_remove) { _, _ ->
                customMediaApps.removeAll { it.first == entry.packageName }
                saveCustomMediaApps()
                refreshMediaAppStrip()
            }
            .setNegativeButton(R.string.settings_cancel, null)
            .show()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupHoldableMouseButton(button: MaterialButton, buttonBit: Int) {
        button.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    currentButtonsMask = currentButtonsMask or buttonBit
                    wakeCursor(animate = false)
                    if (!shellOverlayActive) {
                        fallbackCursorOverlay.setPressed(currentButtonsMask != 0)
                    }
                    sendButtonStateImmediate()
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    currentButtonsMask = currentButtonsMask and buttonBit.inv()
                    if (!shellOverlayActive) {
                        fallbackCursorOverlay.setPressed(currentButtonsMask != 0)
                    }
                    sendButtonStateImmediate()
                    wakeCursor(animate = false)
                    true
                }
                else -> false
            }
        }
    }

    private fun openOverlayPermissionSettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        runCatching { startActivity(intent) }
    }

    private fun toggleOledMode() {
        oledMode = !oledMode
        trackpadView.oledDimMode = oledMode
        rootContainer.setBackgroundColor(
            if (oledMode) Color.BLACK else ContextCompat.getColor(this, R.color.bg_dark)
        )
        val alpha = if (oledMode) 0.25f else 1.0f
        topBar.alpha = alpha
        mouseButtonsRow.alpha = alpha
        mediaAppsSection.alpha = alpha
        mediaControlsSection.alpha = alpha
        navRow.alpha = alpha
        btnOled.text = if (oledMode) getString(R.string.btn_oled_normal) else getString(R.string.btn_oled)
    }

    private fun checkShizukuAndBind() {
        pendingOverlayPermissionAction = false
        if (!Shizuku.pingBinder()) {
            updateStatus(
                dotColorRes = R.color.accent_red,
                title = getString(R.string.status_shizuku_missing_title),
                subtitle = getString(R.string.status_shizuku_missing_sub),
                actionLabel = getString(R.string.btn_retry)
            )
            return
        }

        if (Shizuku.isPreV11()) {
            updateStatus(
                dotColorRes = R.color.accent_red,
                title = getString(R.string.status_shizuku_outdated_title),
                subtitle = getString(R.string.status_shizuku_outdated_sub),
                actionLabel = null
            )
            return
        }

        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            updateStatus(
                dotColorRes = R.color.accent_amber,
                title = getString(R.string.status_permission_required_title),
                subtitle = getString(R.string.status_permission_required_sub),
                actionLabel = getString(R.string.btn_authorize)
            )
            Shizuku.requestPermission(REQ_SHIZUKU_PERMISSION)
            return
        }

        if (mouseService != null && isServiceBound) {
            startVirtualMouse(preservePosition = false)
        } else {
            bindMouseService()
        }
    }

    private fun bindMouseService() {
        updateStatus(
            dotColorRes = R.color.accent_amber,
            title = getString(R.string.status_starting_title),
            subtitle = getString(R.string.status_starting_sub),
            actionLabel = null
        )
        try {
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
        } catch (t: Throwable) {
            updateStatus(
                dotColorRes = R.color.accent_red,
                title = getString(R.string.status_connect_error_title),
                subtitle = t.message ?: getString(R.string.status_unknown_error),
                actionLabel = getString(R.string.btn_retry)
            )
        }
    }

    private fun resolveTargetDisplayId(): Int {
        val displays = displayManager.displays
        val externalDisplay = displays.firstOrNull { it.displayId != Display.DEFAULT_DISPLAY }
        return when (selectedDisplayPref) {
            MODE_AUTO_EXTERNAL -> externalDisplay?.displayId ?: -1
            else -> {
                if (displays.any { it.displayId == selectedDisplayPref }) {
                    selectedDisplayPref
                } else {
                    externalDisplay?.displayId ?: -1
                }
            }
        }
    }

    private fun getDisplayDimensions(displayId: Int): Pair<Int, Int> {
        val d = if (displayId >= 0) {
            displayManager.getDisplay(displayId)
        } else {
            displayManager.getDisplay(Display.DEFAULT_DISPLAY)
        } ?: return 1920 to 1080

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val dc = applicationContext.createDisplayContext(d)
                val wc = dc.createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
                val wm = wc.getSystemService(WindowManager::class.java)
                val bounds = wm?.maximumWindowMetrics?.bounds
                if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                    return bounds.width() to bounds.height()
                }
            }
        }
        val mode = d.mode
        return if (mode != null) {
            mode.physicalWidth.coerceAtLeast(1) to mode.physicalHeight.coerceAtLeast(1)
        } else {
            1920 to 1080
        }
    }

    private fun onDisplaysChanged() {
        if (mouseService != null && isServiceBound) {
            startVirtualMouse(preservePosition = false)
        }
    }

    private fun startVirtualMouse(preservePosition: Boolean) {
        val targetId = resolveTargetDisplayId()
        val prevWidth = screenWidth
        val prevHeight = screenHeight
        val prevX = cursorX
        val prevY = cursorY
        activeTargetDisplayId = targetId

        val (hintW, hintH) = getDisplayDimensions(targetId)
        val desiredScale = cursorScale

        ipcExecutor.execute {
            val svc = mouseService ?: return@execute

            val startResp = runCatching {
                svc.startMouse(targetId, hintW, hintH, desiredScale)
            }.getOrElse { "ERR:IPC error: ${it.message}" }

            if (startResp.startsWith("ERR:")) {
                val errMsg = startResp.removePrefix("ERR:")
                runOnUiThread {
                    mainHandler.removeCallbacks(cursorLocateRestoreRunnable)
                    isCursorLocateBoosted = false
                    shellOverlayActive = false
                    activeShellLayerName = "NONE"
                    fallbackCursorOverlay.detach()
                    updateStatus(
                        dotColorRes = R.color.accent_red,
                        title = getString(R.string.status_start_error_title),
                        subtitle = errMsg,
                        actionLabel = getString(R.string.btn_retry)
                    )
                }
                return@execute
            }

            val parts = startResp.split("|")
            val layerName = parts.getOrNull(1).orEmpty().ifEmpty { "NONE" }
            val shellW = parts.getOrNull(2)?.toIntOrNull() ?: hintW
            val shellH = parts.getOrNull(3)?.toIntOrNull() ?: hintH
            val shellAttached = (layerName != "NONE" && targetId >= 0)

            // Only grant SYSTEM_ALERT_WINDOW if we need the app-side fallback overlay
            if (!shellAttached && targetId >= 0 && !Settings.canDrawOverlays(this)) {
                runCatching { svc.grantOverlayPermission(packageName) }
            }

            runOnUiThread {
                mainHandler.removeCallbacks(cursorLocateRestoreRunnable)
                isCursorLocateBoosted = false
                var overlayAttached = shellAttached
                var overlayNeedsPermission = false

                if (shellAttached) {
                    fallbackCursorOverlay.detach()
                    shellOverlayActive = true
                    activeShellLayerName = layerName
                    screenWidth = shellW.coerceAtLeast(1)
                    screenHeight = shellH.coerceAtLeast(1)

                    if (preservePosition && prevWidth > 0 && prevHeight > 0) {
                        cursorX = ((prevX / prevWidth.toFloat()) * screenWidth).coerceIn(0f, (screenWidth - 1).toFloat())
                        cursorY = ((prevY / prevHeight.toFloat()) * screenHeight).coerceIn(0f, (screenHeight - 1).toFloat())
                    } else {
                        cursorX = screenWidth / 2f
                        cursorY = screenHeight / 2f
                    }

                    val syncX = cursorX
                    val syncY = cursorY
                    ipcExecutor.execute {
                        runCatching { svc.setCursorPosition(syncX, syncY) }
                    }
                } else {
                    shellOverlayActive = false
                    activeShellLayerName = "NONE"

                    val targetDisplay = if (targetId >= 0) {
                        displayManager.getDisplay(targetId)
                    } else null

                    if (targetDisplay != null) {
                        if (Settings.canDrawOverlays(this)) {
                            val res = fallbackCursorOverlay.attachToDisplay(
                                display = targetDisplay,
                                initialScale = cursorScale,
                                preservePosition = preservePosition
                            )
                            overlayAttached = res.attached
                        } else {
                            overlayNeedsPermission = true
                            fallbackCursorOverlay.detach()
                        }
                    } else {
                        fallbackCursorOverlay.detach()
                    }

                    if (overlayAttached) {
                        screenWidth = fallbackCursorOverlay.screenWidth
                        screenHeight = fallbackCursorOverlay.screenHeight
                        cursorX = fallbackCursorOverlay.cursorX
                        cursorY = fallbackCursorOverlay.cursorY
                        val syncW = screenWidth
                        val syncH = screenHeight
                        ipcExecutor.execute {
                            runCatching { svc.updateDisplaySize(syncW, syncH) }
                        }
                    } else {
                        screenWidth = hintW
                        screenHeight = hintH
                        cursorX = screenWidth / 2f
                        cursorY = screenHeight / 2f
                    }
                }

                pendingOverlayPermissionAction = overlayNeedsPermission
                val displayName = if (targetId >= 0) {
                    displayManager.getDisplay(targetId)?.name
                        ?: getString(R.string.display_fallback_name, targetId)
                } else null

                val subtitle = when {
                    overlayNeedsPermission && displayName != null ->
                        getString(R.string.status_missing_overlay_sub, displayName)
                    overlayAttached && displayName != null ->
                        getString(R.string.status_active_overlay_sub, displayName, screenWidth, screenHeight)
                    else ->
                        getString(R.string.status_waiting_display_sub)
                }

                updateStatus(
                    dotColorRes = if (overlayNeedsPermission) R.color.accent_amber else R.color.accent_green,
                    title = if (targetId >= 0) {
                        getString(R.string.status_active_title)
                    } else {
                        getString(R.string.status_waiting_display_title)
                    },
                    subtitle = subtitle,
                    actionLabel = if (overlayNeedsPermission) getString(R.string.btn_enable_cursor) else null
                )

                if (overlayAttached) {
                    if (isActivityForeground) {
                        isCursorVisible = true
                        rescheduleAutoHide()
                    } else {
                        applyCursorVisible(visible = false, animate = false)
                    }
                }
            }
        }
    }

    private fun injectKey(keyCode: Int) {
        val targetId = activeTargetDisplayId
        ipcExecutor.execute {
            val svc = mouseService ?: return@execute
            runCatching { svc.injectKeyEvent(keyCode, targetId) }
        }
    }

    private fun isDirectlyMappableAscii(text: String): Boolean {
        if (text.any { it.code < 0x20 || it.code > 0x7E }) return false
        return runCatching {
            val kcm = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
            kcm.getEvents(text.toCharArray()) != null
        }.getOrDefault(false)
    }

    private fun sendPendingText(pressEnter: Boolean) {
        val text = editSendText.text?.toString().orEmpty()
        editSendText.setText("")
        val targetId = activeTargetDisplayId

        if (text.isEmpty()) {
            if (pressEnter) {
                injectKey(KeyEvent.KEYCODE_ENTER)
            }
            return
        }

        if (isDirectlyMappableAscii(text)) {
            ipcExecutor.execute {
                val svc = mouseService ?: return@execute
                runCatching {
                    svc.injectText(text, targetId)
                    if (pressEnter) {
                        svc.injectKeyEvent(KeyEvent.KEYCODE_ENTER, targetId)
                    }
                }
            }
            return
        }

        // Non-ASCII / Unicode path (accents, ñ, ¿, ¡, €, emojis):
        // Temporarily place text on clipboard, inject KEYCODE_PASTE, then restore previous clipboard.
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val previousClip = runCatching { clipboard.primaryClip }.getOrNull()
        clipboard.setPrimaryClip(ClipData.newPlainText(CLIP_LABEL_TEMP, text))

        ipcExecutor.execute {
            val svc = mouseService ?: return@execute
            runCatching {
                Thread.sleep(45)
                svc.injectKeyEvent(KeyEvent.KEYCODE_PASTE, targetId)
                if (pressEnter) {
                    Thread.sleep(45)
                    svc.injectKeyEvent(KeyEvent.KEYCODE_ENTER, targetId)
                }
            }
            mainHandler.postDelayed({
                runCatching {
                    val currentLabel = clipboard.primaryClipDescription?.label?.toString()
                    if (currentLabel == CLIP_LABEL_TEMP && previousClip != null) {
                        clipboard.setPrimaryClip(previousClip)
                    }
                }
            }, 400L)
        }
    }

    private fun updateStatus(
        dotColorRes: Int,
        title: String,
        subtitle: String,
        actionLabel: String?
    ) {
        statusDot.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, dotColorRes))
        statusTitle.text = title
        statusSubtitle.text = subtitle
        if (actionLabel != null) {
            btnAction.text = actionLabel
            btnAction.visibility = View.VISIBLE
        } else {
            btnAction.visibility = View.GONE
        }
    }

    private fun showSettingsDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null)
        val spinnerDisplay = view.findViewById<Spinner>(R.id.spinnerDisplay)
        val txtSensLabel = view.findViewById<TextView>(R.id.txtSensitivityLabel)
        val seekSens = view.findViewById<SeekBar>(R.id.seekSensitivity)
        val txtScrollLabel = view.findViewById<TextView>(R.id.txtScrollLabel)
        val seekScroll = view.findViewById<SeekBar>(R.id.seekScroll)
        val txtCursorSizeLabel = view.findViewById<TextView>(R.id.txtCursorSizeLabel)
        val seekCursorSize = view.findViewById<SeekBar>(R.id.seekCursorSize)
        val spinnerAutoHide = view.findViewById<Spinner>(R.id.spinnerAutoHide)
        val switchAccel = view.findViewById<SwitchMaterial>(R.id.switchAcceleration)
        val switchNatural = view.findViewById<SwitchMaterial>(R.id.switchNaturalScroll)
        val txtDiag = view.findViewById<TextView>(R.id.txtDiagInfo)
        val txtVersionReleases = view.findViewById<TextView>(R.id.txtVersionReleases)

        txtVersionReleases.text = getString(R.string.settings_version_releases_fmt, BuildConfig.VERSION_NAME)
        txtVersionReleases.setOnClickListener {
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES_URL)))
            }
        }

        // Snapshot current settings so Cancel / back-dismiss cleanly reverts live previews
        val origSens = trackpadView.sensitivity
        val origScroll = trackpadView.scrollSensitivity
        val origAccel = trackpadView.accelerationEnabled
        val origNatural = trackpadView.naturalScroll
        val origCursorScale = cursorScale
        val origAutoHideSec = autoHideSec
        val origDisplayPref = selectedDisplayPref

        // Display options
        val displayOptions = mutableListOf<Pair<Int, String>>()
        displayOptions.add(MODE_AUTO_EXTERNAL to getString(R.string.settings_display_auto))
        for (d in displayManager.displays) {
            val tag = if (d.displayId == Display.DEFAULT_DISPLAY) {
                getString(R.string.settings_display_phone)
            } else {
                getString(R.string.settings_display_external)
            }
            displayOptions.add(
                d.displayId to getString(R.string.settings_display_item, d.displayId, tag, d.name)
            )
        }

        spinnerDisplay.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            displayOptions.map { it.second }
        )
        val currentIdx = displayOptions.indexOfFirst { it.first == selectedDisplayPref }.coerceAtLeast(0)
        spinnerDisplay.setSelection(currentIdx)

        var chosenDisplayPref = selectedDisplayPref
        spinnerDisplay.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                chosenDisplayPref = displayOptions[pos].first
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        // Sensitivity: 0.5x .. 4.0x (step 0.1)
        seekSens.progress = ((trackpadView.sensitivity - 0.5f) * 10f).toInt().coerceIn(0, 35)
        txtSensLabel.text = String.format(Locale.getDefault(), getString(R.string.settings_sensitivity_fmt), trackpadView.sensitivity)
        seekSens.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val value = 0.5f + progress / 10f
                trackpadView.sensitivity = value
                txtSensLabel.text = String.format(Locale.getDefault(), getString(R.string.settings_sensitivity_fmt), value)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        // Scroll speed: 0.3x .. 3.0x (step 0.1)
        seekScroll.progress = ((trackpadView.scrollSensitivity - 0.3f) * 10f).toInt().coerceIn(0, 27)
        txtScrollLabel.text = String.format(Locale.getDefault(), getString(R.string.settings_scroll_fmt), trackpadView.scrollSensitivity)
        seekScroll.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val value = 0.3f + progress / 10f
                trackpadView.scrollSensitivity = value
                txtScrollLabel.text = String.format(Locale.getDefault(), getString(R.string.settings_scroll_fmt), value)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        // Cursor size: 0.6x .. 2.5x (step 0.1, live preview on TV)
        seekCursorSize.progress = ((cursorScale - 0.6f) * 10f).toInt().coerceIn(0, 19)
        txtCursorSizeLabel.text = String.format(Locale.getDefault(), getString(R.string.settings_cursor_size_fmt), cursorScale)
        seekCursorSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val value = 0.6f + progress / 10f
                txtCursorSizeLabel.text = String.format(Locale.getDefault(), getString(R.string.settings_cursor_size_fmt), value)
                if (fromUser) {
                    wakeCursor(animate = false)
                    applyCursorScale(value)
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        // Auto-hide options
        val autoHideLabels = AUTO_HIDE_OPTIONS_SEC.map { sec ->
            if (sec == 0) {
                getString(R.string.settings_auto_hide_off)
            } else {
                getString(R.string.settings_auto_hide_sec, sec)
            }
        }
        spinnerAutoHide.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            autoHideLabels
        )
        val autoHideIdx = AUTO_HIDE_OPTIONS_SEC.indexOf(autoHideSec).let { if (it >= 0) it else 2 }
        spinnerAutoHide.setSelection(autoHideIdx)

        var chosenAutoHideSec = autoHideSec
        spinnerAutoHide.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                chosenAutoHideSec = AUTO_HIDE_OPTIONS_SEC[pos]
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        switchAccel.isChecked = trackpadView.accelerationEnabled
        switchAccel.setOnCheckedChangeListener { _, checked ->
            trackpadView.accelerationEnabled = checked
        }

        switchNatural.isChecked = trackpadView.naturalScroll
        switchNatural.setOnCheckedChangeListener { _, checked ->
            trackpadView.naturalScroll = checked
        }

        // Fetch live structured diagnostics from UserService
        ipcExecutor.execute {
            val rawDiag = runCatching { mouseService?.statusInfo }.getOrNull()
            val formattedDiag = formatDiagnostics(rawDiag)
            runOnUiThread {
                txtDiag.text = formattedDiag
            }
        }

        var committed = false
        val revertChanges = {
            if (!committed) {
                trackpadView.sensitivity = origSens
                trackpadView.scrollSensitivity = origScroll
                trackpadView.accelerationEnabled = origAccel
                trackpadView.naturalScroll = origNatural
                autoHideSec = origAutoHideSec
                selectedDisplayPref = origDisplayPref
                applyCursorScale(origCursorScale)
            }
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_title)
            .setView(view)
            .setPositiveButton(R.string.settings_save) { _, _ ->
                committed = true
                val displayChanged = chosenDisplayPref != selectedDisplayPref
                selectedDisplayPref = chosenDisplayPref
                autoHideSec = chosenAutoHideSec
                savePreferences()
                rescheduleAutoHide()
                if (displayChanged && mouseService != null) {
                    startVirtualMouse(preservePosition = false)
                    Toast.makeText(this, R.string.toast_display_updated, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.settings_cancel) { _, _ ->
                revertChanges()
            }
            .setNeutralButton(R.string.settings_restart) { _, _ ->
                committed = true
                selectedDisplayPref = chosenDisplayPref
                autoHideSec = chosenAutoHideSec
                savePreferences()
                checkShizukuAndBind()
            }
            .setOnCancelListener {
                revertChanges()
            }
            .show()
    }

    private fun formatDiagnostics(raw: String?): String {
        if (raw.isNullOrBlank()) {
            return getString(R.string.diag_not_connected)
        }
        val parts = raw.split("|")
        if (parts.size < 6) {
            return raw
        }
        val uid = parts[0]
        val isActive = parts[1] == "1"
        val dispId = parts[2].toIntOrNull() ?: -1
        val w = parts[3].toIntOrNull() ?: screenWidth
        val h = parts[4].toIntOrNull() ?: screenHeight
        val shellLayer = parts[5]
        val detail = parts.getOrNull(6).orEmpty()

        val stateStr = if (isActive) {
            getString(R.string.diag_state_active)
        } else {
            getString(R.string.diag_state_inactive)
        }
        val targetStr = if (dispId >= 0) {
            getString(R.string.display_fallback_name, dispId)
        } else {
            getString(R.string.diag_primary_display)
        }

        val layerStr = when {
            shellOverlayActive && shellLayer != "NONE" ->
                getString(R.string.diag_layer_shell_fmt, shellLayer, w, h)
            fallbackCursorOverlay.isAttached -> {
                val base = getString(
                    R.string.diag_layer_fallback_fmt,
                    fallbackCursorOverlay.activeLayerName,
                    fallbackCursorOverlay.screenWidth,
                    fallbackCursorOverlay.screenHeight
                )
                if (detail.isNotBlank()) "$base\n($detail)" else base
            }
            else -> getString(R.string.diag_layer_inactive)
        }

        return getString(R.string.diag_summary_fmt, uid, stateStr, targetStr, w, h, layerStr)
    }

    private fun showSoftKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(editSendText, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideSoftKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(editSendText.windowToken, 0)
    }
}
