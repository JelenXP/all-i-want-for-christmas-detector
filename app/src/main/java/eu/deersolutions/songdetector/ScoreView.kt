package eu.deersolutions.songdetector

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Historie shody: jeden sloupek = jeden krok (0,256 s), nejnovější vpravo.
 * Hodnoty jsou procenta výchozího prahu. Přerušovaná čára je práh; jde chytit prstem
 * (nebo šipkami) a posunout po celých bodech skóre. Sloupky nad ní mají barvu akcentu.
 */
class ScoreView(ctx: Context, attrs: AttributeSet?) : View(ctx, attrs) {

    /** Volá se při posunu čáry; [done] = prst zvednut (uložit). */
    var onThresholdChange: ((step: Int, done: Boolean) -> Unit)? = null

    private var scores = IntArray(0)
    private var step = Config.MIN_MATCHES
    private var dragging = false
    private val dp = resources.displayMetrics.density

    /** Pevná stupnice, aby čára při tažení neposkakovala: 0 až 260 % výchozího prahu. */
    private val maxLevel = DetectorState.MAX_STEP * DetectorState.DEFAULT_LEVEL / Config.MIN_MATCHES + 10

    private fun color(id: Int) = ContextCompat.getColor(context, id)
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = color(R.color.bar) }
    private val hitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = color(R.color.accent) }
    private val gapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = color(R.color.hairline) }
    private val basePaint = Paint().apply { color = color(R.color.hairline); strokeWidth = 1 * dp }
    private val thrPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 1.5f * dp
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(4 * dp, 4 * dp), 0f)
    }
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
        fontFeatureSettings = "tnum"
    }
    private val r = RectF()

    private val top get() = 10 * dp
    private val bottom get() = height - 1 * dp
    private val knobR = 7 * dp
    private val chartW get() = width - (labelPaint.measureText(context.getString(R.string.chart_threshold, 25)) + knobR * 2 + 10 * dp)

    init {
        isFocusable = true
        updateDescription()
    }

    fun setScores(s: IntArray) { scores = s; invalidate() }

    fun setThresholdStep(s: Int) {
        if (dragging) return
        step = s; updateDescription(); invalidate()
    }

    private fun levelOf(step: Int) = step * DetectorState.DEFAULT_LEVEL / Config.MIN_MATCHES
    private fun y(level: Int) = bottom - (bottom - top) * minOf(level, maxLevel) / maxLevel
    private fun stepAtY(yPx: Float): Int {
        val level = (bottom - yPx) / (bottom - top) * maxLevel
        return (level * Config.MIN_MATCHES / DetectorState.DEFAULT_LEVEL).roundToInt()
            .coerceIn(DetectorState.MIN_STEP, DetectorState.MAX_STEP)
    }

    override fun onDraw(c: Canvas) {
        val cw = chartW
        c.drawLine(0f, bottom, cw, bottom, basePaint)

        val thrLevel = levelOf(step)
        val slot = cw / DetectorState.HISTORY
        val barW = slot * 0.6f
        val offset = DetectorState.HISTORY - scores.size
        for (i in scores.indices) {
            val x = (offset + i) * slot + (slot - barW) / 2
            val v = scores[i]
            if (v == DetectorState.NO_SCORE) {
                c.drawCircle(x + barW / 2, bottom - 2 * dp, 1.5f * dp, gapPaint)
                continue
            }
            val yTop = minOf(y(v), bottom - 2 * dp)
            r.set(x, yTop, x + barW, bottom)
            c.drawRoundRect(r, barW / 2, barW / 2, if (v >= thrLevel) hitPaint else barPaint)
        }

        // čára prahu s úchytem
        val active = dragging || isFocused
        val lineColor = color(if (active) R.color.accent else R.color.text_muted)
        thrPaint.color = lineColor
        knobPaint.color = lineColor
        labelPaint.color = color(if (active) R.color.accent_text else R.color.text_secondary)
        val ty = y(thrLevel)
        c.drawLine(0f, ty, cw, ty, thrPaint)
        val kx = cw + 4 * dp + knobR
        c.drawCircle(kx, ty, if (dragging) knobR * 1.25f else knobR, knobPaint)
        val fm = labelPaint.fontMetrics
        c.drawText(context.getString(R.string.chart_threshold, step), kx + knobR + 6 * dp, ty - (fm.ascent + fm.descent) / 2, labelPaint)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // chytit jen poblíž čáry, jinde nechat stránku rolovat
                if (abs(e.y - y(levelOf(step))) > 28 * dp) return false
                dragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                moveTo(e.y)
                return true
            }
            MotionEvent.ACTION_MOVE -> if (dragging) { moveTo(e.y); return true }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) {
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                onThresholdChange?.invoke(step, true)
                invalidate()
                return true
            }
        }
        return false
    }

    private fun moveTo(yPx: Float) {
        val s = stepAtY(yPx)
        if (s != step) {
            step = s
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            updateDescription()
            onThresholdChange?.invoke(step, false)
        }
        invalidate()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val d = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> 1
            KeyEvent.KEYCODE_DPAD_DOWN -> -1
            else -> return super.onKeyDown(keyCode, event)
        }
        step = (step + d).coerceIn(DetectorState.MIN_STEP, DetectorState.MAX_STEP)
        updateDescription()
        onThresholdChange?.invoke(step, true)
        invalidate()
        return true
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        invalidate()
    }

    private fun updateDescription() {
        contentDescription = context.getString(R.string.chart_desc, step, Config.MIN_MATCHES)
    }
}
