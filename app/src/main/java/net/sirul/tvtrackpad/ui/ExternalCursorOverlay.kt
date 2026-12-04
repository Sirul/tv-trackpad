package net.sirul.tvtrackpad.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Build
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import kotlin.math.ceil

/**
 * Renders a crisp, GPU-optimized mouse pointer overlay directly on an external
 * Display (TV / HDMI monitor) covering the full physical bounds (including the
 * bottom taskbar).
 *
 * Uses a lightweight transparent container with a small cursor sprite moved via
 * RenderNode translationX/translationY, avoiding full-screen 1080p/4K canvas
 * re-rasterization on every 120Hz frame.
 *
 * Can be attached either from the Shizuku shell UserService using high-priority
 * system window types (TYPE_POINTER / TYPE_SECURE_SYSTEM_OVERLAY / TYPE_DISPLAY_OVERLAY)
 * or from the app process as a fallback using TYPE_APPLICATION_OVERLAY.
 */
class ExternalCursorOverlay(private val baseContext: Context) {

    companion object {
        private const val TAG = "ExternalCursorOverlay"

        // Hidden WindowManager.LayoutParams system window types accessible to UID 2000 (INTERNAL_SYSTEM_WINDOW)
        const val TYPE_SECURE_SYSTEM_OVERLAY = 2015 // FIRST_SYSTEM_WINDOW + 15 (layer 33)
        const val TYPE_POINTER = 2018               // FIRST_SYSTEM_WINDOW + 18 (layer 35)
        const val TYPE_DISPLAY_OVERLAY = 2026       // FIRST_SYSTEM_WINDOW + 26 (layer 27)

        private const val PRIVATE_FLAG_TRUSTED_OVERLAY = 0x20000000

        fun layerTypeName(type: Int): String = when (type) {
            TYPE_POINTER -> "TYPE_POINTER"
            TYPE_SECURE_SYSTEM_OVERLAY -> "TYPE_SECURE_SYSTEM_OVERLAY"
            TYPE_DISPLAY_OVERLAY -> "TYPE_DISPLAY_OVERLAY"
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY -> "TYPE_APPLICATION_OVERLAY"
            else -> "TYPE_$type"
        }
    }

    data class AttachResult(
        val attached: Boolean,
        val layerName: String,
        val width: Int,
        val height: Int,
        val detail: String = ""
    )

    private var windowManager: WindowManager? = null
    private var containerView: FrameLayout? = null
    private var spriteView: CursorSpriteView? = null
    private var attachedDisplayId: Int = Display.INVALID_DISPLAY

    var activeLayerName: String = "NONE"
        private set

    var screenWidth: Int = 1920
        private set
    var screenHeight: Int = 1080
        private set

    var cursorX: Float = 960f
        private set
    var cursorY: Float = 540f
        private set

    var cursorScale: Float = 1.0f
        private set

    private var isVisible: Boolean = true

    val isAttached: Boolean
        get() = containerView != null

    /**
     * Attaches the cursor overlay to [display], trying each window type in [windowTypes]
     * in order until one succeeds.
     */
    fun attachToDisplay(
        display: Display,
        windowTypes: IntArray = intArrayOf(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY),
        packageNameOverride: String? = null,
        initialScale: Float = cursorScale,
        preservePosition: Boolean = false
    ): AttachResult {
        val prevWidth = screenWidth
        val prevHeight = screenHeight
        val prevX = cursorX
        val prevY = cursorY

        cursorScale = initialScale.coerceIn(0.6f, 4.2f)
        detach()

        val displayContext = try {
            baseContext.createDisplayContext(display)
        } catch (t: Throwable) {
            Log.e(TAG, "createDisplayContext failed for display #${display.displayId}", t)
            return AttachResult(false, "NONE", screenWidth, screenHeight, t.message ?: "createDisplayContext failed")
        }

        var lastError = ""
        for (windowType in windowTypes) {
            val typeName = layerTypeName(windowType)
            try {
                val windowContext = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    runCatching {
                        displayContext.createWindowContext(windowType, null)
                    }.getOrElse { displayContext }
                } else {
                    displayContext
                }

                val wm = windowContext.getSystemService(WindowManager::class.java)
                    ?: displayContext.getSystemService(WindowManager::class.java)
                    ?: continue

                val (w, h) = resolveDisplaySize(wm, display)
                screenWidth = w
                screenHeight = h

                if (preservePosition && prevWidth > 0 && prevHeight > 0) {
                    cursorX = ((prevX / prevWidth.toFloat()) * screenWidth).coerceIn(0f, (screenWidth - 1).toFloat())
                    cursorY = ((prevY / prevHeight.toFloat()) * screenHeight).coerceIn(0f, (screenHeight - 1).toFloat())
                } else {
                    cursorX = screenWidth / 2f
                    cursorY = screenHeight / 2f
                }

                val sprite = CursorSpriteView(windowContext, cursorScale)
                val container = FrameLayout(windowContext).apply {
                    clipChildren = false
                    clipToPadding = false
                    addView(sprite, sprite.createLayoutParams())
                }

                val lp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    windowType,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    if (!packageNameOverride.isNullOrBlank()) {
                        packageName = packageNameOverride
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        layoutInDisplayCutoutMode =
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        // Disable inset fitting so the cursor reaches all the way down into the taskbar
                        fitInsetsTypes = 0
                        fitInsetsSides = 0
                    }
                    if (windowType != WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY) {
                        applyTrustedOverlayFlag(this)
                    }
                    softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
                    title = "TVTrackpadCursor"
                }

                wm.addView(container, lp)

                windowManager = wm
                containerView = container
                spriteView = sprite
                attachedDisplayId = display.displayId
                activeLayerName = typeName
                isVisible = true
                applySpritePosition(cursorX, cursorY)

                Log.i(TAG, "Cursor overlay attached ($typeName) on display #${display.displayId} (${screenWidth}x${screenHeight})")
                return AttachResult(true, typeName, screenWidth, screenHeight, "")
            } catch (t: Throwable) {
                lastError = "$typeName: ${t.javaClass.simpleName}: ${t.message}"
                Log.w(TAG, "Failed to attach overlay with $lastError")
            }
        }

        detach()
        return AttachResult(false, "NONE", screenWidth, screenHeight, lastError)
    }

    fun moveBy(dx: Float, dy: Float): Pair<Float, Float> {
        cursorX = (cursorX + dx).coerceIn(0f, (screenWidth - 1).toFloat())
        cursorY = (cursorY + dy).coerceIn(0f, (screenHeight - 1).toFloat())
        applySpritePosition(cursorX, cursorY)
        return cursorX to cursorY
    }

    fun moveTo(x: Float, y: Float) {
        cursorX = x.coerceIn(0f, (screenWidth - 1).toFloat())
        cursorY = y.coerceIn(0f, (screenHeight - 1).toFloat())
        applySpritePosition(cursorX, cursorY)
    }

    fun setPressed(pressed: Boolean) {
        spriteView?.setPressedState(pressed)
    }

    fun setScale(scale: Float) {
        val clamped = scale.coerceIn(0.6f, 4.2f)
        cursorScale = clamped
        val sprite = spriteView ?: return
        sprite.updateUserScale(clamped)
        sprite.layoutParams = sprite.createLayoutParams()
        applySpritePosition(cursorX, cursorY)
    }

    fun setVisible(visible: Boolean, animate: Boolean) {
        val sprite = spriteView ?: return
        if (isVisible == visible && (!visible && sprite.alpha == 0f || visible && sprite.alpha == 1f)) {
            return
        }
        isVisible = visible
        sprite.animate().cancel()
        if (visible) {
            sprite.visibility = View.VISIBLE
            if (animate) {
                sprite.animate().alpha(1f).setDuration(120L).start()
            } else {
                sprite.alpha = 1f
            }
        } else {
            if (animate) {
                sprite.animate()
                    .alpha(0f)
                    .setDuration(250L)
                    .withEndAction {
                        if (!isVisible) {
                            sprite.visibility = View.INVISIBLE
                        }
                    }
                    .start()
            } else {
                sprite.alpha = 0f
                sprite.visibility = View.INVISIBLE
            }
        }
    }

    fun detach() {
        val wm = windowManager
        val container = containerView
        spriteView?.animate()?.cancel()
        windowManager = null
        containerView = null
        spriteView = null
        attachedDisplayId = Display.INVALID_DISPLAY
        activeLayerName = "NONE"
        if (wm != null && container != null) {
            runCatching { wm.removeViewImmediate(container) }
        }
    }

    private fun applySpritePosition(x: Float, y: Float) {
        val sprite = spriteView ?: return
        sprite.translationX = x - sprite.hotspotX
        sprite.translationY = y - sprite.hotspotY
    }

    private fun resolveDisplaySize(wm: WindowManager, display: Display): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            bounds.width().coerceAtLeast(1) to bounds.height().coerceAtLeast(1)
        } else {
            val mode = display.mode
            mode.physicalWidth.coerceAtLeast(1) to mode.physicalHeight.coerceAtLeast(1)
        }
    }

    private fun applyTrustedOverlayFlag(lp: WindowManager.LayoutParams) {
        val appliedMethod = runCatching {
            val m = WindowManager.LayoutParams::class.java.getMethod("setTrustedOverlay")
            m.invoke(lp)
            true
        }.getOrDefault(false)

        if (!appliedMethod) {
            runCatching {
                val field = WindowManager.LayoutParams::class.java.getField("privateFlags")
                val current = field.getInt(lp)
                field.setInt(lp, current or PRIVATE_FLAG_TRUSTED_OVERLAY)
            }
        }
    }

    /**
     * Compact view sized solely to the arrow + click ring bounding box.
     * Position updates happen via RenderNode translationX/translationY on the
     * parent container without re-invoking onDraw().
     */
    private class CursorSpriteView(
        context: Context,
        initialUserScale: Float
    ) : View(context) {

        private val baseScale = (resources.displayMetrics.density * 1.2f).coerceIn(1.25f, 3.0f)
        private var effectiveScale = baseScale * initialUserScale
        private var isPressedState = false

        var hotspotX: Float = 0f
            private set
        var hotspotY: Float = 0f
            private set
        private var spriteWidth: Int = 64
        private var spriteHeight: Int = 64

        private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#66000000")
            style = Paint.Style.FILL
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#AA8AB4F8")
            style = Paint.Style.STROKE
        }
        private val arrowPath = Path()

        init {
            rebuildGeometry(initialUserScale)
        }

        fun updateUserScale(userScale: Float) {
            rebuildGeometry(userScale)
            invalidate()
        }

        fun createLayoutParams(): FrameLayout.LayoutParams {
            return FrameLayout.LayoutParams(spriteWidth, spriteHeight, Gravity.TOP or Gravity.START)
        }

        fun setPressedState(pressed: Boolean) {
            if (isPressedState != pressed) {
                isPressedState = pressed
                fillPaint.color = if (pressed) Color.parseColor("#8AB4F8") else Color.WHITE
                invalidate()
            }
        }

        private fun rebuildGeometry(userScale: Float) {
            effectiveScale = baseScale * userScale.coerceIn(0.6f, 4.2f)
            val s = effectiveScale

            strokePaint.strokeWidth = 2.0f * s
            ringPaint.strokeWidth = 2.4f * s

            hotspotX = ceil(14f * s)
            hotspotY = ceil(14f * s)
            spriteWidth = ceil(hotspotX + 24f * s).toInt().coerceAtLeast(32)
            spriteHeight = ceil(hotspotY + 32f * s).toInt().coerceAtLeast(32)

            // Classic desktop arrow polygon with tip at (0, 0)
            arrowPath.reset()
            arrowPath.moveTo(0f, 0f)
            arrowPath.lineTo(0f, 22f * s)
            arrowPath.lineTo(5.6f * s, 16.8f * s)
            arrowPath.lineTo(9.8f * s, 24.5f * s)
            arrowPath.lineTo(13.0f * s, 22.8f * s)
            arrowPath.lineTo(8.8f * s, 15.2f * s)
            arrowPath.lineTo(15.6f * s, 15.2f * s)
            arrowPath.close()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val s = effectiveScale
            canvas.save()
            canvas.translate(hotspotX, hotspotY)

            if (isPressedState) {
                canvas.drawCircle(0f, 0f, 10f * s, ringPaint)
            }

            // Drop shadow
            canvas.save()
            canvas.translate(1.8f * s, 2.2f * s)
            canvas.drawPath(arrowPath, shadowPaint)
            canvas.restore()

            // Crisp pointer
            canvas.drawPath(arrowPath, fillPaint)
            canvas.drawPath(arrowPath, strokePaint)

            canvas.restore()
        }
    }
}
