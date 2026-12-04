package net.sirul.tvtrackpad.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import net.sirul.tvtrackpad.R
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Precision multitouch trackpad view with:
 * - 1-finger move (sub-pixel accumulation + pointer acceleration)
 * - 1-finger tap -> Left click
 * - Double-tap & hold -> Click-and-drag
 * - 2-finger tap -> Right click
 * - 2-finger drag -> Vertical & horizontal scroll
 * - 3-finger tap -> Middle click
 */
class TrackpadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    companion object {
        const val BTN_LEFT = 1 shl 0
        const val BTN_RIGHT = 1 shl 1
        const val BTN_MIDDLE = 1 shl 2
        const val BTN_BACK = 1 shl 3
        const val BTN_FORWARD = 1 shl 4

        private const val TAP_TIMEOUT_MS = 260L
        private const val DOUBLE_TAP_WINDOW_MS = 260L
        private const val SCROLL_STEP_PX = 28f

        // Shake-to-find cursor detection (macOS-style rapid wiggle)
        private const val WIGGLE_WINDOW_MS = 550L
        private const val WIGGLE_MIN_LEG_DP = 14f
        private const val WIGGLE_MIN_SPEED_DP_MS = 0.35f
        private const val WIGGLE_REQUIRED_REVERSALS = 4
        private const val WIGGLE_COOLDOWN_MS = 300L
    }

    interface Listener {
        fun onInteraction() {}
        fun onLocateCursor() {}
        fun onMove(dx: Int, dy: Int)
        fun onScroll(vScroll: Float, hScroll: Float)
        fun onButtonDown(buttonMask: Int)
        fun onButtonUp(buttonMask: Int)
        fun onClick(buttonMask: Int)
    }

    var listener: Listener? = null
    var sensitivity: Float = 1.6f
    var scrollSensitivity: Float = 1.0f
    var naturalScroll: Boolean = true
    var accelerationEnabled: Boolean = true
    var oledDimMode: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val density = resources.displayMetrics.density
    private val hintLines = arrayOf(
        context.getString(R.string.trackpad_hint_1),
        context.getString(R.string.trackpad_hint_2),
        context.getString(R.string.trackpad_hint_3),
        context.getString(R.string.trackpad_hint_4)
    )

    // Gesture tracking state
    private var gestureDownTime = 0L
    private var maxPointersInGesture = 0
    private var movedBeyondSlop = false

    private var primaryPointerId = MotionEvent.INVALID_POINTER_ID
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var lastMoveTime = 0L

    // Two-finger scroll tracking
    private var lastMidX = 0f
    private var lastMidY = 0f

    // Sub-pixel remainders for smooth pointer movement
    private var moveRemX = 0f
    private var moveRemY = 0f

    // Shake-to-find cursor tracking
    private var wiggleDirX = 0
    private var wiggleDirY = 0
    private var wiggleLegX = 0f
    private var wiggleLegY = 0f
    private var wigglePeakSpeedX = 0f
    private var wigglePeakSpeedY = 0f
    private val wiggleReversals = ArrayDeque<Long>()
    private var lastLocateTriggerTime = 0L

    // Double-tap-and-drag state
    private var lastSingleTapUpTime = 0L
    private var lastSingleTapX = 0f
    private var lastSingleTapY = 0f
    private var isTapDragging = false

    // Active finger positions for subtle visual feedback
    private val activePoints = mutableListOf<Pair<Float, Float>>()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 13f * density
    }
    private val rectF = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val pad = 2f * density
        rectF.set(pad, pad, width - pad, height - pad)
        val cornerRadius = 24f * density

        if (oledDimMode) {
            bgPaint.color = Color.BLACK
            borderPaint.color = Color.parseColor("#1AFFFFFF")
            canvas.drawRoundRect(rectF, cornerRadius, cornerRadius, bgPaint)
            canvas.drawRoundRect(rectF, cornerRadius, cornerRadius, borderPaint)

            if (activePoints.isNotEmpty()) {
                ripplePaint.color = Color.parseColor("#228AB4F8")
                for ((px, py) in activePoints) {
                    canvas.drawCircle(px, py, 34f * density, ripplePaint)
                }
            }
            return
        }

        // Standard dark trackpad look
        bgPaint.color = Color.parseColor("#161922")
        borderPaint.color = if (isTapDragging) {
            Color.parseColor("#8AB4F8")
        } else {
            Color.parseColor("#2A3040")
        }
        canvas.drawRoundRect(rectF, cornerRadius, cornerRadius, bgPaint)
        canvas.drawRoundRect(rectF, cornerRadius, cornerRadius, borderPaint)

        // Subtle dot grid
        dotPaint.color = Color.parseColor("#1EFFFFFF")
        val step = 28f * density
        var y = step
        while (y < height - step / 2f) {
            var x = step
            while (x < width - step / 2f) {
                canvas.drawCircle(x, y, 1.3f * density, dotPaint)
                x += step
            }
            y += step
        }

        // Subtle gesture hints when idle
        if (activePoints.isEmpty()) {
            hintPaint.color = Color.parseColor("#4AFFFFFF")
            val lineSpacing = 24f * density
            val totalHeight = lineSpacing * (hintLines.size - 1)
            val startY = (height / 2f) - (totalHeight / 2f) + (4f * density)
            for (i in hintLines.indices) {
                canvas.drawText(hintLines[i], width / 2f, startY + i * lineSpacing, hintPaint)
            }
        } else {
            ripplePaint.color = if (isTapDragging) {
                Color.parseColor("#448AB4F8")
            } else {
                Color.parseColor("#2E8AB4F8")
            }
            for ((px, py) in activePoints) {
                canvas.drawCircle(px, py, 36f * density, ripplePaint)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val now = SystemClock.uptimeMillis()

        // Update visual active points
        activePoints.clear()
        if (event.actionMasked != MotionEvent.ACTION_UP &&
            event.actionMasked != MotionEvent.ACTION_CANCEL
        ) {
            val ignoreIndex = if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
                event.actionIndex
            } else -1
            for (i in 0 until event.pointerCount) {
                if (i != ignoreIndex) {
                    activePoints.add(event.getX(i) to event.getY(i))
                }
            }
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                listener?.onInteraction()
                gestureDownTime = now
                maxPointersInGesture = 1
                movedBeyondSlop = false
                primaryPointerId = event.getPointerId(0)
                downX = event.x
                downY = event.y
                lastX = downX
                lastY = downY
                lastMoveTime = now
                moveRemX = 0f
                moveRemY = 0f
                resetWiggleTracking()

                // Check for double-tap-and-drag
                val dt = now - lastSingleTapUpTime
                val dist = hypot(downX - lastSingleTapX, downY - lastSingleTapY)
                if (dt <= DOUBLE_TAP_WINDOW_MS && dist <= 48f * density) {
                    isTapDragging = true
                    listener?.onButtonDown(BTN_LEFT)
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                }
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                resetWiggleTracking()
                if (event.pointerCount > maxPointersInGesture) {
                    maxPointersInGesture = event.pointerCount
                }
                if (isTapDragging) {
                    isTapDragging = false
                    listener?.onButtonUp(BTN_LEFT)
                }
                if (event.pointerCount == 2) {
                    lastMidX = (event.getX(0) + event.getX(1)) / 2f
                    lastMidY = (event.getY(0) + event.getY(1)) / 2f
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount == 1 && maxPointersInGesture == 1) {
                    val idx = event.findPointerIndex(primaryPointerId)
                    if (idx >= 0) {
                        val curX = event.getX(idx)
                        val curY = event.getY(idx)
                        val rawDx = curX - lastX
                        val rawDy = curY - lastY
                        lastX = curX
                        lastY = curY

                        if (!movedBeyondSlop) {
                            if (hypot(curX - downX, curY - downY) > touchSlop) {
                                movedBeyondSlop = true
                            }
                        }

                        if (movedBeyondSlop || isTapDragging) {
                            val dtMs = (now - lastMoveTime).coerceAtLeast(1L)
                            val speed = hypot(rawDx, rawDy) / dtMs.toFloat() // px per ms
                            if (!isTapDragging) {
                                trackWiggle(rawDx, rawDy, speed, now)
                            }
                            val accel = if (accelerationEnabled) {
                                1f + min(speed * 0.45f, 1.8f)
                            } else {
                                1f
                            }
                            val scale = sensitivity * accel
                            moveRemX += rawDx * scale
                            moveRemY += rawDy * scale

                            val sendX = moveRemX.roundToInt()
                            val sendY = moveRemY.roundToInt()
                            if (sendX != 0 || sendY != 0) {
                                moveRemX -= sendX
                                moveRemY -= sendY
                                listener?.onMove(sendX, sendY)
                            }
                        }
                        lastMoveTime = now
                    }
                } else if (event.pointerCount >= 2) {
                    val midX = (event.getX(0) + event.getX(1)) / 2f
                    val midY = (event.getY(0) + event.getY(1)) / 2f
                    val rawDx = midX - lastMidX
                    val rawDy = midY - lastMidY
                    lastMidX = midX
                    lastMidY = midY

                    if (!movedBeyondSlop && (abs(rawDx) > 3f || abs(rawDy) > 3f)) {
                        movedBeyondSlop = true
                    }

                    val sign = if (naturalScroll) 1f else -1f
                    val stepPx = SCROLL_STEP_PX * (density / 2.5f).coerceAtLeast(0.75f)
                    val vDelta = (rawDy * scrollSensitivity * sign) / stepPx
                    val hDelta = (rawDx * scrollSensitivity * (-sign)) / stepPx
                    if (abs(vDelta) > 0.002f || abs(hDelta) > 0.002f) {
                        listener?.onScroll(vDelta, hDelta)
                    }
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                // Re-anchor remaining finger so pointer doesn't jump
                val upIndex = event.actionIndex
                if (event.pointerCount == 2) {
                    val remainIndex = if (upIndex == 0) 1 else 0
                    primaryPointerId = event.getPointerId(remainIndex)
                    lastX = event.getX(remainIndex)
                    lastY = event.getY(remainIndex)
                }
            }

            MotionEvent.ACTION_UP -> {
                resetWiggleTracking()
                val duration = now - gestureDownTime
                if (isTapDragging) {
                    isTapDragging = false
                    listener?.onButtonUp(BTN_LEFT)
                } else if (!movedBeyondSlop && duration <= TAP_TIMEOUT_MS) {
                    when (maxPointersInGesture) {
                        1 -> {
                            listener?.onClick(BTN_LEFT)
                            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            lastSingleTapUpTime = now
                            lastSingleTapX = downX
                            lastSingleTapY = downY
                        }
                        2 -> {
                            listener?.onClick(BTN_RIGHT)
                            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            lastSingleTapUpTime = 0L
                        }
                        3 -> {
                            listener?.onClick(BTN_MIDDLE)
                            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            lastSingleTapUpTime = 0L
                        }
                    }
                }
                primaryPointerId = MotionEvent.INVALID_POINTER_ID
                maxPointersInGesture = 0
            }

            MotionEvent.ACTION_CANCEL -> {
                resetWiggleTracking()
                if (isTapDragging) {
                    isTapDragging = false
                    listener?.onButtonUp(BTN_LEFT)
                }
                primaryPointerId = MotionEvent.INVALID_POINTER_ID
                maxPointersInGesture = 0
            }
        }

        invalidate()
        return true
    }

    private fun resetWiggleTracking() {
        wiggleDirX = 0
        wiggleDirY = 0
        wiggleLegX = 0f
        wiggleLegY = 0f
        wigglePeakSpeedX = 0f
        wigglePeakSpeedY = 0f
        wiggleReversals.clear()
    }

    private fun trackWiggle(rawDx: Float, rawDy: Float, speedPxPerMs: Float, now: Long) {
        val speedDpPerMs = speedPxPerMs / density
        val minLegPx = WIGGLE_MIN_LEG_DP * density
        var reversed = false

        if (abs(rawDx) > 1.5f) {
            val dir = if (rawDx > 0f) 1 else -1
            if (wiggleDirX == 0) {
                wiggleDirX = dir
                wiggleLegX = abs(rawDx)
                wigglePeakSpeedX = speedDpPerMs
            } else if (dir == wiggleDirX) {
                wiggleLegX += abs(rawDx)
                if (speedDpPerMs > wigglePeakSpeedX) wigglePeakSpeedX = speedDpPerMs
            } else {
                val legPeak = maxOf(wigglePeakSpeedX, speedDpPerMs)
                if (wiggleLegX >= minLegPx && legPeak >= WIGGLE_MIN_SPEED_DP_MS) {
                    reversed = true
                }
                wiggleDirX = dir
                wiggleLegX = abs(rawDx)
                wigglePeakSpeedX = speedDpPerMs
            }
        }

        if (abs(rawDy) > 1.5f) {
            val dir = if (rawDy > 0f) 1 else -1
            if (wiggleDirY == 0) {
                wiggleDirY = dir
                wiggleLegY = abs(rawDy)
                wigglePeakSpeedY = speedDpPerMs
            } else if (dir == wiggleDirY) {
                wiggleLegY += abs(rawDy)
                if (speedDpPerMs > wigglePeakSpeedY) wigglePeakSpeedY = speedDpPerMs
            } else {
                val legPeak = maxOf(wigglePeakSpeedY, speedDpPerMs)
                if (wiggleLegY >= minLegPx && legPeak >= WIGGLE_MIN_SPEED_DP_MS) {
                    reversed = true
                }
                wiggleDirY = dir
                wiggleLegY = abs(rawDy)
                wigglePeakSpeedY = speedDpPerMs
            }
        }

        if (reversed) {
            wiggleReversals.addLast(now)
            while (wiggleReversals.isNotEmpty() && now - wiggleReversals.first() > WIGGLE_WINDOW_MS) {
                wiggleReversals.removeFirst()
            }
            if (wiggleReversals.size >= WIGGLE_REQUIRED_REVERSALS &&
                now - lastLocateTriggerTime >= WIGGLE_COOLDOWN_MS
            ) {
                lastLocateTriggerTime = now
                listener?.onLocateCursor()
            }
        }
    }
}
