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

/** Térhatású, fényes időjárás-ikonok (sugaras nap, gomolyfelhő, cseppek, pelyhek, villám, holdfázis). */
object Icon3D {
    private val TM = android.graphics.Shader.TileMode.CLAMP
    private fun radial(x: Float, y: Float, r: Float, cols: IntArray, pos: FloatArray?) =
        android.graphics.RadialGradient(x, y, r, cols, pos, TM)
    private fun linear(x0: Float, y0: Float, x1: Float, y1: Float, cols: IntArray, pos: FloatArray?) =
        android.graphics.LinearGradient(x0, y0, x1, y1, cols, pos, TM)
    private fun paint() = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun circlePath(x: Float, y: Float, r: Float) =
        android.graphics.Path().apply { addCircle(x, y, r, android.graphics.Path.Direction.CW) }

    // ---------- nap ----------
    private fun sun(cv: Canvas, cx: Float, cy: Float, r: Float) {
        val glow = paint()
        glow.shader = radial(cx, cy, r * 1.9f, intArrayOf(0x99FFC83D.toInt(), 0x44FFB020, 0x00FFA000), floatArrayOf(0f, 0.5f, 1f))
        cv.drawCircle(cx, cy, r * 1.9f, glow)
        // finom sugárkoszorú
        val n = 64
        val rays = android.graphics.Path()
        for (i in 0 until n) {
            val a = 2.0 * Math.PI * i / n
            val len = r * (if (i % 2 == 0) 1.58f else 1.32f) * (if (i % 4 == 1) 0.92f else 1f)
            val w = Math.PI / n * 0.55
            rays.moveTo(cx + (Math.cos(a - w) * r * 0.9).toFloat(), cy + (Math.sin(a - w) * r * 0.9).toFloat())
            rays.lineTo(cx + (Math.cos(a) * len).toFloat(), cy + (Math.sin(a) * len).toFloat())
            rays.lineTo(cx + (Math.cos(a + w) * r * 0.9).toFloat(), cy + (Math.sin(a + w) * r * 0.9).toFloat())
            rays.close()
        }
        val rp = paint()
        rp.shader = radial(cx, cy, r * 1.6f, intArrayOf(0xEEFFE27A.toInt(), 0x88FFD050.toInt(), 0x00FFC040), floatArrayOf(0.55f, 0.8f, 1f))
        cv.drawPath(rays, rp)
        // fényes gömb
        val p = paint()
        p.shader = radial(
            cx - 0.3f * r, cy - 0.35f * r, r * 1.45f,
            intArrayOf(0xFFFFFBD6.toInt(), 0xFFFFE25C.toInt(), 0xFFFFAE1E.toInt(), 0xFFD86A06.toInt()),
            floatArrayOf(0f, 0.28f, 0.68f, 1f)
        )
        p.setShadowLayer(0.12f * r, 0.03f * r, 0.08f * r, 0x55A05000)
        cv.drawCircle(cx, cy, r, p)
        val hl = paint()
        hl.shader = linear(0f, cy - 0.8f * r, 0f, cy - 0.05f * r, intArrayOf(0xCCFFFFFF.toInt(), 0x00FFFFFF), null)
        cv.drawOval(RectF(cx - 0.62f * r, cy - 0.8f * r, cx + 0.62f * r, cy - 0.04f * r), hl)
    }

    // ---------- hold, a valós holdfázissal ----------
    private val craters = arrayOf(
        floatArrayOf(-0.38f, -0.28f, 0.2f), floatArrayOf(0.22f, -0.48f, 0.13f), floatArrayOf(0.32f, 0.12f, 0.22f),
        floatArrayOf(-0.18f, 0.38f, 0.16f), floatArrayOf(0.02f, -0.05f, 0.1f), floatArrayOf(-0.55f, 0.15f, 0.1f),
        floatArrayOf(0.58f, -0.12f, 0.09f), floatArrayOf(0.05f, 0.62f, 0.11f)
    )

    /** A hold kora a ciklusban 0..1 (0 = újhold, 0.5 = telihold). */
    fun moonPhase(ms: Long): Double {
        val jd = ms / 86_400_000.0 + 2440587.5
        val f = ((jd - 2451550.1) / 29.530588853) % 1.0
        return if (f < 0) f + 1 else f
    }

    private fun moonSurface(cv: Canvas, cx: Float, cy: Float, r: Float, lit: Boolean) {
        val p = paint()
        p.shader = if (lit) radial(
            cx - 0.35f * r, cy - 0.4f * r, r * 1.55f,
            intArrayOf(0xFFFBFAF4.toInt(), 0xFFD8D6CF.toInt(), 0xFF9C9A94.toInt(), 0xFF6E6D69.toInt()), floatArrayOf(0f, 0.45f, 0.85f, 1f)
        ) else radial(cx - 0.35f * r, cy - 0.4f * r, r * 1.55f, intArrayOf(0xFF545A63.toInt(), 0xFF1C2026.toInt()), null)
        cv.drawCircle(cx, cy, r, p)
        val c = paint()
        val rim = paint().apply { style = Paint.Style.STROKE; color = 0x59FFFFFF }
        for (k in craters) {
            val x = cx + k[0] * r
            val y = cy + k[1] * r
            val rr = k[2] * r
            c.shader = radial(x - 0.25f * rr, y - 0.25f * rr, rr * 1.2f,
                intArrayOf(if (lit) 0x40000000 else 0x30000000, 0x18000000, 0x00000000), floatArrayOf(0f, 0.8f, 1f))
            cv.drawCircle(x, y, rr, c)
            if (lit) {
                rim.strokeWidth = 0.12f * rr
                cv.drawArc(RectF(x - 0.92f * rr, y - 0.92f * rr, x + 0.92f * rr, y + 0.92f * rr), 18f, 135f, false, rim)
            }
        }
    }

    private fun moon(cv: Canvas, cx: Float, cy: Float, r: Float, phase: Double) {
        val glow = paint()
        glow.shader = radial(cx, cy, r * 1.7f, intArrayOf(0x44DDE6F5, 0x00DDE6F5), null)
        cv.drawCircle(cx, cy, r * 1.7f, glow)
        val shadow = paint().apply { color = 0xFF1C2026.toInt(); setShadowLayer(0.15f * r, 0.04f * r, 0.1f * r, 0x88000000.toInt()) }
        cv.drawCircle(cx, cy, r, shadow)
        moonSurface(cv, cx, cy, r, false)
        val illum = (1 - Math.cos(2 * Math.PI * phase)) / 2
        if (illum < 0.03) {
            cv.drawCircle(cx, cy, r * 0.98f, paint().apply { style = Paint.Style.STROKE; strokeWidth = 0.04f * r; color = 0x80D9E0F2.toInt() })
            return
        }
        val disk = circlePath(cx, cy, r)
        val lit: android.graphics.Path
        if (illum > 0.97) lit = disk else {
            val waxing = phase < 0.5          // északi féltekén növő holdnál a jobb oldala világos
            val half = android.graphics.Path().apply {
                if (waxing) addRect(cx, cy - r, cx + r, cy + r, android.graphics.Path.Direction.CW)
                else addRect(cx - r, cy - r, cx, cy + r, android.graphics.Path.Direction.CW)
            }
            half.op(disk, android.graphics.Path.Op.INTERSECT)
            val k = Math.abs(Math.cos(2 * Math.PI * phase)).toFloat() * r
            val e = android.graphics.Path().apply { addOval(RectF(cx - k, cy - r, cx + k, cy + r), android.graphics.Path.Direction.CW) }
            half.op(e, if (illum < 0.5) android.graphics.Path.Op.DIFFERENCE else android.graphics.Path.Op.UNION)
            lit = half
        }
        cv.save()
        cv.clipPath(lit)
        moonSurface(cv, cx, cy, r, true)
        cv.restore()
    }

    // ---------- felhő ----------
    private val puffs = arrayOf(
        floatArrayOf(0.13f, -0.12f, 0.25f), floatArrayOf(-0.13f, -0.04f, 0.2f), floatArrayOf(-0.31f, 0.08f, 0.15f),
        floatArrayOf(0.32f, 0.06f, 0.16f), floatArrayOf(0f, 0.08f, 0.19f), floatArrayOf(-0.16f, 0.11f, 0.14f), floatArrayOf(0.18f, 0.11f, 0.15f)
    )
    private val tones = arrayOf(
        intArrayOf(0xFFFFFFFF.toInt(), 0xFFF1F4F7.toInt(), 0xFFBCC6D1.toInt(), 0x30000000),
        intArrayOf(0xFFE9EDF1.toInt(), 0xFFC7CED6.toInt(), 0xFF8C97A3.toInt(), 0x38000000),
        intArrayOf(0xFFC9D0D8.toInt(), 0xFF8E99A6.toInt(), 0xFF505A67.toInt(), 0x55000000)
    )

    private fun cloudPath(cx: Float, cy: Float, w: Float): android.graphics.Path {
        val p = android.graphics.Path()
        for (k in puffs) p.op(circlePath(cx + k[0] * w, cy + k[1] * w, k[2] * w), android.graphics.Path.Op.UNION)
        val base = android.graphics.Path().apply {
            addRoundRect(RectF(cx - 0.44f * w, cy - 0.04f * w, cx + 0.46f * w, cy + 0.24f * w),
                floatArrayOf(0f, 0f, 0f, 0f, 0.1f * w, 0.1f * w, 0.1f * w, 0.1f * w), android.graphics.Path.Direction.CW)
        }
        p.op(base, android.graphics.Path.Op.UNION)
        return p
    }

    /** tone: 0 fehér, 1 szürke, 2 sötét viharfelhő */
    private fun cloud(cv: Canvas, cx: Float, cy: Float, w: Float, tone: Int) {
        val t = tones[tone]
        val path = cloudPath(cx, cy, w)
        val sp = paint().apply { color = t[2]; setShadowLayer(0.06f * w, 0.02f * w, 0.05f * w, 0x66000000) }
        cv.drawPath(path, sp)
        cv.save()
        cv.clipPath(path)
        val p = paint()
        p.shader = linear(0f, cy - 0.37f * w, 0f, cy + 0.24f * w, intArrayOf(t[0], t[1], t[2]), floatArrayOf(0f, 0.6f, 1f))
        cv.drawRect(cx - 0.5f * w, cy - 0.4f * w, cx + 0.5f * w, cy + 0.25f * w, p)
        // gomolyok egyenként: a szélük árnyékos, ettől lesz "pufók"
        for (k in puffs) {
            val x = cx + k[0] * w
            val y = cy + k[1] * w
            val r = k[2] * w
            p.shader = radial(x - 0.32f * r, y - 0.38f * r, r * 1.25f,
                intArrayOf(t[0], t[1], t[2], (t[2] and 0x00FFFFFF) or 0x88000000.toInt()), floatArrayOf(0f, 0.55f, 0.92f, 1f))
            cv.drawCircle(x, y, r, p)
        }
        p.shader = linear(0f, cy + 0.08f * w, 0f, cy + 0.24f * w, intArrayOf(0x00000000, t[3]), null)
        cv.drawRect(cx - 0.5f * w, cy + 0.08f * w, cx + 0.5f * w, cy + 0.25f * w, p)
        cv.restore()
    }

    // ---------- csapadék ----------
    private fun drops(cv: Canvas, cx: Float, top: Float, w: Float, n: Int, heavy: Boolean) {
        val len = (if (heavy) 0.19f else 0.13f) * w
        val th = (if (heavy) 0.03f else 0.038f) * w
        val p = paint()
        for (i in 0 until n) {
            val row = i % 2
            val x = cx + (i - (n - 1) / 2f) * 0.16f * w
            val y = top + row * 0.12f * w + (i % 3) * 0.02f * w
            val dx = -0.25f * len
            val path = android.graphics.Path().apply {
                moveTo(x, y)
                cubicTo(x + th, y + len * 0.55f, x + th * 1.1f + dx, y + len * 0.8f, x + dx, y + len)
                cubicTo(x - th * 1.1f + dx, y + len * 0.8f, x - th, y + len * 0.55f, x, y)
                close()
            }
            p.shader = linear(x, y, x + dx, y + len, intArrayOf(0x30BFE6FF, 0xFF8ED0FF.toInt(), 0xFF2E8BE6.toInt()), floatArrayOf(0f, 0.5f, 1f))
            cv.drawPath(path, p)
        }
    }

    private fun flake(cv: Canvas, x: Float, y: Float, r: Float) {
        val path = android.graphics.Path()
        for (k in 0 until 6) {
            val a = Math.PI / 3 * k + Math.PI / 6
            path.moveTo(x, y)
            path.lineTo(x + (Math.cos(a) * r).toFloat(), y + (Math.sin(a) * r).toFloat())
            val bx = x + (Math.cos(a) * r * 0.55).toFloat()
            val by = y + (Math.sin(a) * r * 0.55).toFloat()
            for (sg in intArrayOf(-1, 1)) {
                path.moveTo(bx, by)
                path.lineTo(bx + (Math.cos(a + sg * 0.8) * r * 0.38).toFloat(), by + (Math.sin(a + sg * 0.8) * r * 0.38).toFloat())
            }
        }
        val p = paint().apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        p.color = 0x667FC8FF; p.strokeWidth = 0.36f * r; cv.drawPath(path, p)
        p.color = Color.WHITE; p.strokeWidth = 0.16f * r; cv.drawPath(path, p)
    }

    private fun snow(cv: Canvas, cx: Float, top: Float, w: Float, n: Int) {
        val pos = arrayOf(
            floatArrayOf(-0.24f, 0.04f, 0.075f), floatArrayOf(0.02f, 0f, 0.06f), floatArrayOf(0.25f, 0.05f, 0.08f),
            floatArrayOf(-0.11f, 0.17f, 0.065f), floatArrayOf(0.15f, 0.19f, 0.06f), floatArrayOf(0.33f, 0.2f, 0.045f)
        )
        for (i in 0 until minOf(n, pos.size)) {
            val k = pos[i]
            flake(cv, cx + k[0] * w, top + k[1] * w + k[2] * w, k[2] * w)
        }
    }

    private fun bolt(cv: Canvas, cx: Float, top: Float, s: Float) {
        fun pl(pts: Array<FloatArray>) = android.graphics.Path().apply {
            moveTo(cx + pts[0][0] * s, top + pts[0][1] * s)
            for (i in 1 until pts.size) lineTo(cx + pts[i][0] * s, top + pts[i][1] * s)
        }
        val main = pl(arrayOf(floatArrayOf(0.06f, 0f), floatArrayOf(-0.06f, 0.14f), floatArrayOf(0.04f, 0.16f),
            floatArrayOf(-0.08f, 0.33f), floatArrayOf(0.02f, 0.34f), floatArrayOf(-0.05f, 0.47f)))
        val branch = pl(arrayOf(floatArrayOf(-0.06f, 0.14f), floatArrayOf(-0.16f, 0.22f), floatArrayOf(-0.2f, 0.3f)))
        // kék ragyogás a felhő alján
        val g = paint()
        g.shader = radial(cx, top, 0.42f * s, intArrayOf(0x8866B8FF.toInt(), 0x0066B8FF), null)
        cv.drawOval(RectF(cx - 0.42f * s, top - 0.12f * s, cx + 0.42f * s, top + 0.2f * s), g)
        val p = paint().apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
        for ((wd, col) in listOf(0.1f to 0x3378C8FF, 0.055f to 0x8899DDFF.toInt(), 0.026f to 0xFFFFFFFF.toInt())) {
            p.strokeWidth = wd * s; p.color = col
            cv.drawPath(main, p)
            p.strokeWidth = wd * s * 0.7f
            cv.drawPath(branch, p)
        }
    }

    private fun fog(cv: Canvas, cx: Float, top: Float, w: Float) {
        val p = paint()
        for (i in 0 until 3) {
            val y = top + i * 0.11f * w
            val x0 = cx - 0.42f * w + (i % 2) * 0.08f * w
            val r = RectF(x0, y, x0 + 0.76f * w, y + 0.06f * w)
            p.shader = linear(r.left, 0f, r.right, 0f, intArrayOf(0xFFE0E6EC.toInt(), 0xFF9AA6B2.toInt()), null)
            p.setShadowLayer(0.02f * w, 0f, 0.015f * w, 0x44000000)
            cv.drawRoundRect(r, 0.03f * w, 0.03f * w, p)
        }
    }

    /** Ikon a WMO kód szerint, (cx, cy) középpontú, s méretű négyzetbe; éjjel a [time] szerinti holdfázissal. */
    fun draw(cv: Canvas, code: Int, day: Boolean, cx: Float, cy: Float, s: Float, time: Long = System.currentTimeMillis()) {
        val ph = moonPhase(time)
        fun light(x: Float, y: Float, r: Float) = if (day) sun(cv, x, y, r) else moon(cv, x, y, r * 0.92f, ph)
        val rainy = code in 51..67 || code in 80..82
        val snowy = code in 71..77 || code == 85 || code == 86
        val storm = code >= 95
        when {
            code == 0 -> light(cx, cy, 0.3f * s)
            code == 1 -> {
                light(cx - 0.1f * s, cy - 0.1f * s, 0.27f * s)
                cloud(cv, cx + 0.14f * s, cy + 0.16f * s, 0.6f * s, 0)
            }
            code == 2 -> {
                light(cx - 0.15f * s, cy - 0.15f * s, 0.24f * s)
                cloud(cv, cx + 0.05f * s, cy + 0.1f * s, 0.84f * s, 0)
            }
            code == 3 -> {
                cloud(cv, cx + 0.15f * s, cy - 0.1f * s, 0.62f * s, 1)
                cloud(cv, cx - 0.05f * s, cy + 0.1f * s, 0.86f * s, 0)
            }
            code == 45 || code == 48 -> {
                cloud(cv, cx, cy - 0.12f * s, 0.78f * s, 0)
                fog(cv, cx, cy + 0.12f * s, s)
            }
            storm -> {
                cloud(cv, cx, cy - 0.16f * s, 0.92f * s, 2)
                bolt(cv, cx + 0.02f * s, cy + 0.02f * s, s)
                drops(cv, cx + 0.24f * s, cy + 0.08f * s, 0.6f * s, 2, true)
            }
            rainy || snowy -> {
                if (code in 80..86) light(cx - 0.18f * s, cy - 0.26f * s, 0.24f * s)
                val heavy = code == 63 || code == 65 || code == 67 || code == 81 || code == 82
                cloud(cv, cx, cy - 0.14f * s, 0.92f * s, if (heavy) 1 else 0)
                when {
                    snowy -> snow(cv, cx, cy + 0.06f * s, s, if (code == 75 || code == 86) 6 else 4)
                    code in 56..57 || code in 66..67 -> {
                        drops(cv, cx - 0.12f * s, cy + 0.08f * s, 0.6f * s, 3, false)
                        snow(cv, cx + 0.18f * s, cy + 0.1f * s, 0.5f * s, 2)
                    }
                    else -> drops(cv, cx, cy + 0.08f * s, s * (if (heavy) 1f else 0.85f),
                        if (heavy) 6 else if (code in 51..57) 3 else 4, heavy)
                }
            }
            else -> cloud(cv, cx, cy, 0.9f * s, 0)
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
