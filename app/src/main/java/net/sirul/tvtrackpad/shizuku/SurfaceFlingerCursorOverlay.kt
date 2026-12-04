package net.sirul.tvtrackpad.shizuku

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.hardware.HardwareBuffer
import android.os.Build
import android.os.Handler
import android.util.Log
import android.view.Display
import android.view.Surface
import android.view.SurfaceControl
import kotlin.math.ceil

/**
 * Renders the mouse cursor directly via SurfaceFlinger (SurfaceControl) from
 * the Shizuku shell (UID 2000) process.
 *
 * Unlike WindowManager.addView() (which rejects standalone app_process PIDs
 * with "Unknown pid=... uid=2000"), SurfaceControl talks directly to
 * SurfaceFlinger and places the cursor sprite at layer Integer.MAX_VALUE on
 * the external display's layerStack, drawing above the taskbar, app drawer,
 * and all SystemUI windows without requiring any AccessibilityService.
 */
class SurfaceFlingerCursorOverlay(private val uiHandler: Handler) {

    companion object {
        private const val TAG = "SFCursorOverlay"
        private const val TOP_LAYER = Int.MAX_VALUE
    }

    data class AttachResult(
        val attached: Boolean,
        val layerName: String,
        val width: Int,
        val height: Int,
        val detail: String = ""
    )

    private var surfaceSession: Any? = null
    private var surfaceControl: SurfaceControl? = null
    private var blastBufferQueue: Any? = null
    private var legacySurface: Surface? = null

    private var normalHwBitmap: Bitmap? = null
    private var pressedHwBitmap: Bitmap? = null
    private var normalSwBitmap: Bitmap? = null
    private var pressedSwBitmap: Bitmap? = null
    private var useDirectHardwareBuffer: Boolean = false

    private var baseDensity: Float = 1.0f
    private var userScale: Float = 1.0f
    private var hotspotX: Float = 0f
    private var hotspotY: Float = 0f
    private var spriteWidth: Int = 64
    private var spriteHeight: Int = 64

    var screenWidth: Int = 1920
        private set
    var screenHeight: Int = 1080
        private set
    var cursorX: Float = 960f
        private set
    var cursorY: Float = 540f
        private set

    private var isPressed: Boolean = false
    private var isVisible: Boolean = true
    private var currentAlpha: Float = 1f
    private var fadeAnimator: ValueAnimator? = null

    val isAttached: Boolean
        get() = surfaceControl?.isValid == true

    fun attachToDisplay(
        display: Display,
        initialScale: Float,
        preservePosition: Boolean
    ): AttachResult {
        val prevW = screenWidth
        val prevH = screenHeight
        val prevX = cursorX
        val prevY = cursorY

        detach()

        userScale = initialScale.coerceIn(0.6f, 4.2f)

        val info = queryDisplayInfo(display)
        screenWidth = info.width
        screenHeight = info.height
        baseDensity = (info.densityDpi / 160f).coerceAtLeast(1.0f)

        if (preservePosition && prevW > 0 && prevH > 0) {
            cursorX = ((prevX / prevW.toFloat()) * screenWidth).coerceIn(0f, (screenWidth - 1).toFloat())
            cursorY = ((prevY / prevH.toFloat()) * screenHeight).coerceIn(0f, (screenHeight - 1).toFloat())
        } else {
            cursorX = screenWidth / 2f
            cursorY = screenHeight / 2f
        }

        return try {
            rebuildBitmaps()

            val session = runCatching {
                Class.forName("android.view.SurfaceSession").getDeclaredConstructor().newInstance()
            }.getOrNull()
            surfaceSession = session

            val builder: SurfaceControl.Builder = if (session != null) {
                runCatching {
                    val sessionClass = Class.forName("android.view.SurfaceSession")
                    SurfaceControl.Builder::class.java
                        .getDeclaredConstructor(sessionClass)
                        .newInstance(session)
                }.getOrElse { SurfaceControl.Builder() }
            } else {
                SurfaceControl.Builder()
            }

            builder.setName("TVTrackpadCursor")
            builder.setOpaque(false)
            builder.setHidden(false)
            builder.setFormat(PixelFormat.RGBA_8888)

            val isBlast = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching {
                    val m = SurfaceControl.Builder::class.java.getMethod("setBLASTLayer")
                    m.invoke(builder)
                    true
                }.getOrDefault(false)
            } else {
                false
            }

            if (!isBlast) {
                builder.setBufferSize(spriteWidth, spriteHeight)
            }

            val sc = builder.build()
            if (!sc.isValid) {
                return AttachResult(false, "NONE", screenWidth, screenHeight, "SurfaceControl invalid")
            }
            surfaceControl = sc

            val tx = SurfaceControl.Transaction()
            val layerStackApplied = applyLayerStack(tx, sc, info.layerStack)
            if (!layerStackApplied) {
                tx.close()
                detach()
                return AttachResult(false, "NONE", screenWidth, screenHeight, "setLayerStack unavailable")
            }

            tx.setLayer(sc, TOP_LAYER)
            applyTrustedOverlay(tx, sc)
            tx.setPosition(sc, cursorX - hotspotX, cursorY - hotspotY)
            tx.setAlpha(sc, 1f)
            tx.setVisibility(sc, true)

            val bufferMode = attachInitialBuffer(sc, tx, isBlast)
            if (bufferMode == null) {
                tx.close()
                detach()
                return AttachResult(false, "NONE", screenWidth, screenHeight, "buffer upload failed")
            }

            tx.apply()
            tx.close()

            isPressed = false
            isVisible = true
            currentAlpha = 1f

            val layerTag = "SURFACE_FLINGER:$bufferMode(ls=${info.layerStack})"
            Log.i(TAG, "Attached $layerTag on display #${display.displayId} (${screenWidth}x${screenHeight})")
            AttachResult(true, layerTag, screenWidth, screenHeight, "")
        } catch (t: Throwable) {
            val detail = "SF: ${t.javaClass.simpleName}: ${t.message}"
            Log.w(TAG, "Failed to attach SurfaceFlinger cursor: $detail", t)
            detach()
            AttachResult(false, "NONE", screenWidth, screenHeight, detail)
        }
    }

    fun moveTo(x: Float, y: Float) {
        val sc = surfaceControl ?: return
        if (!sc.isValid) return
        cursorX = x.coerceIn(0f, (screenWidth - 1).toFloat())
        cursorY = y.coerceIn(0f, (screenHeight - 1).toFloat())
        SurfaceControl.Transaction().use { tx ->
            tx.setPosition(sc, cursorX - hotspotX, cursorY - hotspotY)
            tx.apply()
        }
    }

    fun setPressed(pressed: Boolean) {
        val sc = surfaceControl ?: return
        if (!sc.isValid || isPressed == pressed) return
        isPressed = pressed
        pushCurrentSpriteBuffer(sc)
    }

    fun setScale(scale: Float) {
        val sc = surfaceControl ?: return
        if (!sc.isValid) return
        val clamped = scale.coerceIn(0.6f, 4.2f)
        if (userScale == clamped) return
        userScale = clamped
        rebuildBitmaps()

        if (useDirectHardwareBuffer && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val hw = (if (isPressed) pressedHwBitmap else normalHwBitmap)?.hardwareBuffer ?: return
            SurfaceControl.Transaction().use { tx ->
                tx.setBuffer(sc, hw)
                tx.setPosition(sc, cursorX - hotspotX, cursorY - hotspotY)
                tx.apply()
            }
        } else {
            resizeQueueOrSurface(sc)
            pushCurrentSpriteBuffer(sc)
            SurfaceControl.Transaction().use { tx ->
                tx.setPosition(sc, cursorX - hotspotX, cursorY - hotspotY)
                tx.apply()
            }
        }
    }

    fun setVisible(visible: Boolean, animate: Boolean) {
        val sc = surfaceControl ?: return
        if (!sc.isValid) return
        if (isVisible == visible && ((visible && currentAlpha >= 0.99f) || (!visible && currentAlpha <= 0.01f))) {
            return
        }
        isVisible = visible
        fadeAnimator?.cancel()
        fadeAnimator = null

        if (!animate) {
            currentAlpha = if (visible) 1f else 0f
            SurfaceControl.Transaction().use { tx ->
                tx.setAlpha(sc, currentAlpha)
                tx.setVisibility(sc, visible)
                tx.apply()
            }
            return
        }

        val startAlpha = currentAlpha
        val endAlpha = if (visible) 1f else 0f
        if (visible) {
            SurfaceControl.Transaction().use { tx ->
                tx.setVisibility(sc, true)
                tx.apply()
            }
        }

        val animator = ValueAnimator.ofFloat(startAlpha, endAlpha).apply {
            duration = if (visible) 120L else 250L
            addUpdateListener { anim ->
                val activeSc = surfaceControl ?: return@addUpdateListener
                if (!activeSc.isValid) return@addUpdateListener
                val a = anim.animatedValue as Float
                currentAlpha = a
                SurfaceControl.Transaction().use { tx ->
                    tx.setAlpha(activeSc, a)
                    if (!isVisible && a <= 0.01f) {
                        tx.setVisibility(activeSc, false)
                    }
                    tx.apply()
                }
            }
        }
        fadeAnimator = animator
        animator.start()
    }

    fun detach() {
        fadeAnimator?.cancel()
        fadeAnimator = null

        val surf = legacySurface
        legacySurface = null
        runCatching { surf?.release() }

        val bbq = blastBufferQueue
        blastBufferQueue = null
        if (bbq != null) {
            runCatching { bbq.javaClass.getMethod("destroy").invoke(bbq) }
        }

        val sc = surfaceControl
        surfaceControl = null
        if (sc != null) {
            runCatching {
                if (sc.isValid) {
                    SurfaceControl.Transaction().use { tx ->
                        tx.reparent(sc, null)
                        tx.apply()
                    }
                }
                sc.release()
            }
        }

        surfaceSession = null
        useDirectHardwareBuffer = false
        recycleBitmaps()
    }

    private fun attachInitialBuffer(
        sc: SurfaceControl,
        tx: SurfaceControl.Transaction,
        isBlast: Boolean
    ): String? {
        // Path A (API 33+): HardwareBuffer directly on BLAST SurfaceControl
        if (isBlast && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val hw = normalHwBitmap?.hardwareBuffer
            if (hw != null) {
                tx.setBuffer(sc, hw)
                useDirectHardwareBuffer = true
                return "HWBUF"
            }
        }

        // Path B (API 31+): BLASTBufferQueue -> Surface -> lockCanvas
        if (isBlast && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val created = runCatching {
                val bbqClass = Class.forName("android.graphics.BLASTBufferQueue")
                val ctor = bbqClass.getConstructor(
                    String::class.java,
                    SurfaceControl::class.java,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType
                )
                val bbq = ctor.newInstance(
                    "TVTrackpadCursor",
                    sc,
                    spriteWidth,
                    spriteHeight,
                    PixelFormat.RGBA_8888
                )
                val surf = bbqClass.getMethod("createSurface").invoke(bbq) as Surface
                blastBufferQueue = bbq
                legacySurface = surf
                drawBitmapToSurface(surf, normalSwBitmap)
                true
            }.getOrDefault(false)
            if (created) {
                useDirectHardwareBuffer = false
                return "BBQ"
            }
        }

        // Path C (API 29-30): Surface(SurfaceControl) -> lockCanvas
        return runCatching {
            val surf = Surface(sc)
            legacySurface = surf
            drawBitmapToSurface(surf, normalSwBitmap)
            useDirectHardwareBuffer = false
            "SURF"
        }.getOrNull()
    }

    private fun pushCurrentSpriteBuffer(sc: SurfaceControl) {
        if (useDirectHardwareBuffer && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val hw = (if (isPressed) pressedHwBitmap else normalHwBitmap)?.hardwareBuffer ?: return
            SurfaceControl.Transaction().use { tx ->
                tx.setBuffer(sc, hw)
                tx.apply()
            }
        } else {
            val surf = legacySurface ?: return
            val bmp = if (isPressed) pressedSwBitmap else normalSwBitmap
            drawBitmapToSurface(surf, bmp)
        }
    }

    private fun resizeQueueOrSurface(sc: SurfaceControl) {
        val bbq = blastBufferQueue
        if (bbq != null) {
            runCatching {
                val update = bbq.javaClass.getMethod(
                    "update",
                    SurfaceControl::class.java,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType
                )
                update.invoke(bbq, sc, spriteWidth, spriteHeight, PixelFormat.RGBA_8888)
            }
        } else {
            SurfaceControl.Transaction().use { tx ->
                tx.setBufferSize(sc, spriteWidth, spriteHeight)
                tx.apply()
            }
        }
    }

    private fun drawBitmapToSurface(surface: Surface, bitmap: Bitmap?) {
        if (bitmap == null || !surface.isValid) return
        runCatching {
            val canvas = surface.lockCanvas(null)
            try {
                canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                canvas.drawBitmap(bitmap, 0f, 0f, null)
            } finally {
                surface.unlockCanvasAndPost(canvas)
            }
        }
    }

    private fun rebuildBitmaps() {
        val baseScale = (baseDensity * 1.2f).coerceIn(1.25f, 3.0f)
        val s = baseScale * userScale

        hotspotX = ceil(14f * s)
        hotspotY = ceil(14f * s)
        spriteWidth = ceil(hotspotX + 24f * s).toInt().coerceAtLeast(32)
        spriteHeight = ceil(hotspotY + 32f * s).toInt().coerceAtLeast(32)

        val newNormalSw = renderArrowBitmap(s, pressed = false)
        val newPressedSw = renderArrowBitmap(s, pressed = true)

        var newNormalHw: Bitmap? = null
        var newPressedHw: Bitmap? = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            newNormalHw = runCatching { newNormalSw.copy(Bitmap.Config.HARDWARE, false) }.getOrNull()
            newPressedHw = runCatching { newPressedSw.copy(Bitmap.Config.HARDWARE, false) }.getOrNull()
        }

        val oldNormalSw = normalSwBitmap
        val oldPressedSw = pressedSwBitmap
        val oldNormalHw = normalHwBitmap
        val oldPressedHw = pressedHwBitmap

        normalSwBitmap = newNormalSw
        pressedSwBitmap = newPressedSw
        normalHwBitmap = newNormalHw
        pressedHwBitmap = newPressedHw

        // Defer recycling old hardware bitmaps slightly so SurfaceFlinger finishes latching the new buffer
        uiHandler.postDelayed({
            runCatching { oldNormalSw?.recycle() }
            runCatching { oldPressedSw?.recycle() }
            runCatching { oldNormalHw?.recycle() }
            runCatching { oldPressedHw?.recycle() }
        }, 200L)
    }

    private fun recycleBitmaps() {
        runCatching { normalSwBitmap?.recycle() }
        runCatching { pressedSwBitmap?.recycle() }
        runCatching { normalHwBitmap?.recycle() }
        runCatching { pressedHwBitmap?.recycle() }
        normalSwBitmap = null
        pressedSwBitmap = null
        normalHwBitmap = null
        pressedHwBitmap = null
    }

    private fun renderArrowBitmap(s: Float, pressed: Boolean): Bitmap {
        val bmp = Bitmap.createBitmap(spriteWidth, spriteHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.translate(hotspotX, hotspotY)

        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#66000000")
            style = Paint.Style.FILL
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (pressed) Color.parseColor("#8AB4F8") else Color.WHITE
            style = Paint.Style.FILL
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = 2.0f * s
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#AA8AB4F8")
            style = Paint.Style.STROKE
            strokeWidth = 2.4f * s
        }

        val arrowPath = Path().apply {
            moveTo(0f, 0f)
            lineTo(0f, 22f * s)
            lineTo(5.6f * s, 16.8f * s)
            lineTo(9.8f * s, 24.5f * s)
            lineTo(13.0f * s, 22.8f * s)
            lineTo(8.8f * s, 15.2f * s)
            lineTo(15.6f * s, 15.2f * s)
            close()
        }

        if (pressed) {
            canvas.drawCircle(0f, 0f, 10f * s, ringPaint)
        }

        canvas.save()
        canvas.translate(1.8f * s, 2.2f * s)
        canvas.drawPath(arrowPath, shadowPaint)
        canvas.restore()

        canvas.drawPath(arrowPath, fillPaint)
        canvas.drawPath(arrowPath, strokePaint)

        return bmp
    }

    private data class DisplayMeta(val width: Int, val height: Int, val densityDpi: Int, val layerStack: Int)

    private fun queryDisplayInfo(display: Display): DisplayMeta {
        val mode = display.mode
        var width = mode?.physicalWidth?.coerceAtLeast(1) ?: 1920
        var height = mode?.physicalHeight?.coerceAtLeast(1) ?: 1080
        var densityDpi = 160
        var layerStack = display.displayId

        runCatching {
            val diClass = Class.forName("android.view.DisplayInfo")
            val di = diClass.getDeclaredConstructor().newInstance()
            val getInfo = Display::class.java.getMethod("getDisplayInfo", diClass)
            val ok = getInfo.invoke(display, di) as? Boolean ?: false
            if (ok) {
                val lw = diClass.getField("logicalWidth").getInt(di)
                val lh = diClass.getField("logicalHeight").getInt(di)
                val dpi = diClass.getField("logicalDensityDpi").getInt(di)
                val ls = diClass.getField("layerStack").getInt(di)
                if (lw > 0 && lh > 0) {
                    width = lw
                    height = lh
                }
                if (dpi > 0) {
                    densityDpi = dpi
                }
                layerStack = ls
            }
        }

        return DisplayMeta(width, height, densityDpi, layerStack)
    }

    private fun applyLayerStack(tx: SurfaceControl.Transaction, sc: SurfaceControl, layerStack: Int): Boolean {
        return runCatching {
            val m = SurfaceControl.Transaction::class.java.getMethod(
                "setLayerStack",
                SurfaceControl::class.java,
                Int::class.javaPrimitiveType
            )
            m.invoke(tx, sc, layerStack)
            true
        }.getOrDefault(false)
    }

    private fun applyTrustedOverlay(tx: SurfaceControl.Transaction, sc: SurfaceControl) {
        val okBool = runCatching {
            val m = SurfaceControl.Transaction::class.java.getMethod(
                "setTrustedOverlay",
                SurfaceControl::class.java,
                Boolean::class.javaPrimitiveType
            )
            m.invoke(tx, sc, true)
            true
        }.getOrDefault(false)

        if (!okBool) {
            runCatching {
                val m = SurfaceControl.Transaction::class.java.getMethod(
                    "setTrustedOverlay",
                    SurfaceControl::class.java,
                    Int::class.javaPrimitiveType
                )
                m.invoke(tx, sc, 1) // TRUSTED_OVERLAY_ENABLED
            }
        }
    }
}
