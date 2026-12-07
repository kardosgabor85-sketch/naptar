package hu.kardos.naptar

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.IsoFields
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs

class MonthView(ctx: Context) : View(ctx) {

    var month: YearMonth = YearMonth.now()
        private set
    private var byDay: Map<LocalDate, List<Ev>> = emptyMap()

    var onDayClick: ((LocalDate) -> Unit)? = null
    var onSwipe: ((Int) -> Unit)? = null

    private val d = resources.displayMetrics.density
    private val condensed = Typeface.create("sans-serif-condensed", Typeface.NORMAL)

    private val bgPaint = Paint().apply { color = 0xFF202020.toInt() }
    private val todayPaint = Paint().apply { color = 0xFF3A3A3A.toInt() }
    private val linePaint = Paint().apply { color = 0xFF353535.toInt(); strokeWidth = 1f * d }
    private val numPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = condensed; textSize = 21f * d }
    private val weekPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = condensed; textSize = 12f * d; color = 0xFF999999.toInt()
    }
    private val evPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = condensed; textSize = 15f * d }
    private val boxPaint = Paint()

    val firstDay: LocalDate
        get() = month.atDay(1).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    fun setData(m: YearMonth, evs: List<Ev>) {
        month = m
        val first = firstDay
        val last = first.plusDays(41)
        val map = HashMap<LocalDate, MutableList<Ev>>()
        for (ev in evs) {
            var day = if (ev.startDate.isBefore(first)) first else ev.startDate
            while (!day.isAfter(ev.endDate) && !day.isAfter(last)) {
                map.getOrPut(day) { mutableListOf() }.add(ev)
                day = day.plusDays(1)
            }
        }
        byDay = map
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, bgPaint)
        val cw = w / 7f
        val rh = h / 6f
        val today = LocalDate.now()
        val first = firstDay
        val lineH = 19.5f * d

        for (r in 0 until 6) {
            for (col in 0 until 7) {
                val day = first.plusDays((r * 7 + col).toLong())
                val x = col * cw
                val y = r * rh
                val inMonth = YearMonth.from(day) == month
                if (day == today) canvas.drawRect(x, y, x + cw, y + rh, todayPaint)

                numPaint.color = when {
                    day == today -> 0xFFFFFFFF.toInt()
                    inMonth -> 0xFFDDDDDD.toInt()
                    else -> 0xFF777777.toInt()
                }
                numPaint.isFakeBoldText = day == today
                val numText = day.dayOfMonth.toString()
                canvas.drawText(numText, x + 6f * d, y + 25f * d, numPaint)
                if (col == 0) {
                    val wk = day.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR).toString()
                    val nx = x + 6f * d + numPaint.measureText(numText) + 8f * d
                    canvas.drawText(wk, nx, y + 16f * d, weekPaint)
                }

                val list = byDay[day] ?: continue
                canvas.save()
                canvas.clipRect(x, y, x + cw, y + rh)
                var ty = y + 32f * d
                val alpha = if (inMonth) 255 else 140
                for ((i, ev) in list.withIndex()) {
                    if (ty + lineH > y + rh) {
                        val rest = list.size - i
                        evPaint.color = 0xFF999999.toInt()
                        evPaint.alpha = 255
                        canvas.drawText("+$rest", x + cw - evPaint.measureText("+$rest") - 3f * d, y + 18f * d, evPaint)
                        break
                    }
                    if (ev.allDay) {
                        boxPaint.color = ev.color
                        boxPaint.alpha = alpha
                        canvas.drawRect(x + 1f * d, ty + 1f * d, x + cw - 1f * d, ty + lineH - 1f * d, boxPaint)
                        evPaint.color = Colors.onColor(ev.color)
                    } else {
                        evPaint.color = Colors.readable(ev.color)
                    }
                    evPaint.alpha = alpha
                    canvas.drawText(ev.title, x + 4f * d, ty + lineH - 5f * d, evPaint)
                    ty += lineH
                }
                canvas.restore()
            }
        }
        for (r in 1 until 6) canvas.drawLine(0f, r * rh, w, r * rh, linePaint)
        for (c in 1 until 7) canvas.drawLine(c * cw, 0f, c * cw, h, linePaint)
    }

    private val detector = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val col = (e.x / (width / 7f)).toInt().coerceIn(0, 6)
            val row = (e.y / (height / 6f)).toInt().coerceIn(0, 5)
            onDayClick?.invoke(firstDay.plusDays((row * 7 + col).toLong()))
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (abs(vx) > abs(vy)) {
                if (abs(vx) > 600) onSwipe?.invoke(if (vx < 0) 1 else -1)
            } else {
                if (abs(vy) > 600) onSwipe?.invoke(if (vy < 0) 1 else -1)
            }
            return true
        }
    })

    override fun onTouchEvent(event: MotionEvent): Boolean {
        detector.onTouchEvent(event)
        return true
    }
}
