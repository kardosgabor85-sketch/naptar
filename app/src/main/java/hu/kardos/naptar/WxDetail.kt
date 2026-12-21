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

        // 1. fül: 30 nap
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

        val tabs = listOf("30 nap" to (ensScroll as View), "GFS 3D animáció" to (webBox as View))
        val views = mutableListOf<TextView>()
        fun select(i: Int) {
            holder.removeAllViews()
            if (i == 1 && web == null) web = makeWeb(webBox)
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
