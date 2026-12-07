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
        startHour: Int, endHour: Int
    ): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        val condensed = Typeface.create("sans-serif-condensed", Typeface.NORMAL)

        val labelW = w * LABEL_FRACTION
        val colW = (w - labelW) / 7f
        val headerH = 30f * d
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
        val letterP = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = condensed; textSize = 17f * d }
        val numP = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = condensed; textSize = 11f * d }
        for ((i, day) in days.withIndex()) {
            val x = labelW + i * colW
            val isToday = day == today
            val c = if (isToday) 0xFFFFFFFF.toInt() else 0xFFAAAAAA.toInt()
            letterP.color = c; numP.color = c
            letterP.isFakeBoldText = isToday
            val letter = Hu.daysShort[day.dayOfWeek.value - 1]
            val num = day.dayOfMonth.toString()
            val lw = letterP.measureText(letter)
            val nw = numP.measureText(num)
            val sx = x + (colW - lw - nw - 1f * d) / 2f
            cv.drawText(letter, sx, headerH - 8f * d, letterP)
            cv.drawText(num, sx + lw + 1f * d, headerH - 15f * d, numP)
        }

        // --- mai oszlop árnyékolása
        val todayIdx = days.indexOf(today)
        if (todayIdx >= 0) {
            val x = labelW + todayIdx * colW
            cv.drawRect(x, top, x + colW, bottom, Paint().apply { color = 0x70181818 })
        }

        // --- rács
        val lineP = Paint().apply { color = 0x26FFFFFF; strokeWidth = maxOf(1f, 0.8f * d) }
        for (k in 0..hours) {
            val y = top + k * hourH
            cv.drawLine(labelW, y, w.toFloat(), y, lineP)
        }
        for (i in 0..7) {
            val x = labelW + i * colW
            cv.drawLine(x, top, x, bottom, lineP)
        }

        // --- óra címkék
        val hourP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = condensed
            color = 0xFFBBBBBB.toInt()
            textSize = minOf(14f * d, hourH * 0.5f)
            textAlign = Paint.Align.CENTER
        }
        for (k in 0 until hours) {
            val y = top + k * hourH + hourP.textSize + 3f * d
            cv.drawText(String.format("%02d", startHour + k), labelW / 2f, y, hourP)
        }

        val boxP = Paint()
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = condensed }

        // --- egész napos sávok
        for ((i, list) in allDayByDay.withIndex()) {
            val x = labelW + i * colW
            for ((k, ev) in list.take(adRows).withIndex()) {
                val y0 = headerH + k * adRowH
                boxP.color = ev.color
                cv.drawRect(x + 1f * d, y0, x + colW - 1f * d, y0 + adRowH - 1f * d, boxP)
                tp.color = Colors.onColor(ev.color)
                tp.textSize = 12f * d
                cv.save()
                cv.clipRect(x + 1f * d, y0, x + colW - 1f * d, y0 + adRowH - 1f * d)
                cv.drawText(ev.title, x + 3f * d, y0 + adRowH - 5f * d, tp)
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
                when {
                    e <= rangeStart -> { if (aboveColor == null) aboveColor = ev.color }
                    s >= rangeEnd -> { if (belowColor == null) belowColor = ev.color }
                    else -> blocks += Block(ev, maxOf(s, rangeStart), minOf(e, rangeEnd))
                }
            }
            layoutColumns(blocks)
            for (b in blocks) {
                val minH = 14f * d
                val y0 = top + (b.startMin - rangeStart) / 60f * hourH
                var y1 = top + (b.endMin - rangeStart) / 60f * hourH
                if (y1 - y0 < minH) y1 = minOf(bottom, y0 + minH)
                val inner = colW - 2f * d
                val left = x + 1f * d + b.col * inner / b.cols
                val right = left + inner / b.cols - 1f * d
                boxP.color = b.ev.color
                cv.drawRect(left, y0 + 0.5f * d, right, y1 - 0.5f * d, boxP)

                tp.color = Colors.onColor(b.ev.color)
                tp.textSize = (if (b.cols > 2) 11f else 14f) * d
                val pad = 3f * d
                val textW = (right - left - 2 * pad).toInt()
                val boxH = y1 - y0 - 2 * pad
                if (textW > 4 && boxH > 4) {
                    val lineH = tp.fontSpacing
                    val maxLines = maxOf(1, (boxH / lineH).toInt())
                    val layout = StaticLayout.Builder
                        .obtain(b.ev.title, 0, b.ev.title.length, tp, textW)
                        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                        .setIncludePad(false)
                        .setMaxLines(maxLines)
                        .setEllipsize(TextUtils.TruncateAt.END)
                        .build()
                    cv.save()
                    cv.clipRect(left, y0, right, y1)
                    cv.translate(left + pad, y0 + pad)
                    layout.draw(cv)
                    cv.restore()
                }
            }
            // jelzők a látható tartományon kívüli eseményekhez
            val tw = 8f * d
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
