package hu.kardos.naptar

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale

/**
 * Tömör információ az értesítési sávban: közelgő esemény, aktuális időjárás vagy előrejelzés.
 * GPS-t nem használ: az időjáráshoz a telefon utolsó ismert (hálózati) helyét veszi.
 */
object Info {
    const val MODE_OFF = 0
    const val MODE_EVENT = 1
    const val MODE_WEATHER = 2
    const val MODE_FORECAST = 3
    const val MODE_TRACK = 4

    val modeNames = arrayOf("Kikapcsolva", "Közelgő esemény", "Időjárás most", "Időjárás-előrejelzés (ma, holnap)", "Helyküldés állapota")

    private const val CH = "info"
    const val NOTIF_ID = 78

    private fun sp(c: Context) = c.getSharedPreferences("info", Context.MODE_PRIVATE)
    fun mode(c: Context) = sp(c).getInt("mode", MODE_OFF)
    fun setMode(c: Context, m: Int) {
        sp(c).edit().putInt("mode", m).apply()
    }

    // ---------- időjárás (Open-Meteo, kulcs nélkül) ----------

    private val wmo = mapOf(
        0 to ("☀️" to "derült"), 1 to ("🌤️" to "többnyire derült"), 2 to ("⛅" to "részben felhős"),
        3 to ("☁️" to "borult"), 45 to ("🌫️" to "köd"), 48 to ("🌫️" to "zúzmarás köd"),
        51 to ("🌦️" to "gyenge szitálás"), 53 to ("🌦️" to "szitálás"), 55 to ("🌦️" to "erős szitálás"),
        56 to ("🌧️" to "ónos szitálás"), 57 to ("🌧️" to "ónos szitálás"),
        61 to ("🌧️" to "gyenge eső"), 63 to ("🌧️" to "eső"), 65 to ("🌧️" to "erős eső"),
        66 to ("🌧️" to "ónos eső"), 67 to ("🌧️" to "ónos eső"),
        71 to ("🌨️" to "gyenge havazás"), 73 to ("🌨️" to "havazás"), 75 to ("❄️" to "erős havazás"),
        77 to ("🌨️" to "hószemcse"), 80 to ("🌦️" to "zápor"), 81 to ("🌦️" to "zápor"), 82 to ("⛈️" to "heves zápor"),
        85 to ("🌨️" to "hózápor"), 86 to ("🌨️" to "hózápor"),
        95 to ("⛈️" to "zivatar"), 96 to ("⛈️" to "zivatar jéggel"), 99 to ("⛈️" to "zivatar jéggel")
    )

    private fun icon(code: Int) = wmo[code]?.first ?: "🌡️"
    private fun desc(code: Int) = wmo[code]?.second ?: "?"
    private fun deg(v: Double) = Math.round(v).toInt().toString()

    /** Időjárás frissítése, ha régebbi 30 percnél (hálózati hívás: háttérszálról!). */
    fun refreshWeather(c: Context, force: Boolean = false) {
        val p = sp(c)
        if (!force && System.currentTimeMillis() - p.getLong("wAt", 0L) < 30 * 60_000L) return
        val l = Track.lastKnown(c)
        val lat = l?.latitude ?: p.getFloat("lat", 47.4979f).toDouble()
        val lon = l?.longitude ?: p.getFloat("lon", 19.0402f).toDouble()
        try {
            val u = String.format(
                Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f" +
                    "&current=temperature_2m,apparent_temperature,weather_code,wind_speed_10m" +
                    "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
                    "&timezone=auto&forecast_days=2",
                lat, lon
            )
            val conn = URL(u).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val j = JSONObject(body)
            val cur = j.getJSONObject("current")
            val d = j.getJSONObject("daily")
            p.edit()
                .putLong("wAt", System.currentTimeMillis())
                .putFloat("lat", lat.toFloat()).putFloat("lon", lon.toFloat())
                .putFloat("t", cur.getDouble("temperature_2m").toFloat())
                .putFloat("feel", cur.getDouble("apparent_temperature").toFloat())
                .putInt("code", cur.getInt("weather_code"))
                .putFloat("wind", cur.getDouble("wind_speed_10m").toFloat())
                .putInt("c0", d.getJSONArray("weather_code").getInt(0))
                .putInt("c1", d.getJSONArray("weather_code").getInt(1))
                .putFloat("min0", d.getJSONArray("temperature_2m_min").getDouble(0).toFloat())
                .putFloat("max0", d.getJSONArray("temperature_2m_max").getDouble(0).toFloat())
                .putFloat("min1", d.getJSONArray("temperature_2m_min").getDouble(1).toFloat())
                .putFloat("max1", d.getJSONArray("temperature_2m_max").getDouble(1).toFloat())
                .putInt("pp0", d.getJSONArray("precipitation_probability_max").optInt(0, -1))
                .putInt("pp1", d.getJSONArray("precipitation_probability_max").optInt(1, -1))
                .apply()
        } catch (e: Exception) {
        }
    }

    private fun weatherNow(c: Context): Pair<String, String> {
        val p = sp(c)
        if (p.getLong("wAt", 0L) == 0L) return "Időjárás betöltése…" to "Kell hozzá internet"
        val code = p.getInt("code", 0)
        val title = "${icon(code)} ${deg(p.getFloat("t", 0f).toDouble())} °C · ${desc(code)}"
        val text = "Érzet ${deg(p.getFloat("feel", 0f).toDouble())}° · szél ${deg(p.getFloat("wind", 0f).toDouble())} km/h · " +
            "ma ${deg(p.getFloat("min0", 0f).toDouble())}…${deg(p.getFloat("max0", 0f).toDouble())}°"
        return title to text
    }

    private fun forecast(c: Context): Pair<String, String> {
        val p = sp(c)
        if (p.getLong("wAt", 0L) == 0L) return "Előrejelzés betöltése…" to "Kell hozzá internet"
        val title = "Ma ${icon(p.getInt("c0", 0))} ${deg(p.getFloat("min0", 0f).toDouble())}…${deg(p.getFloat("max0", 0f).toDouble())}°  ·  " +
            "Holnap ${icon(p.getInt("c1", 0))} ${deg(p.getFloat("min1", 0f).toDouble())}…${deg(p.getFloat("max1", 0f).toDouble())}°"
        val pp0 = p.getInt("pp0", -1)
        val pp1 = p.getInt("pp1", -1)
        val text = "${desc(p.getInt("c0", 0)).replaceFirstChar { it.uppercase() }}, holnap ${desc(p.getInt("c1", 0))}" +
            (if (pp0 >= 0 && pp1 >= 0) " · csapadék $pp0% / $pp1%" else "")
        return title to text
    }

    // ---------- közelgő esemény ----------

    private fun dayWord(d: LocalDate): String {
        val today = LocalDate.now()
        return when (d) {
            today -> "ma"
            today.plusDays(1) -> "holnap"
            else -> Hu.daysLong[d.dayOfWeek.value - 1]
        }
    }

    private fun hm(t: LocalDateTime) = String.format("%02d:%02d", t.hour, t.minute)

    private fun upcoming(c: Context): List<Ev> {
        val now = LocalDateTime.now()
        val today = LocalDate.now()
        return CalendarRepo.events(c, today, today.plusDays(7))
            .filter { if (it.allDay) !it.endDate.isBefore(today) else it.endTime.isAfter(now) }
            .sortedWith(compareBy<Ev>({ if (it.allDay) it.startDate.atStartOfDay() else it.startTime }, { !it.allDay }))
    }

    private fun event(c: Context): Pair<String, String> {
        if (!CalendarRepo.hasPermission(c)) return "Naptár" to "Nincs naptár-hozzáférés"
        val now = LocalDateTime.now()
        val list = upcoming(c)
        // az egész napos események csak a mai napra számítanak, időzítettek előnyt kapnak
        val timed = list.filter { !it.allDay }
        val ev = timed.firstOrNull() ?: list.firstOrNull() ?: return "Nincs közelgő esemény" to "A következő 7 napban"
        val title: String
        val text: String
        if (ev.allDay) {
            title = ev.title
            text = "Egész nap · ${dayWord(ev.startDate)}"
        } else if (!ev.startTime.isAfter(now)) {
            title = "Most: ${ev.title}"
            text = "${hm(ev.endTime)}-ig" + (timed.getOrNull(1)?.let { " · utána ${hm(it.startTime)} ${it.title}" } ?: "")
        } else {
            val d = ev.startTime.toLocalDate()
            title = "${hm(ev.startTime)} ${ev.title}"
            val mins = Duration.between(now, ev.startTime).toMinutes()
            val mikor = when {
                d == LocalDate.now() && mins < 60 -> "$mins perc múlva"
                d == LocalDate.now() -> "${mins / 60} óra ${mins % 60} perc múlva"
                else -> dayWord(d)
            }
            text = mikor + (timed.getOrNull(1)?.let { n ->
                " · utána " + (if (n.startTime.toLocalDate() == d) "" else dayWord(n.startTime.toLocalDate()) + " ") +
                    "${hm(n.startTime)} ${n.title}"
            } ?: "")
        }
        return title to text
    }

    /** Mikor változik legközelebb az esemény-szöveg (kezdés/vég), ms múlva; max. 30 perc. */
    fun nextChangeMs(c: Context): Long {
        var best = 30 * 60_000L
        if (mode(c) != MODE_EVENT) return best
        val now = LocalDateTime.now()
        for (ev in upcoming(c).filter { !it.allDay }.take(3)) {
            for (t in listOf(ev.startTime, ev.endTime)) {
                if (t.isAfter(now)) {
                    val ms = Duration.between(now, t).toMillis() + 2_000L
                    if (ms < best) best = ms
                }
            }
        }
        // "x perc múlva" frissüljön az utolsó órában
        val first = upcoming(c).firstOrNull { !it.allDay && it.startTime.isAfter(now) }
        if (first != null && Duration.between(now, first.startTime).toMinutes() < 60) best = minOf(best, 5 * 60_000L)
        return best.coerceAtLeast(60_000L)
    }

    /** Az értesítés címe és szövege a választott mód szerint; null = ne legyen saját info. */
    fun content(c: Context): Pair<String, String>? = when (mode(c)) {
        MODE_EVENT -> event(c)
        MODE_WEATHER -> weatherNow(c)
        MODE_FORECAST -> forecast(c)
        else -> null
    }

    fun iconRes(c: Context) = when (mode(c)) {
        MODE_WEATHER, MODE_FORECAST -> R.drawable.ic_cloud
        MODE_EVENT -> R.drawable.ic_today
        else -> R.drawable.ic_location
    }

    // ---------- önálló értesítés (ha nem fut a helyküldés) ----------

    private fun channel(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CH) == null) {
            nm.createNotificationChannel(NotificationChannel(CH, "Információ (esemény, időjárás)", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            })
        }
    }

    fun openAppIntent(c: Context): PendingIntent = PendingIntent.getActivity(
        c, 2, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    /** Frissíti az info-értesítést (háttérszálról hívandó az időjárás miatt). */
    fun update(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        val m = mode(c)
        if (m == MODE_WEATHER || m == MODE_FORECAST) refreshWeather(c)
        if (TrackService.running) {
            // a helyküldés értesítése mutatja az infót, külön értesítés nem kell
            nm.cancel(NOTIF_ID)
            TrackService.instance?.refreshNotif()
        } else {
            val ct = content(c)
            if (ct == null) {
                nm.cancel(NOTIF_ID)
            } else {
                channel(c)
                val n = Notification.Builder(c, CH)
                    .setSmallIcon(iconRes(c))
                    .setContentTitle(ct.first)
                    .setContentText(ct.second)
                    .setOngoing(true)
                    .setShowWhen(false)
                    .setOnlyAlertOnce(true)
                    .setContentIntent(openAppIntent(c))
                    .build()
                try {
                    nm.notify(NOTIF_ID, n)
                } catch (e: SecurityException) {
                }
            }
        }
        schedule(c)
    }

    private fun alarmIntent(c: Context) = PendingIntent.getBroadcast(
        c, 4720, Intent(c, InfoReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    fun schedule(c: Context) {
        val am = c.getSystemService(AlarmManager::class.java)
        if (mode(c) == MODE_OFF || mode(c) == MODE_TRACK) {
            am.cancel(alarmIntent(c)); return
        }
        val at = System.currentTimeMillis() + nextChangeMs(c)
        try {
            if (Track.canExact(c)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarmIntent(c))
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarmIntent(c))
        } catch (e: Exception) {
        }
    }

    /** Háttérszálon frissít (pl. az app megnyitásakor, beállítás után). */
    fun updateAsync(c: Context) {
        val app = c.applicationContext
        Thread { try { update(app) } catch (e: Exception) {} }.start()
    }
}

class InfoReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        val pr = goAsync()
        Thread {
            try {
                Info.update(c.applicationContext)
            } catch (e: Exception) {
            } finally {
                pr.finish()
            }
        }.start()
    }
}
