package hu.kardos.naptar

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/** Egy napon belüli elhelyezés (perc 0..1440, oszlop az átfedésekhez). */
object DayLayout {
    class P(val ev: Ev, val s: Int, val e: Int) {
        var col = 0
        var cols = 1
    }

    fun place(evs: List<Ev>, day: LocalDate): List<P> {
        val ds = day.atStartOfDay()
        val de = day.plusDays(1).atStartOfDay()
        val list = mutableListOf<P>()
        for (ev in evs) {
            if (ev.allDay) continue
            if (!ev.startTime.isBefore(de)) continue
            if (!ev.endTime.isAfter(ds) && !(ev.startTime == ev.endTime && !ev.startTime.isBefore(ds))) continue
            val s = ChronoUnit.MINUTES.between(ds, if (ev.startTime.isAfter(ds)) ev.startTime else ds).toInt()
            var e = ChronoUnit.MINUTES.between(ds, if (ev.endTime.isBefore(de)) ev.endTime else de).toInt()
            if (e - s < 20) e = minOf(1440, s + 20)
            list += P(ev, s, e)
        }
        list.sortWith(compareBy<P>({ it.s }, { -it.e }))
        var cluster = mutableListOf<P>()
        var colEnds = mutableListOf<Int>()
        var clusterEnd = -1
        fun flush() {
            for (p in cluster) p.cols = colEnds.size
            cluster = mutableListOf()
            colEnds = mutableListOf()
        }
        for (p in list) {
            if (cluster.isNotEmpty() && p.s >= clusterEnd) flush()
            var placed = false
            for (c in colEnds.indices) {
                if (colEnds[c] <= p.s) {
                    p.col = c; colEnds[c] = p.e; placed = true; break
                }
            }
            if (!placed) {
                p.col = colEnds.size; colEnds.add(p.e)
            }
            cluster.add(p)
            clusterEnd = if (cluster.size == 1) p.e else maxOf(clusterEnd, p.e)
        }
        if (cluster.isNotEmpty()) flush()
        return list
    }
}

/** Napi / többnapos idővonalas nézet (1–7 nap), saját függőleges görgetéssel. */
class TimeGridView(ctx: Context) : View(ctx) {

    var start: LocalDate = LocalDate.now()
        private set
    var days = 1
        private set
    private var evs: List<Ev> = emptyList()

    var onEventClick: ((Ev) -> Unit)? = null
    var onNewClick: ((LocalDateTime) -> Unit)? = null
    var onDayClick: ((LocalDate) -> Unit)? = null
    var onSwipe: ((Int) -> Unit)? = null

    private val d = resources.displayMetrics.density
    private var hourH = 60f * d
    private var fitStart = 8
    private var fitEnd = 22
    private var scrollH = 8f   // görgetés órában (a magasságtól független)
    private val labelW = 38f * d
    private val scrollPx get() = scrollH * hourH
    private var pending: Pair<LocalDate, Int>? = null
    private val hits = mutableListOf<Pair<RectF, Ev>>()

    private val condensed = Typeface.create("sans-serif-condensed", Typeface.NORMAL)
    private val bg = Paint().apply { color = 0xFF202020.toInt() }
    private val headBg = Paint().apply { color = 0xFF141414.toInt() }
    private val line = Paint().apply { color = 0xFF333333.toInt(); strokeWidth = 1f * d }
    private val hourP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = condensed; textSize = 13f * d; color = 0xFFAAAAAA.toInt()
    }
    private val headP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = condensed; textSize = 15f * d; textAlign = Paint.Align.CENTER
    }
    private val box = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = condensed; textSize = 14f * d }

    fun setData(start: LocalDate, days: Int, evs: List<Ev>) {
        val changedRange = start != this.start || days != this.days
        this.start = start
        this.days = days
        this.evs = evs
        if (changedRange) pending = null
        invalidate()
    }

    /** A képernyőt kitöltő órasáv; a nézet erre az időszakra áll. */
    fun fitHours(start: Int, end: Int) {
        fitStart = start.coerceIn(0, 23)
        fitEnd = end.coerceIn(fitStart + 1, 24)
        scrollH = fitStart.toFloat()
        invalidate()
    }

    fun scrollToHour(h: Float) {
        scrollH = h
        invalidate()
    }

    private fun headerH() = if (days > 1) 34f * d else 0f

    private fun allDayRows(): Int {
        var m = 0
        for (i in 0 until days) {
            val day = start.plusDays(i.toLong())
            val n = evs.count { it.allDay && !day.isBefore(it.startDate) && !day.isAfter(it.endDate) }
            if (n > m) m = n
        }
        return minOf(m, 3)
    }

    private val adRowH = 22f * d

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, bg)
        hits.clear()
        val colW = (w - labelW) / days
        val today = LocalDate.now()
        val headerH = headerH()
        val adRows = allDayRows()
        val top = headerH + adRows * adRowH + (if (adRows > 0 || headerH > 0) 2f * d else 0f)
        val gridH = h - top
        // a beállított órasáv (pl. 08–21) pont kitölti a képernyőt
        hourH = maxOf(24f * d, gridH / (fitEnd - fitStart).coerceAtLeast(1))
        scrollH = scrollH.coerceIn(0f, maxOf(0f, 24f - gridH / hourH))

        // fejléc
        if (headerH > 0 || adRows > 0) canvas.drawRect(0f, 0f, w, top, headBg)
        if (headerH > 0) {
            for (i in 0 until days) {
                val day = start.plusDays(i.toLong())
                headP.color = if (day == today) 0xFF8AB4F8.toInt() else 0xFFCCCCCC.toInt()
                headP.isFakeBoldText = day == today
                val cx = labelW + i * colW + colW / 2f
                canvas.drawText("${Hu.daysShort[day.dayOfWeek.value - 1]} ${day.dayOfMonth}", cx, headerH - 11f * d, headP)
            }
        }
        // egész napos események
        for (i in 0 until days) {
            val day = start.plusDays(i.toLong())
            val list = evs.filter { it.allDay && !day.isBefore(it.startDate) && !day.isAfter(it.endDate) }
            for ((k, ev) in list.take(adRows).withIndex()) {
                val x0 = labelW + i * colW + 1f * d
                val y0 = headerH + k * adRowH + 1f * d
                val r = RectF(x0, y0, x0 + colW - 2f * d, y0 + adRowH - 2f * d)
                box.color = ev.color
                canvas.drawRoundRect(r, 3f * d, 3f * d, box)
                tp.color = Colors.onColor(ev.color)
                tp.textSize = 13f * d
                canvas.save()
                canvas.clipRect(r)
                canvas.drawText(ev.title, r.left + 4f * d, r.bottom - 6f * d, tp)
                canvas.restore()
                hits += r to ev
            }
        }

        // idővonal
        canvas.save()
        canvas.clipRect(0f, top, w, h)
        val oy = top - scrollPx
        // mai oszlop
        val ti = java.time.temporal.ChronoUnit.DAYS.between(start, today).toInt()
        if (ti in 0 until days && days > 1) {
            canvas.drawRect(labelW + ti * colW, top, labelW + (ti + 1) * colW, h, Paint().apply { color = 0xFF262A30.toInt() })
        }
        for (hh in 0..24) {
            val y = oy + hh * hourH
            canvas.drawLine(labelW, y, w, y, line)
            if (hh < 24) canvas.drawText(String.format("%02d", hh), 8f * d, y + hourP.textSize + 4f * d, hourP)
        }
        canvas.drawLine(labelW, top, labelW, h, line)
        for (i in 1 until days) {
            val x = labelW + i * colW
            canvas.drawLine(x, top, x, h, line)
        }

        // események
        for (i in 0 until days) {
            val day = start.plusDays(i.toLong())
            val x = labelW + i * colW
            for (p in DayLayout.place(evs, day)) {
                val inner = colW - 2f * d
                val left = x + 1f * d + p.col * inner / p.cols
                val right = left + inner / p.cols - 1f * d
                val y0 = oy + p.s / 60f * hourH
                var y1 = oy + p.e / 60f * hourH
                if (y1 - y0 < 22f * d) y1 = y0 + 22f * d
                val r = RectF(left, y0 + 1f, right, y1 - 1f)
                box.color = p.ev.color
                canvas.drawRect(r, box)
                tp.color = Colors.onColor(p.ev.color)
                tp.textSize = (if (days > 3 || p.cols > 2) 12f else 15f) * d
                val text = if (days <= 2 && p.cols <= 2) {
                    String.format("%02d:%02d ", p.ev.startTime.hour, p.ev.startTime.minute) + p.ev.title
                } else p.ev.title
                drawText(canvas, text, r)
                if (r.bottom > top) hits += r to p.ev
            }
        }

        // "+ Új esemény" jelölő
        pending?.let { (pd, pm) ->
            val i = ChronoUnit.DAYS.between(start, pd).toInt()
            if (i in 0 until days) {
                val x = labelW + i * colW
                val r = RectF(x + 1f * d, oy + pm / 60f * hourH, x + colW - 1f * d, oy + (pm + 60) / 60f * hourH)
                box.color = 0xFFC2B87A.toInt()
                canvas.drawRect(r, box)
                tp.color = 0xFF000000.toInt()
                tp.textSize = 15f * d
                drawText(canvas, "+ Új esemény", r)
            }
        }

        // most vonal
        if (ti in 0 until days) {
            val now = LocalDateTime.now()
            val y = oy + (now.hour * 60 + now.minute) / 60f * hourH
            val x = labelW + ti * colW
            canvas.drawRect(x, y - 1.5f * d, x + colW, y + 1.5f * d, Paint().apply { color = 0xFFFF5252.toInt() })
        }
        canvas.restore()
    }

    private fun drawText(canvas: Canvas, text: String, r: RectF) {
        val pad = 4f * d
        val tw = (r.width() - 2 * pad).toInt()
        if (tw <= 4) return
        val lines = maxOf(1, Math.ceil(((r.height() - 2 * pad) / tp.fontSpacing).toDouble()).toInt())
        val lay = StaticLayout.Builder.obtain(text, 0, text.length, tp, tw)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setMaxLines(lines)
            .build()
        canvas.save()
        canvas.clipRect(r)
        canvas.translate(r.left + pad, r.top + pad * 0.6f)
        lay.draw(canvas)
        canvas.restore()
    }

    private val detector = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (abs(dy) >= abs(dx)) {
                scrollH += dy / hourH
                invalidate()
            }
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (abs(vx) > abs(vy) * 1.5f && abs(vx) > 600) onSwipe?.invoke(if (vx < 0) 1 else -1)
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            for ((r, ev) in hits) {
                if (r.contains(e.x, e.y)) {
                    pending = null
                    onEventClick?.invoke(ev)
                    return true
                }
            }
            val colW = (width - labelW) / days
            if (e.x < labelW) return true
            val i = ((e.x - labelW) / colW).toInt().coerceIn(0, days - 1)
            val day = start.plusDays(i.toLong())
            val headerH = headerH()
            if (e.y < headerH) {
                onDayClick?.invoke(day)
                return true
            }
            val adRows = allDayRows()
            val top = headerH + adRows * adRowH + (if (adRows > 0 || headerH > 0) 2f * d else 0f)
            if (e.y < top) return true
            val minute = (((e.y - top + scrollPx) / hourH) * 60f).toInt()
            val slot = ((minute / 30) * 30).coerceIn(0, 23 * 60 + 30)
            val p = pending
            if (p != null && p.first == day && slot >= p.second && slot < p.second + 60) {
                pending = null
                onNewClick?.invoke(day.atStartOfDay().plusMinutes(p.second.toLong()))
            } else {
                pending = day to slot
            }
            invalidate()
            return true
        }
    })

    override fun onTouchEvent(event: MotionEvent): Boolean {
        detector.onTouchEvent(event)
        return true
    }
}
