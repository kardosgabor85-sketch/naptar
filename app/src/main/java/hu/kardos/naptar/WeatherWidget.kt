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

/** Térhatású időjárás-ikonok: színátmenet, csúcsfény, árnyék (szoftveres vásznon). */
object Icon3D {
    private fun circleUnion(vararg c: FloatArray): android.graphics.Path {
        var p = android.graphics.Path()
        for (k in c) {
            val q = android.graphics.Path().apply { addCircle(k[0], k[1], k[2], android.graphics.Path.Direction.CW) }
            p.op(q, android.graphics.Path.Op.UNION)
        }
        return p
    }

    private fun cloudPath(cx: Float, cy: Float, w: Float): android.graphics.Path {
        val p = circleUnion(
            floatArrayOf(cx - 0.25f * w, cy + 0.04f * w, 0.19f * w),
            floatArrayOf(cx - 0.02f * w, cy - 0.10f * w, 0.27f * w),
            floatArrayOf(cx + 0.25f * w, cy + 0.02f * w, 0.20f * w)
        )
        val base = android.graphics.Path().apply {
            addRoundRect(RectF(cx - 0.44f * w, cy - 0.02f * w, cx + 0.45f * w, cy + 0.23f * w), 0.12f * w, 0.12f * w, android.graphics.Path.Direction.CW)
        }
        p.op(base, android.graphics.Path.Op.UNION)
        return p
    }

    private fun cloud(cv: Canvas, cx: Float, cy: Float, w: Float, dark: Boolean) {
        val path = cloudPath(cx, cy, w)
        val top = cy - 0.37f * w
        val bot = cy + 0.23f * w
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = android.graphics.LinearGradient(
            0f, top, 0f, bot,
            if (dark) intArrayOf(0xFFB9C2CC.toInt(), 0xFF7C8794.toInt(), 0xFF56606B.toInt())
            else intArrayOf(0xFFFFFFFF.toInt(), 0xFFEFF3F7.toInt(), 0xFFB7C3CF.toInt()),
            floatArrayOf(0f, 0.55f, 1f), android.graphics.Shader.TileMode.CLAMP
        )
        p.setShadowLayer(0.07f * w, 0.02f * w, 0.05f * w, 0x66000000)
        cv.drawPath(path, p)
        // csúcsfény a bal felső részen
        cv.save()
        cv.clipPath(path)
        val hl = Paint(Paint.ANTI_ALIAS_FLAG)
        hl.shader = android.graphics.RadialGradient(
            cx - 0.12f * w, cy - 0.22f * w, 0.32f * w,
            intArrayOf(if (dark) 0x66FFFFFF else 0xCCFFFFFF.toInt(), 0x00FFFFFF), null, android.graphics.Shader.TileMode.CLAMP
        )
        cv.drawCircle(cx - 0.12f * w, cy - 0.22f * w, 0.32f * w, hl)
        // alsó árnyékolás
        val sh = Paint(Paint.ANTI_ALIAS_FLAG)
        sh.shader = android.graphics.LinearGradient(0f, cy + 0.05f * w, 0f, bot, 0x00000000, 0x33000000, android.graphics.Shader.TileMode.CLAMP)
        cv.drawRect(cx - 0.5f * w, cy + 0.05f * w, cx + 0.5f * w, bot, sh)
        cv.restore()
    }

    private fun sun(cv: Canvas, cx: Float, cy: Float, r: Float) {
        val glow = Paint(Paint.ANTI_ALIAS_FLAG)
        glow.shader = android.graphics.RadialGradient(cx, cy, r * 1.75f, intArrayOf(0x88FFC83D.toInt(), 0x00FFC83D), null, android.graphics.Shader.TileMode.CLAMP)
        cv.drawCircle(cx, cy, r * 1.75f, glow)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = android.graphics.RadialGradient(
            cx - 0.35f * r, cy - 0.4f * r, r * 1.45f,
            intArrayOf(0xFFFFF7C2.toInt(), 0xFFFFD43B.toInt(), 0xFFFFA000.toInt(), 0xFFE07800.toInt()),
            floatArrayOf(0f, 0.35f, 0.8f, 1f), android.graphics.Shader.TileMode.CLAMP
        )
        p.setShadowLayer(0.18f * r, 0.05f * r, 0.12f * r, 0x55A05000)
        cv.drawCircle(cx, cy, r, p)
        val hl = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99FFFFFF.toInt() }
        cv.drawOval(RectF(cx - 0.6f * r, cy - 0.72f * r, cx - 0.05f * r, cy - 0.32f * r), hl)
    }

    private fun moon(cv: Canvas, cx: Float, cy: Float, r: Float) {
        val glow = Paint(Paint.ANTI_ALIAS_FLAG)
        glow.shader = android.graphics.RadialGradient(cx, cy, r * 1.6f, intArrayOf(0x55FFF3B0, 0x00FFF3B0), null, android.graphics.Shader.TileMode.CLAMP)
        cv.drawCircle(cx, cy, r * 1.6f, glow)
        val disk = android.graphics.Path().apply { addCircle(cx, cy, r, android.graphics.Path.Direction.CW) }
        val cut = android.graphics.Path().apply { addCircle(cx + 0.55f * r, cy - 0.35f * r, 0.85f * r, android.graphics.Path.Direction.CW) }
        disk.op(cut, android.graphics.Path.Op.DIFFERENCE)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = android.graphics.RadialGradient(
            cx - 0.5f * r, cy - 0.2f * r, r * 1.5f,
            intArrayOf(0xFFFFFBE6.toInt(), 0xFFFFE38A.toInt(), 0xFFD9A93A.toInt()),
            floatArrayOf(0f, 0.5f, 1f), android.graphics.Shader.TileMode.CLAMP
        )
        p.setShadowLayer(0.15f * r, 0.05f * r, 0.1f * r, 0x66000000)
        cv.drawPath(disk, p)
    }

    private fun drops(cv: Canvas, cx: Float, top: Float, w: Float, n: Int, small: Boolean) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val s = if (small) 0.055f * w else 0.075f * w
        for (i in 0 until n) {
            val x = cx + (i - (n - 1) / 2f) * 0.22f * w - 0.03f * w * i
            val y = top + (if (i % 2 == 0) 0f else 0.08f * w)
            val path = android.graphics.Path().apply {
                moveTo(x, y)
                quadTo(x + s * 1.1f, y + s * 1.6f, x, y + s * 2.2f)
                quadTo(x - s * 1.1f, y + s * 1.6f, x, y)
                close()
            }
            p.shader = android.graphics.LinearGradient(x - s, y, x + s, y + 2.2f * s, 0xFF9FDBFF.toInt(), 0xFF1E88E5.toInt(), android.graphics.Shader.TileMode.CLAMP)
            p.setShadowLayer(0.25f * s, 0.1f * s, 0.25f * s, 0x55000000)
            cv.drawPath(path, p)
        }
    }

    private fun snow(cv: Canvas, cx: Float, top: Float, w: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        for (i in 0 until 3) {
            val x = cx + (i - 1) * 0.22f * w
            val y = top + 0.06f * w + (if (i % 2 == 0) 0f else 0.08f * w)
            val r = 0.055f * w
            p.shader = android.graphics.RadialGradient(x - 0.3f * r, y - 0.3f * r, r * 1.3f, 0xFFFFFFFF.toInt(), 0xFFB3D4F0.toInt(), android.graphics.Shader.TileMode.CLAMP)
            p.setShadowLayer(0.4f * r, 0.1f * r, 0.3f * r, 0x55000000)
            cv.drawCircle(x, y, r, p)
        }
    }

    private fun bolt(cv: Canvas, cx: Float, top: Float, w: Float) {
        val s = 0.42f * w
        val path = android.graphics.Path().apply {
            moveTo(cx + 0.05f * s, top)
            lineTo(cx - 0.22f * s, top + 0.5f * s)
            lineTo(cx - 0.02f * s, top + 0.5f * s)
            lineTo(cx - 0.14f * s, top + s)
            lineTo(cx + 0.26f * s, top + 0.38f * s)
            lineTo(cx + 0.05f * s, top + 0.38f * s)
            lineTo(cx + 0.18f * s, top)
            close()
        }
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = android.graphics.LinearGradient(cx, top, cx, top + s, 0xFFFFF59D.toInt(), 0xFFFFA000.toInt(), android.graphics.Shader.TileMode.CLAMP)
        p.setShadowLayer(0.06f * s, 0.02f * s, 0.05f * s, 0x77000000)
        cv.drawPath(path, p)
    }

    private fun fog(cv: Canvas, cx: Float, top: Float, w: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        for (i in 0 until 3) {
            val y = top + i * 0.11f * w
            val x0 = cx - 0.42f * w + (i % 2) * 0.08f * w
            val r = RectF(x0, y, x0 + 0.76f * w, y + 0.06f * w)
            p.shader = android.graphics.LinearGradient(r.left, 0f, r.right, 0f, 0xFFE0E6EC.toInt(), 0xFF9AA6B2.toInt(), android.graphics.Shader.TileMode.CLAMP)
            p.setShadowLayer(0.02f * w, 0f, 0.015f * w, 0x44000000)
            cv.drawRoundRect(r, 0.03f * w, 0.03f * w, p)
        }
    }

    /** Ikon a WMO kód szerint, (cx, cy) középpontú, s méretű négyzetbe. */
    fun draw(cv: Canvas, code: Int, day: Boolean, cx: Float, cy: Float, s: Float) {
        fun light(x: Float, y: Float, r: Float) = if (day) sun(cv, x, y, r) else moon(cv, x, y, r)
        val rainy = code in 51..67 || code in 80..82
        val snowy = code in 71..77 || code == 85 || code == 86
        val storm = code >= 95
        when {
            code == 0 -> light(cx, cy, 0.34f * s)
            code == 1 -> {
                light(cx - 0.08f * s, cy - 0.08f * s, 0.3f * s)
                cloud(cv, cx + 0.16f * s, cy + 0.2f * s, 0.55f * s, false)
            }
            code == 2 -> {
                light(cx - 0.18f * s, cy - 0.16f * s, 0.26f * s)
                cloud(cv, cx + 0.06f * s, cy + 0.12f * s, 0.8f * s, false)
            }
            code == 3 -> {
                cloud(cv, cx + 0.16f * s, cy - 0.08f * s, 0.6f * s, true)
                cloud(cv, cx - 0.05f * s, cy + 0.12f * s, 0.82f * s, false)
            }
            code == 45 || code == 48 -> {
                cloud(cv, cx, cy - 0.12f * s, 0.78f * s, false)
                fog(cv, cx, cy + 0.12f * s, s)
            }
            storm -> {
                cloud(cv, cx, cy - 0.1f * s, 0.9f * s, true)
                bolt(cv, cx, cy + 0.06f * s, s)
                drops(cv, cx - 0.12f * s, cy + 0.12f * s, s, 1, true)
            }
            rainy || snowy -> {
                if (code in 80..86) light(cx - 0.2f * s, cy - 0.25f * s, 0.22f * s)
                cloud(cv, cx, cy - 0.1f * s, 0.9f * s, code >= 63 && code != 80 && !snowy)
                if (snowy) snow(cv, cx, cy + 0.12f * s, s)
                else drops(cv, cx, cy + 0.14f * s, s, if (code in 51..57) 2 else 3, code in 51..57)
            }
            else -> cloud(cv, cx, cy, 0.9f * s, false)
        }
    }
}

/** A widget kirajzolása bitképre. Alul: hely, idő (+ a gombok); a tartalom kitölti a helyet. */
object WxRenderer {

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

        // --- alsó sor: hely + frissítés ideje (jobbra a frissítés/beállítás gomb a widget saját nézetében)
        val footH = 34f * d
        val j = Wx.cached(c, id)
        val place = Wx.placeName(c, id).ifBlank { if (cfg.own) "Saját hely" else cfg.name.substringBefore(",") }
        val fy = h - 12f * d
        tp.typeface = bold
        tp.textSize = 14f * d
        tp.color = 0xFFE6EAF0.toInt()
        cv.drawText(place, pad, fy, tp)
        val placeW = tp.measureText(place)
        if (j != null) {
            val upd = java.time.Instant.ofEpochMilli(Wx.cachedAt(c, id)).atZone(java.time.ZoneId.systemDefault()).toLocalTime()
            tp.typeface = cond
            tp.textSize = 12f * d
            tp.color = grey
            cv.drawText(String.format("%02d:%02d", upd.hour, upd.minute), pad + placeW + 8f * d, fy, tp)
        }
        if (j == null) {
            tp.typeface = cond
            tp.textSize = 14f * d
            tp.color = grey
            cv.drawText("Betöltés… (internet kell)", pad, pad + 20f * d, tp)
            return bmp
        }

        val cur = j.getJSONObject("current")
        val daily = j.getJSONObject("daily")
        val code = cur.getInt("weather_code")
        val isDay = cur.optInt("is_day", 1) == 1

        // --- mit mutassunk, és mekkora nagyítással töltsük ki a helyet
        val avail = h - pad - footH - 4f * d
        val curH = 66f
        val hourH = 74f
        val rowH = 25f
        var useHourly = avail >= (curH + hourH + 6f) * d
        var rows = 0
        if (useHourly) {
            rows = ((avail / d - curH - hourH - 12f) / rowH).toInt().coerceIn(0, 6)
            if (rows < 2) rows = 0
        }
        val need = curH + (if (useHourly) hourH + 6f else 0f) + (if (rows > 0) rows * rowH + 8f else 0f)
        val kH = avail / (need * d)
        val kW = (w - 2 * pad) / (300f * d)
        val k = minOf(kH, kW, 1.7f).coerceAtLeast(0.8f)
        val u = d * k
        // a megmaradt függőleges helyet a szakaszok közé osztjuk el
        val used = need * u
        val gaps = 1 + (if (useHourly) 1 else 0) + (if (rows > 0) 1 else 0)
        val gap = ((avail - used) / gaps).coerceIn(0f, 30f * d)
        var y = pad + gap * 0.5f

        // --- most
        val icS = 64f * u
        Icon3D.draw(cv, code, isDay, pad + icS / 2f, y + curH * u / 2f, icS)
        val tx = pad + icS + 10f * u
        tp.typeface = bold
        tp.textSize = 54f * u
        tp.color = Color.WHITE
        val tTxt = deg(cur.getDouble("temperature_2m"))
        cv.drawText(tTxt, tx, y + 52f * u, tp)
        val x2 = tx + tp.measureText(tTxt) + 14f * u
        tp.typeface = cond
        tp.textSize = 17f * u
        cv.drawText(Info.desc(code).replaceFirstChar { it.uppercase() }, x2, y + 19f * u, tp)
        tp.color = grey
        tp.textSize = 14f * u
        cv.drawText("Érzet ${deg(cur.getDouble("apparent_temperature"))} · szél ${Math.round(cur.getDouble("wind_speed_10m"))} km/h", x2, y + 38f * u, tp)
        val mn = daily.getJSONArray("temperature_2m_min").getDouble(0)
        val mx = daily.getJSONArray("temperature_2m_max").getDouble(0)
        val pp0 = daily.getJSONArray("precipitation_probability_max").optInt(0, -1)
        cv.drawText("Ma ${deg(mn)} … ${deg(mx)}" + (if (pp0 >= 0) " · 💧$pp0%" else ""), x2, y + 56f * u, tp)
        y += curH * u + gap

        val line = Paint().apply { color = 0x26FFFFFF; strokeWidth = 1f * d }

        // --- óránkénti sáv
        if (useHourly) {
            cv.drawLine(pad, y - gap / 2f, w - pad, y - gap / 2f, line)
            val hourly = j.getJSONObject("hourly")
            val times = hourly.getJSONArray("time")
            val now = LocalDateTime.now().withMinute(0).withSecond(0).withNano(0)
            var start = 0
            for (i in 0 until times.length()) {
                if (!LocalDateTime.parse(times.getString(i)).isBefore(now)) { start = i; break }
            }
            val n = ((w - 2 * pad) / (48f * u)).toInt().coerceIn(4, 12)
            val colW = (w - 2 * pad) / n
            tp.textAlign = Paint.Align.CENTER
            for (kk in 0 until n) {
                val i = start + kk
                if (i >= times.length()) break
                val cx = pad + colW * kk + colW / 2f
                val hh = LocalDateTime.parse(times.getString(i)).hour
                tp.typeface = cond
                tp.textSize = 13f * u
                tp.color = grey
                cv.drawText(if (kk == 0) "most" else String.format("%02d", hh), cx, y + 13f * u, tp)
                Icon3D.draw(
                    cv, hourly.getJSONArray("weather_code").getInt(i),
                    hourly.getJSONArray("is_day").optInt(i, 1) == 1, cx, y + 31f * u, 28f * u
                )
                tp.textSize = 16f * u
                tp.typeface = bold
                tp.color = Color.WHITE
                cv.drawText(deg(hourly.getJSONArray("temperature_2m").getDouble(i)), cx, y + 60f * u, tp)
                val pp = hourly.getJSONArray("precipitation_probability").optInt(i, 0)
                if (pp >= 20) {
                    tp.typeface = cond
                    tp.textSize = 12f * u
                    tp.color = 0xFF7FB8FF.toInt()
                    cv.drawText("$pp%", cx, y + 73f * u, tp)
                }
            }
            tp.textAlign = Paint.Align.LEFT
            y += hourH * u + gap
        }

        // --- napi sorok
        if (rows > 0) {
            cv.drawLine(pad, y - gap / 2f, w - pad, y - gap / 2f, line)
            val dates = daily.getJSONArray("time")
            val mins = daily.getJSONArray("temperature_2m_min")
            val maxs = daily.getJSONArray("temperature_2m_max")
            val nr = minOf(rows, dates.length())
            var lo = Double.MAX_VALUE
            var hi = -Double.MAX_VALUE
            for (i in 0 until nr) { lo = minOf(lo, mins.getDouble(i)); hi = maxOf(hi, maxs.getDouble(i)) }
            val barL = w * 0.52f
            val barR = w - pad - 34f * u
            val barP = Paint(Paint.ANTI_ALIAS_FLAG)
            for (i in 0 until nr) {
                val day = LocalDate.parse(dates.getString(i))
                val name = when (i) {
                    0 -> "Ma"
                    1 -> "Holnap"
                    else -> Hu.daysLong[day.dayOfWeek.value - 1].replaceFirstChar { it.uppercase() }
                }
                val by = y + rowH * u * i + 17f * u
                tp.typeface = cond
                tp.textSize = 15f * u
                tp.color = Color.WHITE
                cv.drawText(name, pad, by, tp)
                Icon3D.draw(cv, daily.getJSONArray("weather_code").getInt(i), true, w * 0.32f, by - 5f * u, 22f * u)
                val pp = daily.getJSONArray("precipitation_probability_max").optInt(i, 0)
                if (pp >= 20) {
                    tp.textSize = 12f * u
                    tp.color = 0xFF7FB8FF.toInt()
                    cv.drawText("$pp%", w * 0.32f + 15f * u, by, tp)
                }
                val mnv = mins.getDouble(i)
                val mxv = maxs.getDouble(i)
                tp.textSize = 14f * u
                tp.color = grey
                tp.textAlign = Paint.Align.RIGHT
                cv.drawText(deg(mnv), barL - 6f * u, by, tp)
                tp.textAlign = Paint.Align.LEFT
                tp.color = Color.WHITE
                cv.drawText(deg(mxv), barR + 6f * u, by, tp)
                val span = (hi - lo).coerceAtLeast(1.0)
                val x0 = barL + ((mnv - lo) / span * (barR - barL)).toFloat()
                val x1 = barL + ((mxv - lo) / span * (barR - barL)).toFloat()
                barP.shader = null
                barP.color = 0x33FFFFFF
                cv.drawRoundRect(RectF(barL, by - 8f * u, barR, by - 3f * u), 3f * u, 3f * u, barP)
                barP.shader = android.graphics.LinearGradient(
                    x0, 0f, maxOf(x1, x0 + 4f * u), 0f,
                    if (mnv <= 0) 0xFF7FB8FF.toInt() else 0xFF9AD0A0.toInt(),
                    if (mxv <= 0) 0xFF9FD3FF.toInt() else if (mxv < 12) 0xFFC8E08A.toInt() else 0xFFF2B35A.toInt(),
                    android.graphics.Shader.TileMode.CLAMP
                )
                cv.drawRoundRect(RectF(x0, by - 8f * u, maxOf(x1, x0 + 4f * u), by - 3f * u), 3f * u, 3f * u, barP)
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
                R.id.wx_img,
                PendingIntent.getActivity(
                    ctx, 8200 + id,
                    Intent(ctx, WxDetailActivity::class.java)
                        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                        .setData(Uri.parse("naptar://wxd/$id")),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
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
