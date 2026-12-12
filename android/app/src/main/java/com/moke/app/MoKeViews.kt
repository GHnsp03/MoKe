package com.moke.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

class TrackpadView(
    context: Context,
    private val engine: MoKeEngine
) : View(context) {

    var sensitivity: Float = MoKeConfig.getSensitivity(context)
    var rightEdgeZoomMode: Boolean = true // true = Z+/Z-, false = kiire kerimine

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0F2430")
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#244A5E")
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val edgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#153243")
        style = Paint.Style.FILL
    }
    private val autoScrollEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0F766E")
        style = Paint.Style.FILL
    }
    private val edgeLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2E6480")
        strokeWidth = 2f
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#88B8D0")
        textSize = 28f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#3B6980")
        textSize = 28f
        textAlign = Paint.Align.CENTER
    }
    private val activeScrollTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val cursorRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#5538BDF8")
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }
    private val dragBadgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E0562B")
        textSize = 30f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val rect = RectF()
    private val density = resources.displayMetrics.density

    private companion object {
        const val ZONE_NONE = 0
        const val ZONE_PAD = 1
        const val ZONE_LEFT_MAG = 2
        const val ZONE_RIGHT_EDGE = 3
        const val ZONE_TWO_FINGER = 4
    }

    private var activeZone = ZONE_NONE
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var edgeAccum = 0f
    private var twoFingerLastY = 0f
    private var twoFingerLastX = 0f
    private var twoFingerDownTime = 0L
    private var twoFingerMoved = false

    private var movedBeyondSlop = false
    private var isDragging = false
    private var longPressFired = false
    private var lastTapTime = 0L
    private var lastLeftEdgeTapTime = 0L

    private var remX = 0f
    private var remY = 0f
    private var touchActive = false
    private var fingerX = 0f
    private var fingerY = 0f

    private var velocityTracker: VelocityTracker? = null
    private var vx = 0f
    private var vy = 0f
    private var inertiaActive = false

    private var autoScrollActive = false
    private var autoScrollStep = 0

    private val longPressRunnable = Runnable {
        if (activeZone == ZONE_PAD && !movedBeyondSlop && !isDragging) {
            longPressFired = true
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            engine.mouseButton("R", "T")
        }
    }

    private val inertiaRunnable = object : Runnable {
        override fun run() {
            if (!inertiaActive) return
            val dt = 0.016f
            val stepX = vx * dt
            val stepY = vy * dt
            if (hypot(stepX, stepY) < 0.7f) {
                inertiaActive = false
                return
            }
            sendAcceleratedDelta(stepX, stepY, allowCurve = false)
            vx *= 0.87f
            vy *= 0.87f
            postOnAnimation(this)
        }
    }

    private val autoScrollRunnable = object : Runnable {
        override fun run() {
            if (!autoScrollActive || autoScrollStep == 0) return
            engine.scrollVertical(autoScrollStep)
            postOnAnimation(this)
        }
    }

    fun stopAutoScroll() {
        if (autoScrollActive) {
            autoScrollActive = false
            autoScrollStep = 0
            removeCallbacks(autoScrollRunnable)
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val edgeW = w * 0.14f
        val r = 18f * density

        rect.set(2f, 2f, w - 2f, h - 2f)
        canvas.drawRoundRect(rect, r, r, bgPaint)

        // Vasak serv (Magnifier W+ / W-)
        canvas.save()
        canvas.clipRect(2f, 2f, edgeW, h - 2f)
        canvas.drawRoundRect(rect, r, r, edgeBgPaint)
        canvas.restore()

        // Parem serv (Z+ / Z- või Keri + Vabakäik)
        canvas.save()
        canvas.clipRect(w - edgeW, 2f, w - 2f, h - 2f)
        canvas.drawRoundRect(rect, r, r, if (autoScrollActive) autoScrollEdgePaint else edgeBgPaint)
        canvas.restore()

        canvas.drawLine(edgeW, 12f, edgeW, h - 12f, edgeLinePaint)
        canvas.drawLine(w - edgeW, 12f, w - edgeW, h - 12f, edgeLinePaint)
        canvas.drawRoundRect(rect, r, r, borderPaint)

        labelPaint.textSize = 11f * density
        canvas.drawText("W+", edgeW / 2f, 24f * density, labelPaint)
        canvas.drawText("LUUP", edgeW / 2f, h / 2f, hintPaint.apply { textSize = 9f * density })
        canvas.drawText("W-", edgeW / 2f, h - 14f * density, labelPaint)

        if (autoScrollActive) {
            activeScrollTextPaint.textSize = 11f * density
            val arrow = if (autoScrollStep < 0) "▼" else "▲"
            canvas.drawText("KERIB", w - edgeW / 2f, h / 2f - 10f * density, activeScrollTextPaint)
            canvas.drawText(arrow, w - edgeW / 2f, h / 2f + 8f * density, activeScrollTextPaint)
        } else {
            val rightTop = if (rightEdgeZoomMode) "Z+" else "▲"
            val rightMid = if (rightEdgeZoomMode) "SUUM" else "KERI"
            val rightBot = if (rightEdgeZoomMode) "Z-" else "▼"
            canvas.drawText(rightTop, w - edgeW / 2f, 24f * density, labelPaint)
            canvas.drawText(rightMid, w - edgeW / 2f, h / 2f, hintPaint)
            canvas.drawText(rightBot, w - edgeW / 2f, h - 14f * density, labelPaint)
        }

        hintPaint.textSize = 11f * density
        if (autoScrollActive) {
            canvas.drawText("Vabakäik aktiivne — puuduta peatamiseks", w / 2f, h - 14f * density, activeScrollTextPaint.apply { textSize = 11f * density })
        } else if (isDragging) {
            canvas.drawText("LOHISTAMINE AKTIIVNE", w / 2f, h / 2f, dragBadgePaint)
        } else {
            canvas.drawText("Puuduta = Vasak | Hoia = Parem | 2x+Hoia = Lohista", w / 2f, h - 14f * density, hintPaint)
        }

        if (touchActive) {
            canvas.drawCircle(fingerX, fingerY, 26f * density, cursorRingPaint)
        }
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (autoScrollActive) {
                    stopAutoScroll()
                    activeZone = ZONE_NONE
                    touchActive = false
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    return true
                }

                inertiaActive = false
                removeCallbacks(inertiaRunnable)
                removeCallbacks(longPressRunnable)

                downX = ev.x
                downY = ev.y
                lastX = ev.x
                lastY = ev.y
                fingerX = ev.x
                fingerY = ev.y
                touchActive = true
                movedBeyondSlop = false
                longPressFired = false
                edgeAccum = 0f

                val edgeW = width * 0.14f
                activeZone = when {
                    ev.x < edgeW -> ZONE_LEFT_MAG
                    ev.x > width - edgeW -> ZONE_RIGHT_EDGE
                    else -> ZONE_PAD
                }

                if (activeZone == ZONE_PAD) {
                    val now = System.currentTimeMillis()
                    if (now - lastTapTime < 260L) {
                        isDragging = true
                        engine.mouseButton("L", "D")
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    } else {
                        isDragging = false
                        postDelayed(longPressRunnable, 420L)
                    }
                    velocityTracker?.recycle()
                    velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
                } else if (activeZone == ZONE_RIGHT_EDGE && !rightEdgeZoomMode) {
                    velocityTracker?.recycle()
                    velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (activeZone == ZONE_NONE) return true
                if (ev.pointerCount == 2) {
                    removeCallbacks(longPressRunnable)
                    if (isDragging) {
                        engine.mouseButton("L", "U")
                        isDragging = false
                    }
                    activeZone = ZONE_TWO_FINGER
                    twoFingerLastX = (ev.getX(0) + ev.getX(1)) / 2f
                    twoFingerLastY = (ev.getY(0) + ev.getY(1)) / 2f
                    twoFingerDownTime = System.currentTimeMillis()
                    twoFingerMoved = false
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (activeZone == ZONE_NONE) return true
                if (activeZone == ZONE_TWO_FINGER && ev.pointerCount >= 2) {
                    val cx = (ev.getX(0) + ev.getX(1)) / 2f
                    val cy = (ev.getY(0) + ev.getY(1)) / 2f
                    val dx = cx - twoFingerLastX
                    val dy = cy - twoFingerLastY
                    if (hypot(dx, dy) > touchSlop * 0.5f) {
                        twoFingerMoved = true
                    }
                    if (abs(dy) >= 2f) {
                        engine.scrollVertical((dy * 2.8f).roundToInt())
                    }
                    if (abs(dx) >= 4f) {
                        engine.scrollHorizontal((-dx * 2.0f).roundToInt())
                    }
                    twoFingerLastX = cx
                    twoFingerLastY = cy
                    return true
                }

                val dx = ev.x - lastX
                val dy = ev.y - lastY
                fingerX = ev.x
                fingerY = ev.y

                if (!movedBeyondSlop && hypot(ev.x - downX, ev.y - downY) > touchSlop) {
                    movedBeyondSlop = true
                    removeCallbacks(longPressRunnable)
                }

                when (activeZone) {
                    ZONE_PAD -> {
                        velocityTracker?.addMovement(ev)
                        if (movedBeyondSlop || isDragging) {
                            sendAcceleratedDelta(dx, dy, allowCurve = true)
                        }
                    }
                    ZONE_LEFT_MAG -> {
                        edgeAccum += dy
                        val step = 28f * density
                        while (edgeAccum <= -step) {
                            edgeAccum += step
                            engine.sendKeyCombo("WIN+ADD")
                            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                        while (edgeAccum >= step) {
                            edgeAccum -= step
                            engine.sendKeyCombo("WIN+SUB")
                            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                    }
                    ZONE_RIGHT_EDGE -> {
                        if (rightEdgeZoomMode) {
                            edgeAccum += dy
                            val step = 28f * density
                            while (edgeAccum <= -step) {
                                edgeAccum += step
                                engine.sendKeyCombo("CTRL+ADD")
                                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                            while (edgeAccum >= step) {
                                edgeAccum -= step
                                engine.sendKeyCombo("CTRL+SUB")
                                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                        } else {
                            velocityTracker?.addMovement(ev)
                            val scrollAmt = (-dy * 3.8f).roundToInt()
                            if (scrollAmt != 0) {
                                engine.scrollVertical(scrollAmt)
                            }
                        }
                    }
                }

                lastX = ev.x
                lastY = ev.y
                invalidate()
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (activeZone == ZONE_TWO_FINGER) {
                    val dt = System.currentTimeMillis() - twoFingerDownTime
                    if (!twoFingerMoved && dt < 280L) {
                        engine.mouseButton("R", "T")
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    }
                    activeZone = ZONE_NONE
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressRunnable)
                touchActive = false
                val cancelled = ev.actionMasked == MotionEvent.ACTION_CANCEL

                if (!cancelled) {
                    when (activeZone) {
                        ZONE_PAD -> {
                            if (isDragging) {
                                engine.mouseButton("L", "U")
                                isDragging = false
                            } else if (!movedBeyondSlop && !longPressFired) {
                                engine.mouseButton("L", "T")
                                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                lastTapTime = System.currentTimeMillis()
                            } else if (movedBeyondSlop) {
                                velocityTracker?.let { vt ->
                                    vt.computeCurrentVelocity(1000, 9000f)
                                    val speed = hypot(vt.xVelocity, vt.yVelocity)
                                    if (speed > 950f) {
                                        vx = vt.xVelocity * 0.45f
                                        vy = vt.yVelocity * 0.45f
                                        inertiaActive = true
                                        postOnAnimation(inertiaRunnable)
                                    }
                                }
                            }
                        }
                        ZONE_LEFT_MAG -> {
                            if (!movedBeyondSlop) {
                                val now = System.currentTimeMillis()
                                if (now - lastLeftEdgeTapTime < 320L) {
                                    engine.sendKeyCombo("WIN+ESC")
                                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                    lastLeftEdgeTapTime = 0L
                                } else {
                                    lastLeftEdgeTapTime = now
                                }
                            }
                        }
                        ZONE_RIGHT_EDGE -> {
                            if (!rightEdgeZoomMode && movedBeyondSlop) {
                                velocityTracker?.let { vt ->
                                    vt.computeCurrentVelocity(1000, 12000f)
                                    val speedDp = abs(vt.yVelocity) / density
                                    if (speedDp > 260f) {
                                        val mag = ((speedDp - 200f) / 14f).coerceIn(25f, 360f).roundToInt()
                                        autoScrollStep = if (vt.yVelocity > 0f) -mag else mag
                                        autoScrollActive = true
                                        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                        postOnAnimation(autoScrollRunnable)
                                    }
                                }
                            }
                        }
                    }
                } else if (isDragging) {
                    engine.mouseButton("L", "U")
                    isDragging = false
                }

                velocityTracker?.recycle()
                velocityTracker = null
                activeZone = ZONE_NONE
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(ev)
    }

    private fun sendAcceleratedDelta(dx: Float, dy: Float, allowCurve: Boolean) {
        val dist = hypot(dx, dy)
        val factor = if (allowCurve) {
            val base = (dist / (6f * density)).coerceIn(0.4f, 3.0f)
            sensitivity * (0.75f + 0.65f * base.pow(1.15f))
        } else {
            sensitivity * 0.9f
        }
        val fx = dx * factor + remX
        val fy = dy * factor + remY
        val ix = fx.toInt()
        val iy = fy.toInt()
        remX = fx - ix
        remY = fy - iy
        if (ix != 0 || iy != 0) {
            engine.moveMouse(ix, iy)
        }
    }
}

class DPadView(
    context: Context,
    private val engine: MoKeEngine
) : View(context) {

    var shiftActive = false
    var altActive = false

    private val density = resources.displayMetrics.density
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#132D3C")
        style = Paint.Style.FILL
    }
    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2B6CB0")
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2E6480")
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val modRectShift = RectF()
    private val modRectAlt = RectF()
    private val padRect = RectF()

    private var currentDir: String? = null
    private var touchingPad = false

    private val repeatRunnable = object : Runnable {
        override fun run() {
            val dir = currentDir ?: return
            fireDirection(dir)
            postDelayed(this, 85L)
        }
    }

    private fun fireDirection(dir: String) {
        val prefix = buildString {
            if (altActive) append("ALT+")
            if (shiftActive) append("SHIFT+")
        }
        engine.sendKeyCombo("$prefix$dir")
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val r = 12f * density
        val modW = 54f * density
        val gap = 6f * density

        modRectShift.set(2f, 2f, modW, h / 2f - gap / 2f)
        modRectAlt.set(2f, h / 2f + gap / 2f, modW, h - 2f)
        padRect.set(modW + gap, 2f, w - 2f, h - 2f)

        canvas.drawRoundRect(modRectShift, r, r, if (shiftActive) activePaint else bgPaint)
        canvas.drawRoundRect(modRectShift, r, r, borderPaint)

        canvas.drawRoundRect(modRectAlt, r, r, if (altActive) activePaint else bgPaint)
        canvas.drawRoundRect(modRectAlt, r, r, borderPaint)

        canvas.drawRoundRect(padRect, r, r, if (touchingPad) activePaint else bgPaint)
        canvas.drawRoundRect(padRect, r, r, borderPaint)

        textPaint.textSize = 13f * density
        canvas.drawText("⇧", modRectShift.centerX(), modRectShift.centerY() + 5f * density, textPaint)
        canvas.drawText("Alt", modRectAlt.centerX(), modRectAlt.centerY() + 5f * density, textPaint)

        val cx = padRect.centerX()
        val cy = padRect.centerY()
        val offX = padRect.width() * 0.28f
        val offY = padRect.height() * 0.28f
        textPaint.textSize = 16f * density
        canvas.drawText("↑", cx, cy - offY + 5f * density, textPaint)
        canvas.drawText("↓", cx, cy + offY + 6f * density, textPaint)
        canvas.drawText("←", cx - offX, cy + 5f * density, textPaint)
        canvas.drawText("→", cx + offX, cy + 5f * density, textPaint)

        textPaint.textSize = 10f * density
        textPaint.color = Color.parseColor("#88B8D0")
        canvas.drawText("NOOLED", cx, cy + 4f * density, textPaint)
        textPaint.color = Color.WHITE
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (modRectShift.contains(ev.x, ev.y)) {
                    shiftActive = !shiftActive
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    invalidate()
                    return true
                }
                if (modRectAlt.contains(ev.x, ev.y)) {
                    altActive = !altActive
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    invalidate()
                    return true
                }
                if (padRect.contains(ev.x, ev.y)) {
                    touchingPad = true
                    updateDir(ev.x, ev.y, startRepeat = true)
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (touchingPad) {
                    updateDir(ev.x, ev.y, startRepeat = false)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touchingPad = false
                currentDir = null
                removeCallbacks(repeatRunnable)
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(ev)
    }

    private fun updateDir(x: Float, y: Float, startRepeat: Boolean) {
        val dx = x - padRect.centerX()
        val dy = y - padRect.centerY()
        val newDir = if (abs(dx) > abs(dy)) {
            if (dx > 0) "RIGHT" else "LEFT"
        } else {
            if (dy > 0) "DOWN" else "UP"
        }
        if (newDir != currentDir) {
            currentDir = newDir
            removeCallbacks(repeatRunnable)
            fireDirection(newDir)
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            postDelayed(repeatRunnable, 320L)
        } else if (startRepeat) {
            fireDirection(newDir)
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            postDelayed(repeatRunnable, 320L)
        }
    }
}

class ActionsRingOverlay(
    context: Context,
    private val onSelect: (MoKeButton) -> Unit,
    private val onClose: () -> Unit
) : View(context) {

    var buttons: List<MoKeButton> = emptyList()

    private val density = resources.displayMetrics.density
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CC071218")
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#18374A")
        style = Paint.Style.FILL
    }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2B6CB0")
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38BDF8")
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }
    private val centerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0B1A22")
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private var hoveredIndex = -1
    private val outerRect = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)

        val cx = width / 2f
        val cy = height / 2f
        val outerR = (minOf(width, height) * 0.44f)
        val innerR = outerR * 0.30f
        val count = buttons.size.coerceAtLeast(1)
        val sweep = 360f / count

        outerRect.set(cx - outerR, cy - outerR, cx + outerR, cy + outerR)

        for (i in 0 until buttons.size) {
            val startDeg = -90f + i * sweep - sweep / 2f
            val paint = if (i == hoveredIndex) highlightPaint else ringPaint
            canvas.drawArc(outerRect, startDeg, sweep, true, paint)
            canvas.drawArc(outerRect, startDeg, sweep, true, borderPaint)

            val midRad = Math.toRadians((-90f + i * sweep).toDouble())
            val labelR = (outerR + innerR) / 2f
            val tx = (cx + labelR * cos(midRad)).toFloat()
            val ty = (cy + labelR * sin(midRad)).toFloat() + 5f * density
            textPaint.textSize = if (buttons.size > 8) 11.5f * density else 13f * density
            canvas.drawText(buttons[i].label, tx, ty, textPaint)
        }

        canvas.drawCircle(cx, cy, innerR, centerPaint)
        canvas.drawCircle(cx, cy, innerR, borderPaint)
        textPaint.textSize = 12f * density
        canvas.drawText("SULGE", cx, cy + 4f * density, textPaint)
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val cx = width / 2f
        val cy = height / 2f
        val outerR = (minOf(width, height) * 0.44f)
        val innerR = outerR * 0.30f
        val dist = hypot(ev.x - cx, ev.y - cy)

        val newHover = if (buttons.isNotEmpty() && dist in innerR..outerR) {
            val deg = ((Math.toDegrees(atan2((ev.y - cy).toDouble(), (ev.x - cx).toDouble())) + 90.0 + 360.0) % 360.0).toFloat()
            val sweep = 360f / buttons.size
            (((deg + sweep / 2f) % 360f) / sweep).toInt().coerceIn(0, buttons.lastIndex)
        } else {
            -1
        }

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                if (newHover != hoveredIndex) {
                    hoveredIndex = newHover
                    if (hoveredIndex >= 0) {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (hoveredIndex in buttons.indices) {
                    val chosen = buttons[hoveredIndex]
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    hoveredIndex = -1
                    invalidate()
                    onSelect(chosen)
                } else {
                    hoveredIndex = -1
                    invalidate()
                    onClose()
                }
                return true
            }
        }
        return true
    }
}
