package hu.kardos.naptar

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.provider.CalendarContract
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

object Hu {
    val months = arrayOf(
        "január", "február", "március", "április", "május", "június",
        "július", "augusztus", "szeptember", "október", "november", "december"
    )
    val daysShort = arrayOf("H", "K", "Sze", "Cs", "P", "Szo", "V")
    val daysUpper = arrayOf("H", "K", "SZE", "CS", "P", "SZO", "V")
    val daysLong = arrayOf("hétfő", "kedd", "szerda", "csütörtök", "péntek", "szombat", "vasárnap")
}

data class Cal(val id: Long, val name: String, val color: Int, val account: String, val accountType: String, val baseColor: Int)

data class Ev(
    val id: Long,
    val title: String,
    val begin: Long,
    val end: Long,
    val allDay: Boolean,
    val color: Int,
    val calId: Long,
    val startDate: LocalDate,
    val endDate: LocalDate,          // utolsó nap, amelyre esik (inkluzív)
    val startTime: LocalDateTime,
    val endTime: LocalDateTime
)

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("naptar", Context.MODE_PRIVATE)

    fun hidden(c: Context): Set<Long> =
        (sp(c).getStringSet("hidden", emptySet()) ?: emptySet()).mapNotNull { it.toLongOrNull() }.toSet()

    fun setHidden(c: Context, s: Set<Long>) {
        sp(c).edit().putStringSet("hidden", s.map { it.toString() }.toSet()).apply()
    }

    fun startHour(c: Context) = sp(c).getInt("startHour", 8)
    fun endHour(c: Context) = sp(c).getInt("endHour", 22)
    fun bgAlpha(c: Context) = sp(c).getInt("bgAlpha", 0)

    fun save(c: Context, start: Int, end: Int, alpha: Int) {
        sp(c).edit().putInt("startHour", start).putInt("endHour", end).putInt("bgAlpha", alpha).apply()
    }

    fun calColor(c: Context, id: Long): Int? =
        if (sp(c).contains("cc_$id")) sp(c).getInt("cc_$id", 0) else null

    fun setCalColor(c: Context, id: Long, color: Int?) {
        val e = sp(c).edit()
        if (color == null) e.remove("cc_$id") else e.putInt("cc_$id", color)
        e.apply()
    }

    fun evColor(c: Context, eventId: Long): Int? =
        if (sp(c).contains("ec_$eventId")) sp(c).getInt("ec_$eventId", 0) else null

    fun setEvColor(c: Context, eventId: Long, color: Int?) {
        val e = sp(c).edit()
        if (color == null) e.remove("ec_$eventId") else e.putInt("ec_$eventId", color)
        e.apply()
    }

    fun lastCal(c: Context) = sp(c).getLong("lastCal", -1L)
    fun setLastCal(c: Context, id: Long) {
        sp(c).edit().putLong("lastCal", id).apply()
    }

    /** A BC színtulajdonságának neve és egy minta-értéke (az íráshoz ugyanilyen formátum kell). */
    fun extColorName(c: Context): String? = sp(c).getString("extName", null)
    fun extColorSample(c: Context): String = sp(c).getString("extSample", "") ?: ""
    fun setExtColorName(c: Context, name: String, sample: String) {
        if (sp(c).getString("extName", null) != name) {
            sp(c).edit().putString("extName", name).putString("extSample", sample).apply()
        }
    }

    fun weekOffset(c: Context, id: Int) = sp(c).getInt("wo_$id", 0)
    fun setWeekOffset(c: Context, id: Int, v: Int) {
        sp(c).edit().putInt("wo_$id", v).apply()
    }
}

object CalendarRepo {

    fun hasPermission(c: Context) =
        c.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun calendars(c: Context): List<Cal> {
        if (!hasPermission(c)) return emptyList()
        val list = mutableListOf<Cal>()
        val proj = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.CALENDAR_COLOR,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.ACCOUNT_TYPE
        )
        try {
            c.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI, proj, null, null,
                CalendarContract.Calendars._ID
            )?.use { cur ->
                while (cur.moveToNext()) {
                    val id = cur.getLong(0)
                    val base = opaque(cur.getInt(2))
                    list += Cal(
                        id,
                        cur.getString(1) ?: "",
                        Prefs.calColor(c, id) ?: base,
                        cur.getString(3) ?: "",
                        cur.getString(4) ?: "",
                        base
                    )
                }
            }
        } catch (e: Exception) {
        }
        return list
    }

    /** Események a [from, toExclusive) napokra, a rejtett naptárak nélkül. */
    fun events(c: Context, from: LocalDate, toExclusive: LocalDate): List<Ev> {
        if (!hasPermission(c)) return emptyList()
        val zone = ZoneId.systemDefault()
        val begin = from.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val end = toExclusive.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(builder, begin)
        ContentUris.appendId(builder, end)
        val proj = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.DISPLAY_COLOR,
            CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.EVENT_COLOR,
            CalendarContract.Instances.EVENT_COLOR_KEY
        )
        val hidden = Prefs.hidden(c)
        val cals = calendars(c).associateBy { it.id }
        val keyColors = eventColorKeys(c)
        val out = mutableListOf<Ev>()
        try {
            val cursor = try {
                c.contentResolver.query(builder.build(), proj, null, null, null)
            } catch (e: Exception) {
                c.contentResolver.query(builder.build(), proj.copyOf(7).requireNoNulls(), null, null, null)
            }
            cursor?.use { cur ->
                val extCols = cur.columnCount >= 9
                while (cur.moveToNext()) {
                    val calId = cur.getLong(6)
                    if (calId in hidden) continue
                    val b = cur.getLong(2)
                    var e = cur.getLong(3)
                    if (e < b) e = b
                    val allDay = cur.getInt(4) != 0
                    val sd: LocalDate
                    var ed: LocalDate
                    val st: LocalDateTime
                    val et: LocalDateTime
                    if (allDay) {
                        sd = Instant.ofEpochMilli(b).atZone(ZoneOffset.UTC).toLocalDate()
                        ed = Instant.ofEpochMilli(e).atZone(ZoneOffset.UTC).toLocalDate().minusDays(1)
                        if (ed.isBefore(sd)) ed = sd
                        st = sd.atStartOfDay()
                        et = ed.plusDays(1).atStartOfDay()
                    } else {
                        st = Instant.ofEpochMilli(b).atZone(zone).toLocalDateTime()
                        et = Instant.ofEpochMilli(e).atZone(zone).toLocalDateTime()
                        sd = st.toLocalDate()
                        ed = if (et.toLocalTime() == LocalTime.MIDNIGHT && et.toLocalDate().isAfter(sd))
                            et.toLocalDate().minusDays(1) else et.toLocalDate()
                    }
                    if (ed.isBefore(from) || !sd.isBefore(toExclusive)) continue
                    val evId = cur.getLong(0)
                    val cal = cals[calId]
                    // szín: saját beállítás > esemény színe > színkulcs > naptár (felülírt) színe > megjelenítési szín
                    var evOwn: Int? = null
                    if (extCols) {
                        if (!cur.isNull(7) && cur.getInt(7) != 0) evOwn = opaque(cur.getInt(7))
                        if (evOwn == null && !cur.isNull(8) && cal != null) {
                            evOwn = keyColors[cal.account + "|" + cal.accountType + "|" + cur.getString(8)]
                        }
                    }
                    val color = Prefs.evColor(c, evId) ?: evOwn ?: cal?.color ?: opaque(cur.getInt(5))
                    out += Ev(
                        evId,
                        cur.getString(1)?.takeIf { it.isNotBlank() } ?: "(nincs cím)",
                        b, e, allDay, color, calId, sd, ed, st, et
                    )
                }
            }
        } catch (e: Exception) {
        }
        // más appok (pl. Business Calendar) által az eseményhez mentett szín
        val propColors = extPropColors(c, out.map { it.id }.distinct())
        if (propColors.isNotEmpty()) {
            for (i in out.indices) {
                val ev = out[i]
                val pc = propColors[ev.id] ?: continue
                if (Prefs.evColor(c, ev.id) == null) out[i] = ev.copy(color = pc)
            }
        }
        // Üzleti Naptár (Business Calendar) saját színei: rejtett eseménytulajdonságban
        val ext = extendedColors(c, out.map { it.id }.toSet())
        val res = if (ext.isEmpty()) out else out.map { ev ->
            val x = ext[ev.id]
            if (x != null && Prefs.evColor(c, ev.id) == null) ev.copy(color = x) else ev
        }.toMutableList()
        res.sortWith(compareBy<Ev>({ !it.allDay }, { it.startTime }, { it.title }))
        return res
    }

    /** Színnek tűnő érték felismerése: egész szám (ARGB), #RRGGBB, #AARRGGBB vagy hex szám. */
    fun parseColor(v: String?): Int? {
        if (v == null) return null
        val t = v.trim()
        if (t.isEmpty()) return null
        try {
            if (t.startsWith("#")) return opaque(android.graphics.Color.parseColor(t))
            t.toLongOrNull()?.let { return opaque(it.toInt()) }
            if (t.length == 6 || t.length == 8) return opaque(java.lang.Long.parseLong(t, 16).toInt())
        } catch (e: Exception) {
        }
        return null
    }

    private fun isColorName(n: String): Boolean {
        val l = n.lowercase()
        return l.contains("color") || l.contains("colour") || l.contains("farbe")
    }

    /** Eseményenként a színnek látszó kiterjesztett tulajdonság (a BC így szinkronizálja a bővített színeket). */
    fun extendedColors(c: Context, ids: Set<Long>): Map<Long, Int> {
        if (ids.isEmpty()) return emptyMap()
        val map = HashMap<Long, Int>()
        try {
            for (chunk in ids.chunked(400)) {
                c.contentResolver.query(
                    CalendarContract.ExtendedProperties.CONTENT_URI,
                    arrayOf(
                        CalendarContract.ExtendedProperties.EVENT_ID,
                        CalendarContract.ExtendedProperties.NAME,
                        CalendarContract.ExtendedProperties.VALUE
                    ),
                    CalendarContract.ExtendedProperties.EVENT_ID + " IN (" + chunk.joinToString(",") + ")",
                    null, null
                )?.use { cur ->
                    while (cur.moveToNext()) {
                        val name = cur.getString(1) ?: continue
                        if (!isColorName(name)) continue
                        val col = parseColor(cur.getString(2)) ?: continue
                        map[cur.getLong(0)] = col
                        Prefs.setExtColorName(c, name, cur.getString(2) ?: "")
                    }
                }
            }
        } catch (e: Exception) {
        }
        return map
    }

    /** Diagnosztika: az események összes kiterjesztett tulajdonsága. */
    fun extendedDump(c: Context, from: LocalDate, days: Int): String {
        val evs = events(c, from, from.plusDays(days.toLong()))
        if (evs.isEmpty()) return "Nincs esemény a következő $days napban."
        val byId = evs.associateBy { it.id }
        val sb = StringBuilder()
        var found = 0
        try {
            c.contentResolver.query(
                CalendarContract.ExtendedProperties.CONTENT_URI,
                arrayOf(
                    CalendarContract.ExtendedProperties.EVENT_ID,
                    CalendarContract.ExtendedProperties.NAME,
                    CalendarContract.ExtendedProperties.VALUE
                ),
                CalendarContract.ExtendedProperties.EVENT_ID + " IN (" + byId.keys.joinToString(",") + ")",
                null, CalendarContract.ExtendedProperties.EVENT_ID
            )?.use { cur ->
                while (cur.moveToNext()) {
                    found++
                    val t = byId[cur.getLong(0)]?.title ?: "?"
                    sb.append("• ").append(t).append("\n   ").append(cur.getString(1)).append(" = ")
                        .append((cur.getString(2) ?: "null").take(80)).append("\n")
                }
            }
        } catch (e: Exception) {
            return "Hiba: ${e.message}"
        }
        if (found == 0) return "${evs.size} esemény, de egyiknek sincs kiterjesztett tulajdonsága."
        return sb.toString()
    }

    /** Kiterjesztett tulajdonságok (Google-lel szinkronizálódnak) – szín keresése bennük. */
    private fun extPropColors(c: Context, ids: List<Long>): Map<Long, Int> {
        val map = HashMap<Long, Int>()
        if (ids.isEmpty()) return map
        try {
            for (chunk in ids.chunked(400)) {
                c.contentResolver.query(
                    CalendarContract.ExtendedProperties.CONTENT_URI,
                    arrayOf(
                        CalendarContract.ExtendedProperties.EVENT_ID,
                        CalendarContract.ExtendedProperties.NAME,
                        CalendarContract.ExtendedProperties.VALUE
                    ),
                    CalendarContract.ExtendedProperties.EVENT_ID + " IN (" + chunk.joinToString(",") + ")",
                    null, null
                )?.use { cur ->
                    while (cur.moveToNext()) {
                        val name = cur.getString(1) ?: continue
                        if (!name.contains("color", true) && !name.contains("colour", true)) continue
                        val col = parseColor(cur.getString(2)) ?: continue
                        map[cur.getLong(0)] = col
                    }
                }
            }
        } catch (e: Exception) {
        }
        return map
    }

    fun parseColor(v: String?): Int? {
        val s = v?.trim() ?: return null
        if (s.isEmpty()) return null
        return try {
            when {
                s.startsWith("#") -> opaque(android.graphics.Color.parseColor(s))
                s.startsWith("0x", true) -> opaque(java.lang.Long.parseLong(s.substring(2), 16).toInt())
                s.matches(Regex("-?\\d+")) -> {
                    val n = s.toLong()
                    if (n == 0L || (n in 1..99)) null else opaque(n.toInt())
                }
                s.matches(Regex("[0-9a-fA-F]{6}|[0-9a-fA-F]{8}")) -> opaque(java.lang.Long.parseLong(s, 16).toInt())
                else -> null
            }
        } catch (e: Exception) {
            null
        }
    }

    /** Diagnosztika: egy esemény minden tárolt adata (szín-nyomozáshoz). */
    fun dump(c: Context, eventId: Long): String {
        val sb = StringBuilder()
        try {
            c.contentResolver.query(
                android.content.ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId),
                null, null, null, null
            )?.use { cur ->
                if (cur.moveToFirst()) {
                    sb.append("== Events ==\n")
                    for (i in 0 until cur.columnCount) {
                        val v = try { cur.getString(i) } catch (e: Exception) { "?" }
                        if (v != null && v.isNotEmpty()) sb.append(cur.getColumnName(i)).append(" = ").append(v.take(120)).append('\n')
                    }
                }
            }
        } catch (e: Exception) {
            sb.append("Events hiba: ").append(e.message).append('\n')
        }
        try {
            sb.append("\n== ExtendedProperties ==\n")
            var n = 0
            c.contentResolver.query(
                CalendarContract.ExtendedProperties.CONTENT_URI,
                arrayOf(CalendarContract.ExtendedProperties.NAME, CalendarContract.ExtendedProperties.VALUE),
                CalendarContract.ExtendedProperties.EVENT_ID + "=?", arrayOf(eventId.toString()), null
            )?.use { cur ->
                while (cur.moveToNext()) {
                    n++
                    sb.append(cur.getString(0)).append(" = ").append((cur.getString(1) ?: "").take(200)).append('\n')
                }
            }
            if (n == 0) sb.append("(nincs)\n")
        } catch (e: Exception) {
            sb.append("ExtendedProperties hiba: ").append(e.message).append('\n')
        }
        return sb.toString()
    }

    private fun eventColorKeys(c: Context): Map<String, Int> {
        val map = HashMap<String, Int>()
        try {
            c.contentResolver.query(
                CalendarContract.Colors.CONTENT_URI,
                arrayOf(
                    CalendarContract.Colors.ACCOUNT_NAME,
                    CalendarContract.Colors.ACCOUNT_TYPE,
                    CalendarContract.Colors.COLOR_KEY,
                    CalendarContract.Colors.COLOR
                ),
                CalendarContract.Colors.COLOR_TYPE + "=" + CalendarContract.Colors.TYPE_EVENT,
                null, null
            )?.use { cur ->
                while (cur.moveToNext()) {
                    map[(cur.getString(0) ?: "") + "|" + (cur.getString(1) ?: "") + "|" + (cur.getString(2) ?: "")] =
                        opaque(cur.getInt(3))
                }
            }
        } catch (e: Exception) {
        }
        return map
    }

    fun viewEventIntent(ev: Ev): Intent =
        Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, ev.id))
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, ev.begin)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, ev.end)

    fun insertIntent(date: LocalDate?): Intent {
        val i = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
        if (date != null) {
            val b = date.atTime(9, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            i.putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, b)
            i.putExtra(CalendarContract.EXTRA_EVENT_END_TIME, b + 3600_000L)
        }
        return i
    }
}

object Colors {
    fun luminance(c: Int): Double {
        fun ch(v: Int): Double {
            val s = v / 255.0
            return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * ch(Color.red(c)) + 0.7152 * ch(Color.green(c)) + 0.0722 * ch(Color.blue(c))
    }

    /** Szöveg színe egy színes háttéren. */
    fun onColor(c: Int): Int = if (luminance(c) > 0.35) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()

    /** Sötét háttéren olvasható változat (színes szöveghez). */
    fun readable(c: Int): Int {
        if (luminance(c) >= 0.12) return c
        val f = 0.45f
        return Color.rgb(
            (Color.red(c) + (255 - Color.red(c)) * f).toInt(),
            (Color.green(c) + (255 - Color.green(c)) * f).toInt(),
            (Color.blue(c) + (255 - Color.blue(c)) * f).toInt()
        )
    }
}

object Palette {
    /** A Business Calendar "bővített színpalettájához" hasonló színek. */
    val extended = intArrayOf(
        0xFFFFFFF0.toInt(), 0xFFF5F0E1.toInt(), 0xFFF6DEBF.toInt(), 0xFFD9BBA0.toInt(), 0xFFB9A693.toInt(), 0xFFC6C6C6.toInt(),
        0xFF8C8C8C.toInt(), 0xFF424242.toInt(), 0xFFD6E6FB.toInt(), 0xFF74AEF0.toInt(), 0xFF6889F2.toInt(), 0xFF418BEE.toInt(),
        0xFF2F6BEF.toInt(), 0xFF22539B.toInt(), 0xFFB9DAD8.toInt(), 0xFF8EC1BF.toInt(), 0xFF4D9B97.toInt(), 0xFF2E5B5A.toInt(),
        0xFFB2D3B8.toInt(), 0xFF6BA674.toInt(), 0xFF438A58.toInt(), 0xFF2A5E2A.toInt(), 0xFFF9E75A.toInt(), 0xFFF2BB50.toInt(),
        0xFFEF973B.toInt(), 0xFFD8642D.toInt(), 0xFFD5432A.toInt(), 0xFFA73622.toInt(), 0xFF691F12.toInt(), 0xFFFCF0F9.toInt(),
        0xFFF6D6F9.toInt(), 0xFFCCADC6.toInt(), 0xFFEE92F1.toInt(), 0xFF9C27A8.toInt(), 0xFF861F6E.toInt(), 0xFFF5E58A.toInt()
    )

    val colors = intArrayOf(
        0xFF1E5AA8.toInt(), 0xFF4A90E2.toInt(), 0xFF039BE5.toInt(), 0xFF3F51B5.toInt(),
        0xFF8E24AA.toInt(), 0xFFAD1FB0.toInt(), 0xFFC2185B.toInt(), 0xFFD50000.toInt(),
        0xFFE67C73.toInt(), 0xFFF4511E.toInt(), 0xFFF09A36.toInt(), 0xFFF6BF26.toInt(),
        0xFFF5E58A.toInt(), 0xFF33B679.toInt(), 0xFF0B8043.toInt(), 0xFF616161.toInt()
    )
}

fun opaque(c: Int): Int = c or 0xFF000000.toInt()
