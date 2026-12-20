package hu.kardos.naptar

import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.location.Geocoder
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.widget.RemoteViews
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale

/** Egy időjárás-widget beállításai és gyorstára (widgetenként külön). */
object Wx {
    private fun sp(c: Context) = c.getSharedPreferences("weather_widget", Context.MODE_PRIVATE)

    data class Cfg(val own: Boolean, val lat: Double, val lon: Double, val name: String, val alpha: Int)

    fun cfg(c: Context, id: Int): Cfg {
        val p = sp(c)
        return Cfg(
            p.getBoolean("own_$id", true),
            p.getFloat("lat_$id", 47.4979f).toDouble(),
            p.getFloat("lon_$id", 19.0402f).toDouble(),
            p.getString("name_$id", "") ?: "",
            p.getInt("alpha_$id", 55)
        )
    }

    fun save(c: Context, id: Int, cfg: Cfg) {
        sp(c).edit()
            .putBoolean("own_$id", cfg.own)
            .putFloat("lat_$id", cfg.lat.toFloat()).putFloat("lon_$id", cfg.lon.toFloat())
            .putString("name_$id", cfg.name).putInt("alpha_$id", cfg.alpha)
            .remove("at_$id")   // új hely: azonnal frissüljön
            .apply()
    }

    fun forget(c: Context, id: Int) {
        val e = sp(c).edit()
        for (k in listOf("own", "lat", "lon", "name", "alpha", "json", "at", "place")) e.remove("${k}_$id")
        e.apply()
    }

    fun cached(c: Context, id: Int): JSONObject? = try {
        sp(c).getString("json_$id", null)?.let { JSONObject(it) }
    } catch (e: Exception) {
        null
    }

    fun cachedAt(c: Context, id: Int) = sp(c).getLong("at_$id", 0L)
    fun placeName(c: Context, id: Int) = sp(c).getString("place_$id", "") ?: ""

    private fun get(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 15_000
        conn.setRequestProperty("User-Agent", "Naptar-Widget")
        return conn.inputStream.bufferedReader().use { it.readText() }.also { conn.disconnect() }
    }

    /** Városkeresés (Open-Meteo geokódolás). Háttérszálról. */
    fun search(q: String): List<Triple<String, Double, Double>> {
        val body = get(
            "https://geocoding-api.open-meteo.com/v1/search?count=10&language=hu&format=json&name=" +
                URLEncoder.encode(q.trim(), "UTF-8")
        )
        val arr = JSONObject(body).optJSONArray("results") ?: return emptyList()
        val out = mutableListOf<Triple<String, Double, Double>>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val label = listOf(o.optString("name"), o.optString("admin1"), o.optString("country"))
                .filter { it.isNotBlank() }.distinct().joinToString(", ")
            out += Triple(label, o.getDouble("latitude"), o.getDouble("longitude"))
        }
        return out
    }

    /** Adatfrissítés, ha a gyorstár régebbi 25 percnél (vagy force). Háttérszálról. */
    fun refresh(c: Context, id: Int, force: Boolean) {
        if (!force && System.currentTimeMillis() - cachedAt(c, id) < 25 * 60_000L) return
        val cfg = cfg(c, id)
        var lat = cfg.lat
        var lon = cfg.lon
        var place = cfg.name
        if (cfg.own) {
            val l = Track.lastKnown(c)
            if (l != null) {
                lat = l.latitude; lon = l.longitude
                place = try {
                    @Suppress("DEPRECATION")
                    Geocoder(c, Locale("hu")).getFromLocation(lat, lon, 1)?.firstOrNull()?.let { it.locality ?: it.subAdminArea }
                } catch (e: Exception) {
                    null
                } ?: "Saját hely"
            } else if (place.isBlank()) place = "Saját hely"
        }
        try {
            val body = get(
                String.format(
                    Locale.US,
                    "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f" +
                        "&current=temperature_2m,apparent_temperature,weather_code,wind_speed_10m,is_day" +
                        "&hourly=temperature_2m,weather_code,precipitation_probability,is_day" +
                        "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
                        "&timezone=auto&forecast_days=7",
                    lat, lon
                )
            )
            JSONObject(body) // ellenőrzés
            sp(c).edit().putString("json_$id", body).putLong("at_$id", System.currentTimeMillis())
                .putString("place_$id", place).apply()
        } catch (e: Exception) {
        }
    }
}

/** A widget kirajzolása bitképre (méretfüggő: most → + óránkénti → + napi). */
object WxRenderer {

    private fun icon(code: Int, day: Boolean): String =
        if (!day && (code == 0 || code == 1)) "🌙" else if (!day && code == 2) "☁️" else Info.icon(code)

    private fun deg(v: Double) = Math.round(v).toInt().toString() + "°"

    fun render(c: Context, id: Int, w: Int, h: Int, d: Float): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        val cfg = Wx.cfg(c, id)
        val cond = Typeface.create("sans-serif-condensed", Typeface.NORMAL)
        val bold = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(cfg.alpha * 255 / 100, 12, 18, 30) }
        cv.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), 16f * d, 16f * d, bg)
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = cond; color = Color.WHITE }
        val grey = 0xFFB8C0CC.toInt()
        val pad = 12f * d

        val j = Wx.cached(c, id)
        val place = Wx.placeName(c, id).ifBlank { if (cfg.own) "Saját hely" else cfg.name.substringBefore(",") }
        // fejléc: hely + frissítés ideje (jobb felső sarokban a gombok vannak)
        tp.textSize = 14f * d
        tp.typeface = bold
        cv.drawText(place, pad, pad + 13f * d, tp)
        if (j == null) {
            tp.typeface = cond
            tp.textSize = 13f * d
            tp.color = grey
            cv.drawText("Betöltés… (internet kell)", pad, pad + 40f * d, tp)
            return bmp
        }
        val at = Wx.cachedAt(c, id)
        val upd = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).toLocalTime()
        tp.typeface = cond
        tp.textSize = 11f * d
        tp.color = grey
        cv.drawText(String.format("%02d:%02d", upd.hour, upd.minute), pad + tp.measureText("") +
            Paint(tp).apply { textSize = 14f * d; typeface = bold }.measureText(place) + 8f * d, pad + 13f * d, tp)

        val cur = j.getJSONObject("current")
        val daily = j.getJSONObject("daily")
        val code = cur.getInt("weather_code")
        val isDay = cur.optInt("is_day", 1) == 1

        // --- most
        var y = pad + 22f * d
        val big = 46f * d
        tp.color = Color.WHITE
        tp.textSize = big * 0.8f
        val ic = icon(code, isDay)
        cv.drawText(ic, pad, y + big * 0.82f, tp)
        val icW = tp.measureText(ic) + 8f * d
        tp.typeface = bold
        tp.textSize = big
        val tTxt = deg(cur.getDouble("temperature_2m"))
        cv.drawText(tTxt, pad + icW, y + big * 0.85f, tp)
        val tW = tp.measureText(tTxt) + 12f * d
        tp.typeface = cond
        tp.textSize = 14f * d
        val x2 = pad + icW + tW
        cv.drawText(Info.desc(code).replaceFirstChar { it.uppercase() }, x2, y + 17f * d, tp)
        tp.color = grey
        tp.textSize = 12.5f * d
        cv.drawText("Érzet ${deg(cur.getDouble("apparent_temperature"))} · szél ${Math.round(cur.getDouble("wind_speed_10m"))} km/h", x2, y + 33f * d, tp)
        val mn = daily.getJSONArray("temperature_2m_min").getDouble(0)
        val mx = daily.getJSONArray("temperature_2m_max").getDouble(0)
        val pp0 = daily.getJSONArray("precipitation_probability_max").optInt(0, -1)
        cv.drawText("Ma ${deg(mn)} … ${deg(mx)}" + (if (pp0 >= 0) " · 💧$pp0%" else ""), x2, y + 48f * d, tp)
        y += big + 14f * d

        // --- óránkénti sáv
        val hourH = 66f * d
        if (h - y >= hourH) {
            val hourly = j.getJSONObject("hourly")
            val times = hourly.getJSONArray("time")
            val now = LocalDateTime.now().withMinute(0).withSecond(0).withNano(0)
            var start = 0
            for (i in 0 until times.length()) {
                if (!LocalDateTime.parse(times.getString(i)).isBefore(now)) { start = i; break }
            }
            val n = ((w - 2 * pad) / (46f * d)).toInt().coerceIn(4, 12)
            val colW = (w - 2 * pad) / n
            val line = Paint().apply { color = 0x22FFFFFF; strokeWidth = 1f * d }
            cv.drawLine(pad, y, w - pad, y, line)
            for (k in 0 until n) {
                val i = start + k
                if (i >= times.length()) break
                val cx = pad + colW * k + colW / 2f
                val hh = LocalDateTime.parse(times.getString(i)).hour
                tp.textAlign = Paint.Align.CENTER
                tp.typeface = cond
                tp.textSize = 12f * d
                tp.color = grey
                cv.drawText(if (k == 0) "most" else String.format("%02d", hh), cx, y + 15f * d, tp)
                tp.textSize = 17f * d
                tp.color = Color.WHITE
                cv.drawText(icon(hourly.getJSONArray("weather_code").getInt(i), hourly.getJSONArray("is_day").optInt(i, 1) == 1), cx, y + 36f * d, tp)
                tp.textSize = 14f * d
                tp.typeface = bold
                cv.drawText(deg(hourly.getJSONArray("temperature_2m").getDouble(i)), cx, y + 53f * d, tp)
                val pp = hourly.getJSONArray("precipitation_probability").optInt(i, 0)
                if (pp >= 20) {
                    tp.typeface = cond
                    tp.textSize = 10.5f * d
                    tp.color = 0xFF7FB8FF.toInt()
                    cv.drawText("$pp%", cx, y + 64f * d, tp)
                }
            }
            tp.textAlign = Paint.Align.LEFT
            y += hourH + 4f * d
        }

        // --- napi sorok
        val rowH = 23f * d
        val rows = ((h - y - pad / 2) / rowH).toInt().coerceAtMost(6)
        if (rows >= 2) {
            val line = Paint().apply { color = 0x22FFFFFF; strokeWidth = 1f * d }
            cv.drawLine(pad, y, w - pad, y, line)
            y += 4f * d
            val dates = daily.getJSONArray("time")
            val mins = daily.getJSONArray("temperature_2m_min")
            val maxs = daily.getJSONArray("temperature_2m_max")
            var lo = Double.MAX_VALUE
            var hi = -Double.MAX_VALUE
            for (i in 0 until minOf(rows, dates.length())) {
                lo = minOf(lo, mins.getDouble(i)); hi = maxOf(hi, maxs.getDouble(i))
            }
            val barL = w * 0.52f
            val barR = w - pad - 34f * d
            val barP = Paint(Paint.ANTI_ALIAS_FLAG)
            for (i in 0 until minOf(rows, dates.length())) {
                val day = LocalDate.parse(dates.getString(i))
                val name = when (i) {
                    0 -> "Ma"
                    1 -> "Holnap"
                    else -> Hu.daysLong[day.dayOfWeek.value - 1].replaceFirstChar { it.uppercase() }
                }
                val by = y + rowH * i + 16f * d
                tp.typeface = cond
                tp.textSize = 13.5f * d
                tp.color = Color.WHITE
                cv.drawText(name, pad, by, tp)
                tp.textSize = 15f * d
                cv.drawText(Info.icon(daily.getJSONArray("weather_code").getInt(i)), w * 0.30f, by, tp)
                val pp = daily.getJSONArray("precipitation_probability_max").optInt(i, 0)
                if (pp >= 20) {
                    tp.textSize = 11f * d
                    tp.color = 0xFF7FB8FF.toInt()
                    cv.drawText("$pp%", w * 0.30f + 22f * d, by - 1f * d, tp)
                }
                // hőmérséklet-sáv
                val mnv = mins.getDouble(i)
                val mxv = maxs.getDouble(i)
                tp.textSize = 13f * d
                tp.color = grey
                tp.textAlign = Paint.Align.RIGHT
                cv.drawText(deg(mnv), barL - 5f * d, by, tp)
                tp.textAlign = Paint.Align.LEFT
                tp.color = Color.WHITE
                cv.drawText(deg(mxv), barR + 5f * d, by, tp)
                val span = (hi - lo).coerceAtLeast(1.0)
                val x0 = barL + ((mnv - lo) / span * (barR - barL)).toFloat()
                val x1 = barL + ((mxv - lo) / span * (barR - barL)).toFloat()
                barP.color = 0x33FFFFFF
                cv.drawRoundRect(RectF(barL, by - 7f * d, barR, by - 3f * d), 2f * d, 2f * d, barP)
                barP.color = if (mxv <= 0) 0xFF7FB8FF.toInt() else if (mxv < 12) 0xFF9AD0A0.toInt() else 0xFFF2B35A.toInt()
                cv.drawRoundRect(RectF(x0, by - 7f * d, maxOf(x1, x0 + 4f * d), by - 3f * d), 2f * d, 2f * d, barP)
            }
        }
        return bmp
    }
}

class WeatherWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        refreshAsync(ctx, ids, force = false)
    }

    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, newOptions: Bundle) {
        draw(ctx, mgr, id)
    }

    override fun onDeleted(ctx: Context, ids: IntArray) {
        for (id in ids) Wx.forget(ctx, id)
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        if (intent.action == ACTION_REFRESH) {
            val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            if (id != AppWidgetManager.INVALID_APPWIDGET_ID) refreshAsync(ctx, intArrayOf(id), force = true, pr = goAsync())
        }
    }

    companion object {
        const val ACTION_REFRESH = "hu.kardos.naptar.WX_REFRESH"

        fun refreshAsync(ctx: Context, ids: IntArray, force: Boolean, pr: PendingResult? = null) {
            val app = ctx.applicationContext
            val mgr = AppWidgetManager.getInstance(app)
            Thread {
                try {
                    for (id in ids) {
                        Wx.refresh(app, id, force)
                        draw(app, mgr, id)
                    }
                } catch (e: Exception) {
                } finally {
                    pr?.finish()
                }
            }.start()
        }

        fun updateAll(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            refreshAsync(ctx, mgr.getAppWidgetIds(ComponentName(ctx, WeatherWidgetProvider::class.java)), force = false)
        }

        fun draw(ctx: Context, mgr: AppWidgetManager, id: Int) {
            val rv = RemoteViews(ctx.packageName, R.layout.widget_weather)
            val opts = mgr.getAppWidgetOptions(id)
            var wDp = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
            var hDp = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
            if (wDp <= 0) wDp = 300
            if (hDp <= 0) hDp = 180
            var d = ctx.resources.displayMetrics.density
            if (wDp * d > 1200) d = 1200f / wDp
            try {
                rv.setImageViewBitmap(R.id.wx_img, WxRenderer.render(ctx, id, (wDp * d).toInt(), (hDp * d).toInt(), d))
            } catch (e: Throwable) {
            }
            rv.setOnClickPendingIntent(
                R.id.wx_refresh,
                PendingIntent.getBroadcast(
                    ctx, 8000 + id,
                    Intent(ctx, WeatherWidgetProvider::class.java).setAction(ACTION_REFRESH)
                        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            rv.setOnClickPendingIntent(
                R.id.wx_settings,
                PendingIntent.getActivity(
                    ctx, 8100 + id,
                    Intent(ctx, WeatherConfigActivity::class.java)
                        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                        .setData(Uri.parse("naptar://wx/$id")),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            try {
                mgr.updateAppWidget(id, rv)
            } catch (e: Exception) {
            }
        }
    }
}

/** Widget-beállítás: saját hely vagy keresett város, átlátszóság. Hozzáadáskor és a fogaskerékkel nyílik. */
class WeatherConfigActivity : Activity() {

    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private val d by lazy { resources.displayMetrics.density }
    private fun dp(v: Int) = (v * d).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        setResult(RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish(); return
        }
        title = "Időjárás widget"
        var cfg = Wx.cfg(this, widgetId)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(24))
        }
        val chosen = TextView(this).apply { textSize = 15f; setPadding(0, dp(6), 0, dp(6)) }
        fun showChosen() {
            chosen.text = if (cfg.own) "Kiválasztva: a telefon saját helye" else "Kiválasztva: ${cfg.name}"
        }

        val rg = RadioGroup(this)
        val rOwn = RadioButton(this).apply { text = "Saját helyem (a telefon helye, GPS nélkül)"; id = 901; textSize = 16f }
        val rCity = RadioButton(this).apply { text = "Megadott város / helyszín"; id = 902; textSize = 16f }
        rg.addView(rOwn); rg.addView(rCity)
        rg.check(if (cfg.own || cfg.name.isBlank()) 901 else 902)
        col.addView(rg)

        val search = EditText(this).apply {
            hint = "Város keresése, pl. Budaörs"
            textSize = 16f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
        }
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun doSearch() {
            val q = search.text.toString()
            if (q.isBlank()) return
            results.removeAllViews()
            results.addView(TextView(this).apply { text = "Keresés…" })
            Thread {
                val list = try { Wx.search(q) } catch (e: Exception) { null }
                runOnUiThread {
                    results.removeAllViews()
                    if (list == null) {
                        results.addView(TextView(this).apply { text = "Nem sikerült (van internet?)" })
                    } else if (list.isEmpty()) {
                        results.addView(TextView(this).apply { text = "Nincs találat" })
                    } else for ((label, la, lo) in list) {
                        results.addView(TextView(this).apply {
                            text = "📍 $label"
                            textSize = 16f
                            setPadding(0, dp(10), 0, dp(10))
                            setOnClickListener {
                                cfg = cfg.copy(own = false, lat = la, lon = lo, name = label)
                                rg.check(902)
                                showChosen()
                                results.removeAllViews()
                            }
                        })
                    }
                }
            }.start()
        }
        search.setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_SEARCH) { doSearch(); true } else false }
        val sRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        sRow.addView(search, LinearLayout.LayoutParams(0, -2, 1f))
        sRow.addView(Button(this).apply { text = "Keresés"; setOnClickListener { doSearch() } })
        col.addView(sRow)
        col.addView(results)
        rg.setOnCheckedChangeListener { _, which ->
            cfg = cfg.copy(own = which == 901)
            showChosen()
        }
        showChosen()
        col.addView(chosen)

        val aLbl = TextView(this).apply { textSize = 15f; setPadding(0, dp(18), 0, 0) }
        val seek = SeekBar(this).apply { max = 100; progress = cfg.alpha }
        fun aUpd() { aLbl.text = "Háttér sötétsége: ${seek.progress}%" }
        aUpd()
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) { cfg = cfg.copy(alpha = p); aUpd() }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        col.addView(aLbl)
        col.addView(seek)

        col.addView(TextView(this).apply {
            text = "\nA widget méretétől függ, mit mutat: kicsiben csak a mostani időt, nagyobban óránkénti " +
                "előrejelzést is, még nagyobban a következő napokat. Adatok: Open-Meteo, 30 percenként frissül."
            textSize = 13f
            setTextColor(0xFF999999.toInt())
        })

        col.addView(Button(this).apply {
            text = "Kész"
            setOnClickListener {
                if (!cfg.own && cfg.name.isBlank()) {
                    Toast.makeText(this@WeatherConfigActivity, "Keress rá egy városra, vagy válaszd a saját helyet.", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                if (cfg.own && !Track.hasLocation(this@WeatherConfigActivity)) {
                    requestPermissions(arrayOf(android.Manifest.permission.ACCESS_COARSE_LOCATION, android.Manifest.permission.ACCESS_FINE_LOCATION), 30)
                }
                Wx.save(this@WeatherConfigActivity, widgetId, cfg)
                WeatherWidgetProvider.refreshAsync(this@WeatherConfigActivity, intArrayOf(widgetId), force = true)
                setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
                finish()
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })

        setContentView(ScrollView(this).apply { addView(col) })
    }
}
