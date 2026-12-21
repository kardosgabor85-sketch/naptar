package hu.kardos.naptar

import android.annotation.SuppressLint
import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.util.Locale

/** Egy nap az ensemble-ből: tagok átlaga és szórása (10–90%). */
data class EnsDay(
    val date: LocalDate,
    val maxMean: Double, val maxLo: Double, val maxHi: Double,
    val minMean: Double, val minLo: Double, val minHi: Double,
    val precMean: Double, val precProb: Int, val cloud: Double
) {
    /** Egyszerű ikonkód (WMO-szerű) az ikonrajzolóhoz. */
    val code: Int
        get() = when {
            precProb >= 50 && maxMean < 1.5 -> 73
            precProb >= 50 -> if (precMean >= 5) 63 else 61
            precProb >= 30 -> 80
            cloud >= 75 -> 3
            cloud >= 40 -> 2
            cloud >= 15 -> 1
            else -> 0
        }
}

object Ensemble {
    private fun get(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 20_000
        conn.readTimeout = 60_000
        conn.setRequestProperty("User-Agent", "Naptar-Widget")
        if (conn.responseCode !in 200..299) {
            val e = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
            conn.disconnect()
            throw IllegalStateException("HTTP ${conn.responseCode} $e".take(200))
        }
        return conn.inputStream.bufferedReader().use { it.readText() }.also { conn.disconnect() }
    }

    private fun file(c: Context, lat: Double, lon: Double) =
        File(c.cacheDir, String.format(Locale.US, "ens_%.2f_%.2f.json", lat, lon))

    /** 35 napos GFS-ensemble (6 óránként legfeljebb egyszer tölti le). Háttérszálról. */
    fun load(c: Context, lat: Double, lon: Double, force: Boolean): List<EnsDay> {
        val f = file(c, lat, lon)
        val body = if (!force && f.exists() && System.currentTimeMillis() - f.lastModified() < 6 * 3600_000L) {
            f.readText()
        } else {
            var last: Exception? = null
            var got: String? = null
            for ((model, days) in listOf("gfs05" to 35, "gfs_seamless" to 35, "gfs_seamless" to 16)) {
                try {
                    got = get(
                        String.format(
                            Locale.US,
                            "https://ensemble-api.open-meteo.com/v1/ensemble?latitude=%.4f&longitude=%.4f" +
                                "&models=%s&hourly=temperature_2m,precipitation,cloud_cover&forecast_days=%d&timezone=auto",
                            lat, lon, model, days
                        )
                    )
                    break
                } catch (e: Exception) {
                    last = e
                }
            }
            val b = got ?: throw (last ?: IllegalStateException("nincs adat"))
            f.writeText(b)
            b
        }
        return parse(body)
    }

    private fun pct(v: List<Double>, p: Double): Double {
        if (v.isEmpty()) return Double.NaN
        val s = v.sorted()
        val i = (p * (s.size - 1)).coerceIn(0.0, (s.size - 1).toDouble())
        val lo = s[i.toInt()]
        val hi = s[minOf(i.toInt() + 1, s.size - 1)]
        return lo + (hi - lo) * (i - i.toInt())
    }

    fun parse(body: String): List<EnsDay> {
        val h = JSONObject(body).getJSONObject("hourly")
        val times = h.getJSONArray("time")
        val dates = Array(times.length()) { LocalDate.parse(times.getString(it).substring(0, 10)) }
        fun series(prefix: String): List<DoubleArray> {
            val out = mutableListOf<DoubleArray>()
            val it = h.keys()
            while (it.hasNext()) {
                val k = it.next()
                if (k == prefix || k.startsWith(prefix + "_member")) {
                    val a = h.getJSONArray(k)
                    out += DoubleArray(a.length()) { i -> if (a.isNull(i)) Double.NaN else a.getDouble(i) }
                }
            }
            return out
        }
        val temps = series("temperature_2m")
        val precs = series("precipitation")
        val clouds = series("cloud_cover")
        val days = dates.distinct()
        val res = mutableListOf<EnsDay>()
        for (d in days) {
            val idx = dates.indices.filter { dates[it] == d }
            val mx = mutableListOf<Double>()
            val mn = mutableListOf<Double>()
            for (t in temps) {
                val v = idx.map { t[it] }.filter { !it.isNaN() }
                if (v.size >= 2) { mx += v.max(); mn += v.min() }
            }
            if (mx.isEmpty()) continue
            val ps = precs.map { p -> idx.map { p[it] }.filter { !it.isNaN() }.sum() }
            val cl = clouds.flatMap { cc -> idx.map { cc[it] }.filter { !it.isNaN() } }
            res += EnsDay(
                d,
                mx.average(), pct(mx, 0.1), pct(mx, 0.9),
                mn.average(), pct(mn, 0.1), pct(mn, 0.9),
                if (ps.isEmpty()) 0.0 else ps.average(),
                if (ps.isEmpty()) 0 else (ps.count { it >= 1.0 } * 100 / ps.size),
                if (cl.isEmpty()) 50.0 else cl.average()
            )
        }
        // az első nap gyakran csonka (a lekérés órájától indul)
        return res.filter { !it.date.isBefore(LocalDate.now()) }.take(30)
    }
}

/** A 30 napos grafikon és napi lista. */
class EnsView(ctx: Context) : View(ctx) {
    var days: List<EnsDay> = emptyList()
        set(v) { field = v; requestLayout(); invalidate() }
    private val d = resources.displayMetrics.density
    private val chartH get() = 250f * d
    private val rowH get() = 40f * d
    private val cond = Typeface.create("sans-serif-condensed", Typeface.NORMAL)
    private val bold = Typeface.create("sans-serif-condensed", Typeface.BOLD)

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = MeasureSpec.getSize(wSpec)
        setMeasuredDimension(w, (chartH + 30f * d + days.size * rowH + 20f * d).toInt())
    }

    private fun deg(v: Double) = Math.round(v).toInt().toString() + "°"

    override fun onDraw(cv: Canvas) {
        cv.drawColor(0xFF101826.toInt())
        if (days.isEmpty()) return
        val w = width.toFloat()
        val padL = 34f * d
        val padR = 12f * d
        val top = 18f * d
        val tempBot = chartH - 70f * d
        val precTop = chartH - 58f * d
        val precBot = chartH - 18f * d
        val n = days.size
        val step = (w - padL - padR) / n
        var lo = days.minOf { it.minLo }
        var hi = days.maxOf { it.maxHi }
        lo = Math.floor(lo / 5) * 5; hi = Math.ceil(hi / 5) * 5
        if (hi - lo < 10) hi = lo + 10
        fun ty(t: Double) = (tempBot - (t - lo) / (hi - lo) * (tempBot - top)).toFloat()
        fun x(i: Int) = padL + step * i + step / 2f

        val grid = Paint().apply { color = 0x22FFFFFF; strokeWidth = 1f * d }
        val lab = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF9AA4B2.toInt(); textSize = 11f * d; typeface = cond }
        var t = lo
        while (t <= hi) {
            val y = ty(t)
            cv.drawLine(padL, y, w - padR, y, grid)
            lab.textAlign = Paint.Align.RIGHT
            cv.drawText(deg(t), padL - 4f * d, y + 4f * d, lab)
            t += 5
        }
        // 0 fok kiemelve
        if (lo < 0 && hi > 0) cv.drawLine(padL, ty(0.0), w - padR, ty(0.0), Paint().apply { color = 0x557FB8FF; strokeWidth = 1.5f * d })

        // hétvégék és hetek
        lab.textAlign = Paint.Align.CENTER
        for ((i, dd) in days.withIndex()) {
            if (dd.date.dayOfWeek.value >= 6) {
                cv.drawRect(padL + step * i, top, padL + step * (i + 1), precBot, Paint().apply { color = 0x12FFFFFF })
            }
            if (i % 5 == 0) cv.drawText("${dd.date.monthValue}.${dd.date.dayOfMonth}.", x(i), chartH - 4f * d, lab)
        }

        // szórás-sávok (10–90%)
        fun band(lo: (EnsDay) -> Double, hi: (EnsDay) -> Double, color: Int) {
            val p = Path()
            for (i in 0 until n) { if (i == 0) p.moveTo(x(i), ty(hi(days[i]))) else p.lineTo(x(i), ty(hi(days[i]))) }
            for (i in n - 1 downTo 0) p.lineTo(x(i), ty(lo(days[i])))
            p.close()
            cv.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
        }
        band({ it.maxLo }, { it.maxHi }, 0x44FF9F43)
        band({ it.minLo }, { it.minHi }, 0x447FB8FF)
        fun line(v: (EnsDay) -> Double, color: Int) {
            val p = Path()
            for (i in 0 until n) { if (i == 0) p.moveTo(x(i), ty(v(days[i]))) else p.lineTo(x(i), ty(v(days[i]))) }
            cv.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = 2.5f * d; this.color = color; strokeJoin = Paint.Join.ROUND
            })
        }
        line({ it.maxMean }, 0xFFFFA94D.toInt())
        line({ it.minMean }, 0xFF6FB6FF.toInt())

        // csapadék: oszlop = várható mennyiség, átlátszóság = valószínűség
        val maxP = maxOf(5.0, days.maxOf { it.precMean })
        for ((i, dd) in days.withIndex()) {
            val bh = (dd.precMean / maxP * (precBot - precTop)).toFloat()
            val a = (60 + dd.precProb * 195 / 100).coerceIn(60, 255)
            cv.drawRoundRect(
                RectF(x(i) - step * 0.32f, precBot - bh, x(i) + step * 0.32f, precBot),
                2f * d, 2f * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(a, 70, 150, 255) }
            )
        }
        lab.textAlign = Paint.Align.LEFT
        cv.drawText("csapadék", padL + 2f * d, precTop + 10f * d, lab)

        // jelmagyarázat
        val leg = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f * d; typeface = cond }
        leg.color = 0xFFFFA94D.toInt(); cv.drawText("max", padL + 4f * d, top - 4f * d, leg)
        leg.color = 0xFF6FB6FF.toInt(); cv.drawText("min", padL + 34f * d, top - 4f * d, leg)
        leg.color = 0xFF9AA4B2.toInt()
        cv.drawText("sáv = bizonytalanság (31 modellfutás 10–90%)", padL + 64f * d, top - 4f * d, leg)

        // --- napi lista
        var y = chartH + 24f * d
        val tp = Paint(Paint.ANTI_ALIAS_FLAG)
        val today = LocalDate.now()
        for (dd in days) {
            val cy = y + rowH / 2f
            if (dd.date.dayOfWeek.value >= 6) cv.drawRect(0f, y, w, y + rowH, Paint().apply { color = 0x10FFFFFF })
            tp.typeface = bold; tp.textSize = 15f * d; tp.color = Color.WHITE; tp.textAlign = Paint.Align.LEFT
            val name = when (dd.date) {
                today -> "Ma"
                today.plusDays(1) -> "Holnap"
                else -> Hu.daysShort[dd.date.dayOfWeek.value - 1]
            }
            cv.drawText(name, 14f * d, cy + 5f * d, tp)
            tp.typeface = cond; tp.textSize = 13f * d; tp.color = 0xFF9AA4B2.toInt()
            cv.drawText("${dd.date.monthValue}.${dd.date.dayOfMonth}.", 70f * d, cy + 5f * d, tp)
            Icon3D.draw(cv, dd.code, true, 128f * d, cy, 30f * d)
            if (dd.precProb >= 20) {
                tp.color = 0xFF7FB8FF.toInt()
                cv.drawText("${dd.precProb}%" + (if (dd.precMean >= 0.5) String.format(" %.0f mm", dd.precMean) else ""), 152f * d, cy + 5f * d, tp)
            }
            tp.textAlign = Paint.Align.RIGHT
            tp.textSize = 15f * d
            tp.color = 0xFF6FB6FF.toInt()
            cv.drawText(deg(dd.minMean), w - 70f * d, cy + 5f * d, tp)
            tp.color = 0xFFFFA94D.toInt()
            tp.typeface = bold
            cv.drawText(deg(dd.maxMean), w - 16f * d, cy + 5f * d, tp)
            // bizonytalanság jelzése
            val spread = dd.maxHi - dd.maxLo
            tp.typeface = cond; tp.textSize = 11f * d; tp.color = 0xFF778293.toInt()
            if (spread >= 6) cv.drawText("±${Math.round(spread / 2)}°", w - 104f * d, cy + 5f * d, tp)
            cv.drawLine(14f * d, y + rowH, w - 14f * d, y + rowH, Paint().apply { color = 0x18FFFFFF })
            y += rowH
        }
    }
}

/** Egy óra a részletes előrejelzésből. */
data class HourWx(
    val time: java.time.LocalDateTime, val temp: Double, val feel: Double, val prec: Double, val prob: Int,
    val code: Int, val wind: Double, val gust: Double, val dir: Int, val day: Boolean
)

object Hourly36 {
    private fun get(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("User-Agent", "Naptar-Widget")
        return conn.inputStream.bufferedReader().use { it.readText() }.also { conn.disconnect() }
    }

    /** 36 órás óránkénti előrejelzés (20 percig gyorstárazva). Háttérszálról. */
    fun load(c: Context, lat: Double, lon: Double): List<HourWx> {
        val f = File(c.cacheDir, String.format(Locale.US, "h36_%.2f_%.2f.json", lat, lon))
        val body = if (f.exists() && System.currentTimeMillis() - f.lastModified() < 20 * 60_000L) f.readText() else {
            get(
                String.format(
                    Locale.US,
                    "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f" +
                        "&hourly=temperature_2m,apparent_temperature,precipitation,precipitation_probability,weather_code," +
                        "wind_speed_10m,wind_gusts_10m,wind_direction_10m,is_day&forecast_days=3&timezone=auto",
                    lat, lon
                )
            ).also { f.writeText(it) }
        }
        val h = JSONObject(body).getJSONObject("hourly")
        val t = h.getJSONArray("time")
        val now = java.time.LocalDateTime.now().withMinute(0).withSecond(0).withNano(0)
        val out = mutableListOf<HourWx>()
        for (i in 0 until t.length()) {
            val tm = java.time.LocalDateTime.parse(t.getString(i))
            if (tm.isBefore(now)) continue
            if (out.size >= 36) break
            fun d(k: String) = h.getJSONArray(k).optDouble(i, 0.0)
            out += HourWx(
                tm, d("temperature_2m"), d("apparent_temperature"), d("precipitation"),
                h.getJSONArray("precipitation_probability").optInt(i, 0), h.getJSONArray("weather_code").optInt(i, 0),
                d("wind_speed_10m"), d("wind_gusts_10m"), h.getJSONArray("wind_direction_10m").optInt(i, 0),
                h.getJSONArray("is_day").optInt(i, 1) == 1
            )
        }
        return out
    }
}

/** 36 órás grafikon (hőmérséklet, csapadék, ikonok) és óránkénti lista szélirány-nyíllal. */
class Hour36View(ctx: Context) : View(ctx) {
    var hours: List<HourWx> = emptyList()
        set(v) { field = v; requestLayout(); invalidate() }
    private val d = resources.displayMetrics.density
    private val chartH get() = 230f * d
    private val rowH get() = 42f * d
    private val cond = Typeface.create("sans-serif-condensed", Typeface.NORMAL)
    private val bold = Typeface.create("sans-serif-condensed", Typeface.BOLD)

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(wSpec), (chartH + 34f * d + hours.size * rowH + 16f * d).toInt())
    }

    private fun deg(v: Double) = Math.round(v).toInt().toString() + "°"

    private fun arrow(cv: Canvas, cx: Float, cy: Float, r: Float, dirFrom: Int, color: Int) {
        // a szél ahonnan fúj -> a nyíl amerre fúj
        cv.save()
        cv.rotate(dirFrom + 180f, cx, cy)
        val p = Path().apply {
            moveTo(cx, cy - r); lineTo(cx + r * 0.6f, cy + r * 0.7f); lineTo(cx, cy + r * 0.35f); lineTo(cx - r * 0.6f, cy + r * 0.7f); close()
        }
        cv.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
        cv.restore()
    }

    override fun onDraw(cv: Canvas) {
        cv.drawColor(0xFF101826.toInt())
        if (hours.isEmpty()) return
        val w = width.toFloat()
        val padL = 30f * d
        val padR = 12f * d
        val iconY = 22f * d
        val top = 48f * d
        val tempBot = chartH - 78f * d
        val precTop = chartH - 66f * d
        val precBot = chartH - 22f * d
        val n = hours.size
        val step = (w - padL - padR) / n
        fun x(i: Int) = padL + step * i + step / 2f
        var lo = Math.floor(hours.minOf { minOf(it.temp, it.feel) } - 1)
        var hi = Math.ceil(hours.maxOf { maxOf(it.temp, it.feel) } + 1)
        if (hi - lo < 6) hi = lo + 6
        fun ty(t: Double) = (tempBot - (t - lo) / (hi - lo) * (tempBot - top)).toFloat()

        val grid = Paint().apply { color = 0x1FFFFFFF; strokeWidth = 1f * d }
        val lab = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF9AA4B2.toInt(); textSize = 11f * d; typeface = cond }
        // éjszakák sötétítése, napváltás
        for ((i, h) in hours.withIndex()) {
            if (!h.day) cv.drawRect(padL + step * i, top - 30f * d, padL + step * (i + 1), precBot, Paint().apply { color = 0x22000000 })
            if (h.time.hour == 0) {
                cv.drawLine(padL + step * i, top - 30f * d, padL + step * i, precBot, Paint().apply { color = 0x55FFFFFF; strokeWidth = 1f * d })
                lab.textAlign = Paint.Align.LEFT
                cv.drawText(Hu.daysLong[h.time.dayOfWeek.value - 1], padL + step * i + 3f * d, precBot - 2f * d, lab)
            }
        }
        // hőfokrács
        val stepT = if (hi - lo > 16) 5 else if (hi - lo > 8) 2 else 1
        var tt = Math.ceil(lo / stepT) * stepT
        lab.textAlign = Paint.Align.RIGHT
        while (tt <= hi) {
            cv.drawLine(padL, ty(tt), w - padR, ty(tt), grid)
            cv.drawText(deg(tt), padL - 4f * d, ty(tt) + 4f * d, lab)
            tt += stepT
        }
        if (lo < 0 && hi > 0) cv.drawLine(padL, ty(0.0), w - padR, ty(0.0), Paint().apply { color = 0x667FB8FF; strokeWidth = 1.5f * d })

        // csapadék oszlopok
        val maxP = maxOf(2.0, hours.maxOf { it.prec })
        for ((i, h) in hours.withIndex()) {
            if (h.prec <= 0.0 && h.prob < 10) continue
            val bh = (h.prec / maxP * (precBot - precTop)).toFloat().coerceAtLeast(if (h.prob >= 30) 2f * d else 0f)
            val a = (70 + h.prob * 185 / 100).coerceIn(70, 255)
            cv.drawRoundRect(RectF(x(i) - step * 0.36f, precBot - bh, x(i) + step * 0.36f, precBot), 1.5f * d, 1.5f * d,
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(a, 70, 150, 255) })
        }
        lab.textAlign = Paint.Align.LEFT
        cv.drawText("csapadék (mm)", padL + 2f * d, precTop + 10f * d, lab)

        // hőérzet (szaggatott) és hőmérséklet görbe
        fun curve(v: (HourWx) -> Double, color: Int, dashed: Boolean, width: Float) {
            val p = Path()
            for (i in 0 until n) { if (i == 0) p.moveTo(x(i), ty(v(hours[i]))) else p.lineTo(x(i), ty(v(hours[i]))) }
            cv.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = width; this.color = color; strokeJoin = Paint.Join.ROUND
                if (dashed) pathEffect = android.graphics.DashPathEffect(floatArrayOf(5f * d, 4f * d), 0f)
            })
        }
        curve({ it.feel }, 0xAA8AB4F8.toInt(), true, 1.5f * d)
        curve({ it.temp }, 0xFFFFA94D.toInt(), false, 2.5f * d)
        // értékek és ikonok 3 óránként
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        for ((i, h) in hours.withIndex()) {
            if (i % 3 != 0) continue
            cv.drawCircle(x(i), ty(h.temp), 3f * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFA94D.toInt() })
            tp.typeface = bold; tp.textSize = 12f * d; tp.color = Color.WHITE
            cv.drawText(deg(h.temp), x(i), ty(h.temp) - 7f * d, tp)
            Icon3D.draw(cv, h.code, h.day, x(i), iconY, 24f * d)
            tp.typeface = cond; tp.textSize = 11f * d; tp.color = 0xFF9AA4B2.toInt()
            cv.drawText(String.format("%02d", h.time.hour), x(i), chartH - 6f * d, tp)
        }
        // jelmagyarázat
        val leg = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f * d; typeface = cond }
        leg.color = 0xFFFFA94D.toInt(); cv.drawText("hőmérséklet", w - padR - 110f * d, top - 8f * d, leg)
        leg.color = 0xFF8AB4F8.toInt(); cv.drawText("hőérzet", w - padR - 45f * d, top - 8f * d, leg)

        // --- óránkénti lista
        var y = chartH + 26f * d
        var lastDay = -1
        for (h in hours) {
            val cy = y + rowH / 2f
            if (h.time.dayOfYear != lastDay) {
                if (lastDay != -1) cv.drawLine(0f, y, w, y, Paint().apply { color = 0x55FFFFFF; strokeWidth = 1f * d })
                lastDay = h.time.dayOfYear
            }
            if (!h.day) cv.drawRect(0f, y, w, y + rowH, Paint().apply { color = 0x14000000 })
            tp.textAlign = Paint.Align.LEFT
            tp.typeface = bold; tp.textSize = 15f * d; tp.color = Color.WHITE
            cv.drawText(String.format("%02d:00", h.time.hour), 14f * d, cy + 5f * d, tp)
            if (h.time.hour == 0 || h == hours.first()) {
                tp.typeface = cond; tp.textSize = 10.5f * d; tp.color = 0xFF9AA4B2.toInt()
                val dn = if (h.time.toLocalDate() == LocalDate.now()) "ma" else if (h.time.toLocalDate() == LocalDate.now().plusDays(1)) "holnap" else Hu.daysShort[h.time.dayOfWeek.value - 1]
                cv.drawText(dn, 14f * d, cy + 17f * d, tp)
            }
            Icon3D.draw(cv, h.code, h.day, 84f * d, cy, 30f * d)
            tp.typeface = bold; tp.textSize = 17f * d; tp.color = Color.WHITE
            cv.drawText(deg(h.temp), 108f * d, cy + 6f * d, tp)
            tp.typeface = cond; tp.textSize = 12f * d; tp.color = 0xFF8AB4F8.toInt()
            cv.drawText("érzet ${deg(h.feel)}", 146f * d, cy + 5f * d, tp)
            if (h.prob >= 10 || h.prec > 0) {
                tp.color = 0xFF7FB8FF.toInt(); tp.textSize = 13f * d
                cv.drawText("${h.prob}%" + (if (h.prec >= 0.1) String.format(" %.1f mm", h.prec) else ""), w * 0.5f, cy + 5f * d, tp)
            }
            // szél
            val windCol = if (h.gust >= 60) 0xFFFF7A6B.toInt() else if (h.gust >= 40) 0xFFF2B35A.toInt() else 0xFFB8C0CC.toInt()
            arrow(cv, w - 98f * d, cy, 8f * d, h.dir, windCol)
            tp.textAlign = Paint.Align.RIGHT; tp.textSize = 13f * d; tp.color = windCol
            cv.drawText("${Math.round(h.wind)} / ${Math.round(h.gust)} km/h", w - 12f * d, cy + 5f * d, tp)
            cv.drawLine(14f * d, y + rowH, w - 14f * d, y + rowH, Paint().apply { color = 0x14FFFFFF })
            y += rowH
        }
    }
}

/** A widgetre koppintva: 30 napos előrejelzés + meteociel GFS 3D animáció. */
class WxDetailActivity : Activity() {

    private val d by lazy { resources.displayMetrics.density }
    private fun dp(v: Int) = (v * d).toInt()
    private lateinit var holder: FrameLayout
    private var web: WebView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = 0xFF101826.toInt()
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val cfg = Wx.cfg(this, id)
        val l = if (cfg.own) Track.lastKnown(this) else null
        val lat = l?.latitude ?: cfg.lat
        val lon = l?.longitude ?: cfg.lon
        val place = Wx.placeName(this, id).ifBlank { cfg.name.ifBlank { "Saját hely" } }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF101826.toInt())
        }
        root.addView(TextView(this).apply {
            text = "$place – előrejelzés"
            textSize = 20f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            setPadding(dp(16), dp(14), dp(16), dp(6))
        })
        val tabBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(tabBar, LinearLayout.LayoutParams(-1, dp(46)))
        holder = FrameLayout(this)
        root.addView(holder, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        // 36 órás fül
        val h36View = Hour36View(this)
        val h36Status = TextView(this).apply {
            text = "36 órás előrejelzés betöltése…"
            setTextColor(0xFFB8C0CC.toInt())
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(40), dp(16), dp(16))
        }
        val h36Box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        h36Box.addView(h36Status)
        h36Box.addView(h36View)
        h36Box.addView(TextView(this).apply {
            text = "Szél: átlag / széllökés km/h, a nyíl a szél irányát mutatja (amerre fúj). Forrás: Open-Meteo (a legjobb helyi modell)."
            textSize = 12f
            setTextColor(0xFF778293.toInt())
            setPadding(dp(14), dp(10), dp(14), dp(24))
        })
        val h36Scroll = ScrollView(this).apply { addView(h36Box) }
        Thread {
            val res = try { Hourly36.load(this, lat, lon) } catch (e: Exception) { e }
            runOnUiThread {
                @Suppress("UNCHECKED_CAST")
                if (res is List<*>) {
                    h36View.hours = res as List<HourWx>
                    h36Status.visibility = View.GONE
                } else {
                    h36Status.text = "Nem sikerült betölteni (van internet?)\n${(res as Exception).message ?: ""}"
                }
            }
        }.start()

        // 30 napos fül
        val ensView = EnsView(this)
        val status = TextView(this).apply {
            text = "30 napos előrejelzés betöltése…"
            setTextColor(0xFFB8C0CC.toInt())
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(40), dp(16), dp(16))
        }
        val ensBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ensBox.addView(status)
        ensBox.addView(ensView)
        ensBox.addView(TextView(this).apply {
            text = "Forrás: GFS Ensemble (NOAA) az Open-Meteón keresztül. 10 nap után már csak irányt mutat: " +
                "figyeld a sáv szélességét és a csapadék valószínűségét (az oszlop halványsága)."
            textSize = 12f
            setTextColor(0xFF778293.toInt())
            setPadding(dp(14), dp(10), dp(14), dp(24))
        })
        val ensScroll = ScrollView(this).apply { addView(ensBox) }

        Thread {
            val res = try { Ensemble.load(this, lat, lon, false) } catch (e: Exception) { e }
            runOnUiThread {
                @Suppress("UNCHECKED_CAST")
                if (res is List<*>) {
                    ensView.days = res as List<EnsDay>
                    status.visibility = View.GONE
                } else {
                    status.text = "Nem sikerült betölteni (van internet?)\n${(res as Exception).message ?: ""}"
                }
            }
        }.start()

        // 2. fül: meteociel GFS 3D animáció (a saját oldalukon, beépített böngészőben)
        val webBox = FrameLayout(this)

        val tabs = listOf("36 óra" to (h36Scroll as View), "30 nap" to (ensScroll as View), "GFS 3D" to (webBox as View))
        val views = mutableListOf<TextView>()
        fun select(i: Int) {
            holder.removeAllViews()
            if (i == 2 && web == null) web = makeWeb(webBox)
            holder.addView(tabs[i].second)
            for ((k, tv) in views.withIndex()) {
                tv.setTextColor(if (k == i) 0xFF8AB4F8.toInt() else 0xFFAAAAAA.toInt())
                tv.setBackgroundColor(if (k == i) 0xFF1A2536.toInt() else 0xFF101826.toInt())
            }
        }
        for ((i, t) in tabs.withIndex()) {
            val tv = TextView(this).apply {
                text = t.first
                textSize = 15f
                gravity = Gravity.CENTER
                setOnClickListener { select(i) }
            }
            views += tv
            tabBar.addView(tv, LinearLayout.LayoutParams(0, -1, 1f))
        }
        select(0)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun makeWeb(box: FrameLayout): WebView {
        val pb = ProgressBar(this)
        val w = WebView(this)
        w.settings.javaScriptEnabled = true
        w.settings.useWideViewPort = true
        w.settings.loadWithOverviewMode = true
        w.settings.builtInZoomControls = true
        w.settings.displayZoomControls = false
        w.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                pb.visibility = View.GONE
                // az oldal saját [Anim] gombjának megnyomása
                view.postDelayed({
                    view.evaluateJavascript(
                        "(function(){var a=[].slice.call(document.querySelectorAll('a')).filter(function(x){return x.textContent.trim().toLowerCase()==='anim'})[0];if(a){a.click();return 'ok'}return 'nincs'})()",
                        null
                    )
                }, 1500)
            }
        }
        box.addView(w, FrameLayout.LayoutParams(-1, -1))
        box.addView(pb, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER))
        w.loadUrl(METEOCIEL_URL)
        return w
    }

    override fun onDestroy() {
        web?.destroy()
        super.onDestroy()
    }

    companion object {
        const val METEOCIEL_URL = "https://www.meteociel.fr/modeles/gfse_3d.php?gfs=1&lat=46.93&lon=20.62&ech=6&zoom=4.6&mode=2"
    }
}
