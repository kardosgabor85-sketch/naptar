package hu.kardos.naptar

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

object WeekRenderer {

    /** A bal oldali óraoszlop aránya (egyezik a widget_week.xml súlyaival: 56 / 700). */
    const val LABEL_FRACTION = 56f / 700f

    private class Block(val ev: Ev, val startMin: Int, val endMin: Int) {
        var col = 0
        var cols = 1
    }

    fun render(
        w: Int, h: Int, d: Float, weekStart: LocalDate, evs: List<Ev>,
        startHour: Int, endHour: Int, st: WidgetStyle = WidgetStyle()
    ): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        val condensed = Typeface.create("sans-serif-condensed", Typeface.NORMAL)

        val labelW = w * LABEL_FRACTION
        val colW = (w - labelW) / 7f
        val headerH = (st.headerSize + 11f) * d
        val days = (0..6).map { weekStart.plusDays(it.toLong()) }
        val today = LocalDate.now()

        // egész napos események napokra bontva
        val allDayByDay = days.map { day ->
            evs.filter { it.allDay && !day.isBefore(it.startDate) && !day.isAfter(it.endDate) }
        }
        val adRows = minOf(3, allDayByDay.maxOfOrNull { it.size } ?: 0)
        val adRowH = 17f * d
        val adH = if (adRows > 0) adRows * adRowH + 2f * d else 0f

        val top = headerH + adH
        val bottom = h - 2f * d
        val hours = (endHour - startHour).coerceAtLeast(1)
        val hourH = (bottom - top) / hours

        // --- fejléc: H7 K8 ...
        val letterP = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = condensed; textSize = st.headerSize * d }
        val numP = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = condensed; textSize = st.headerSize * 0.66f * d }
        for ((i, day) in days.withIndex()) {
            val x = labelW + i * colW
            val isToday = day == today
            val c = if (isToday) 0xFFFFFFFF.toInt() else 0xFF9A9A9A.toInt()
            letterP.color = c; numP.color = c
            letterP.isFakeBoldText = isToday
            val letter = Hu.daysShort[day.dayOfWeek.value - 1]
            val num = day.dayOfMonth.toString()
            val lw = letterP.measureText(letter)
            val nw = numP.measureText(num)
            val sx = x + (colW - lw - nw - 1f * d) / 2f
            cv.drawText(letter, sx, headerH - 7f * d, letterP)
            cv.drawText(num, sx + lw + 1f * d, headerH - 7f * d - st.headerSize * 0.42f * d, numP)
        }

        // --- mai oszlop árnyékolása
        val todayIdx = days.indexOf(today)
        val shadeP = Paint()

        // --- zebracsíkozás (minden második óra)
        if (st.zebra > 0) {
            shadeP.color = withAlpha(st.zebraColor, st.zebra * 255 / 100)
            for (k in 0 until hours) {
                if (k % 2 == 1) cv.drawRect(labelW, top + k * hourH, w.toFloat(), top + (k + 1) * hourH, shadeP)
            }
        }
        // --- hétvége
        if (st.weekend > 0) {
            shadeP.color = withAlpha(st.zebraColor, st.weekend * 255 / 100)
            for (i in 5..6) {
                val x = labelW + i * colW
                cv.drawRect(x, top, x + colW, bottom, shadeP)
            }
        }
        // --- mai oszlop
        if (todayIdx >= 0 && st.today > 0) {
            val x = labelW + todayIdx * colW
            shadeP.color = withAlpha(st.todayColor, st.today * 255 / 100)
            cv.drawRect(x, top, x + colW, bottom, shadeP)
        }

        // --- rács
        val lineP = Paint().apply { color = withAlpha(0xFFFFFFFF.toInt(), st.grid * 255 / 100); strokeWidth = maxOf(1f, 0.7f * d) }
        if (st.grid > 0) {
            if (st.hLines) for (k in 1 until hours) {
                val y = top + k * hourH
                cv.drawLine(labelW, y, w.toFloat(), y, lineP)
            }
            if (st.vLines) for (i in 1 until 7) {
                val x = labelW + i * colW
                cv.drawLine(x, top, x, bottom, lineP)
            }
        }

        // --- óra címkék
        val hourP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = condensed
            color = 0xFFAAAAAA.toInt()
            textSize = minOf(st.hourSize * d, hourH * 0.45f)
            textAlign = Paint.Align.CENTER
        }
        for (k in 0 until hours) {
            val y = top + k * hourH + hourP.textSize + 2f * d
            cv.drawText(String.format("%02d", startHour + k), labelW / 2f, y, hourP)
        }

        val boxP = Paint(Paint.ANTI_ALIAS_FLAG)
        val r = (if (st.rounded) 2.5f else 0f) * d
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = condensed }

        // --- egész napos sávok
        for ((i, list) in allDayByDay.withIndex()) {
            val x = labelW + i * colW
            for ((k, ev) in list.take(adRows).withIndex()) {
                val y0 = headerH + k * adRowH
                boxP.color = ev.color
                cv.drawRoundRect(x + 1f * d, y0, x + colW - 1f * d, y0 + adRowH - 1f * d, r, r, boxP)
                tp.color = Colors.onColor(ev.color)
                tp.textSize = (st.eventSize - 1f) * d
                cv.save()
                cv.clipRect(x + 1f * d, y0, x + colW - 1f * d, y0 + adRowH - 1f * d)
                cv.drawText(ev.title, x + 3f * d, y0 + adRowH - 4.5f * d, tp)
                cv.restore()
            }
        }

        // --- időzített események
        val rangeStart = startHour * 60
        val rangeEnd = endHour * 60
        val triP = Paint(Paint.ANTI_ALIAS_FLAG)
        for ((i, day) in days.withIndex()) {
            val x = labelW + i * colW
            val dayStart = day.atStartOfDay()
            val dayEnd = day.plusDays(1).atStartOfDay()
            val blocks = mutableListOf<Block>()
            var aboveColor: Int? = null
            var belowColor: Int? = null
            for (ev in evs) {
                if (ev.allDay) continue
                if (!ev.startTime.isBefore(dayEnd) || !ev.endTime.isAfter(dayStart)) {
                    // nulla hosszú esemény a nap elején is számít
                    if (!(ev.startTime == ev.endTime && !ev.startTime.isBefore(dayStart) && ev.startTime.isBefore(dayEnd))) continue
                }
                val s = minutesOf(if (ev.startTime.isAfter(dayStart)) ev.startTime else dayStart, dayStart)
                var e = minutesOf(if (ev.endTime.isBefore(dayEnd)) ev.endTime else dayEnd, dayStart)
                if (e <= s) e = s + 30
                val vs = maxOf(s, rangeStart)
                val ve = minOf(e, rangeEnd)
                when {
                    ve - vs < 60 && s < rangeStart -> { if (aboveColor == null) aboveColor = ev.color }
                    ve - vs < 60 && e > rangeEnd -> { if (belowColor == null) belowColor = ev.color }
                    else -> blocks += Block(ev, vs, maxOf(ve, vs + 30))
                }
            }
            layoutColumns(blocks)
            for (b in blocks) {
                tp.textSize = (if (b.cols > 2) st.eventSize - 2f else st.eventSize) * d
                val pad = 2.5f * d
                val lineH = tp.fontSpacing
                val y0 = top + (b.startMin - rangeStart) / 60f * hourH
                var y1 = top + (b.endMin - rangeStart) / 60f * hourH
                val minH = lineH + 2 * pad
                if (y1 - y0 < minH) y1 = minOf(bottom, y0 + minH)
                val inner = colW - 2f * d
                val left = x + 1f * d + b.col * inner / b.cols
                val right = left + inner / b.cols - 1f * d
                boxP.color = b.ev.color
                cv.drawRoundRect(left, y0 + 0.5f * d, right, y1 - 0.5f * d, r, r, boxP)

                tp.color = Colors.onColor(b.ev.color)
                val textW = (right - left - 2 * pad).toInt()
                val boxH = y1 - y0 - 2 * pad
                if (textW > 4 && boxH > 4) {
                    // annyi sor, amennyi elfér; az utolsó félig levágva is látszhat (mint a BC-ben)
                    val maxLines = maxOf(1, Math.ceil((boxH / lineH).toDouble()).toInt())
                    val layout = StaticLayout.Builder
                        .obtain(b.ev.title, 0, b.ev.title.length, tp, textW)
                        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                        .setIncludePad(false)
                        .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
                        .setMaxLines(maxLines)
                        .build()
                    cv.save()
                    cv.clipRect(left, y0, right, y1 - 1f * d)
                    cv.translate(left + pad, y0 + pad)
                    layout.draw(cv)
                    cv.restore()
                }
            }
            // jelzők a látható tartományon kívüli eseményekhez
            val tw = 6.5f * d
            val cx = x + colW / 2f
            aboveColor?.let {
                triP.color = it
                val p = Path()
                p.moveTo(cx - tw, top + 2f * d + tw * 0.8f)
                p.lineTo(cx + tw, top + 2f * d + tw * 0.8f)
                p.lineTo(cx, top + 2f * d)
                p.close()
                cv.drawPath(p, triP)
            }
            belowColor?.let {
                triP.color = it
                val p = Path()
                p.moveTo(cx - tw, bottom - 2f * d - tw * 0.8f)
                p.lineTo(cx + tw, bottom - 2f * d - tw * 0.8f)
                p.lineTo(cx, bottom - 2f * d)
                p.close()
                cv.drawPath(p, triP)
            }
        }

        // --- "most" vonal
        if (todayIdx >= 0) {
            val now = LocalDateTime.now()
            val m = now.hour * 60 + now.minute
            if (m in rangeStart..rangeEnd) {
                val y = top + (m - rangeStart) / 60f * hourH
                val x = labelW + todayIdx * colW
                cv.drawRect(x, y - 1.5f * d, x + colW, y + 1.5f * d, Paint().apply { color = 0xFFFFFFFF.toInt() })
            }
        }
        return bmp
    }

    private fun withAlpha(c: Int, a: Int): Int = (c and 0x00FFFFFF) or (a.coerceIn(0, 255) shl 24)

    private fun minutesOf(t: LocalDateTime, dayStart: LocalDateTime): Int =
        ChronoUnit.MINUTES.between(dayStart, t).toInt()

    /** Egymást átfedő események egymás mellé rendezése. */
    private fun layoutColumns(blocks: MutableList<Block>) {
        blocks.sortWith(compareBy<Block>({ it.startMin }, { -it.endMin }))
        var cluster = mutableListOf<Block>()
        var colEnds = mutableListOf<Int>()
        var clusterEnd = -1
        fun flush() {
            for (b in cluster) b.cols = colEnds.size
            cluster = mutableListOf()
            colEnds = mutableListOf()
        }
        for (b in blocks) {
            if (cluster.isNotEmpty() && b.startMin >= clusterEnd) flush()
            var placed = false
            for (c in colEnds.indices) {
                if (colEnds[c] <= b.startMin) {
                    b.col = c; colEnds[c] = b.endMin; placed = true; break
                }
            }
            if (!placed) {
                b.col = colEnds.size; colEnds.add(b.endMin)
            }
            cluster.add(b)
            clusterEnd = if (cluster.size == 1) b.endMin else maxOf(clusterEnd, b.endMin)
        }
        if (cluster.isNotEmpty()) flush()
    }
}
