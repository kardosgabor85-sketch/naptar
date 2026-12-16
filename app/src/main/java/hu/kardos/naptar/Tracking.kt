package hu.kardos.naptar

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

/** Egy pozíció. */
data class Fix(
    val lat: Double, val lon: Double, val acc: Float, val alt: Double,
    val speed: Float, val bearing: Float, val time: Long, val batt: Int
) {
    fun toLine() = "$lat;$lon;$acc;$alt;$speed;$bearing;$time;$batt"

    companion object {
        fun fromLine(s: String): Fix? = try {
            val p = s.split(";")
            Fix(p[0].toDouble(), p[1].toDouble(), p[2].toFloat(), p[3].toDouble(), p[4].toFloat(), p[5].toFloat(), p[6].toLong(), p[7].toInt())
        } catch (e: Exception) {
            null
        }

        fun of(c: Context, l: Location) = Fix(
            l.latitude, l.longitude, l.accuracy, l.altitude, l.speed, l.bearing, l.time, Track.battery(c)
        )
    }
}

/** Beállítások, sorban álló pozíciók és küldés. */
object Track {
    const val FMT_TRACCAR = 0
    const val FMT_JSON = 1
    const val FMT_GET = 2

    private fun sp(c: Context) = c.getSharedPreferences("track", Context.MODE_PRIVATE)
    private val lock = Any()

    fun enabled(c: Context) = sp(c).getBoolean("on", false)
    fun url(c: Context) = sp(c).getString("url", "") ?: ""
    fun format(c: Context) = sp(c).getInt("fmt", FMT_TRACCAR)
    fun intervalMin(c: Context) = sp(c).getInt("int", 5)
    fun intervalMs(c: Context) = intervalMin(c) * 60_000L
    fun token(c: Context) = sp(c).getString("token", "") ?: ""
    fun deviceId(c: Context): String {
        val s = sp(c).getString("dev", null)
        if (!s.isNullOrBlank()) return s
        @SuppressLint("HardwareIds")
        val aid = Settings.Secure.getString(c.contentResolver, Settings.Secure.ANDROID_ID) ?: "telefon"
        return aid.take(10)
    }

    fun save(c: Context, on: Boolean, url: String, fmt: Int, interval: Int, token: String, dev: String) {
        sp(c).edit().putBoolean("on", on).putString("url", url.trim()).putInt("fmt", fmt)
            .putInt("int", interval).putString("token", token.trim()).putString("dev", dev.trim()).apply()
    }

    fun lastSent(c: Context) = sp(c).getLong("lastSent", 0L)
    fun lastResult(c: Context) = sp(c).getString("lastRes", "") ?: ""
    private fun setResult(c: Context, ok: Boolean, msg: String) {
        val t = DateTimeFormatter.ofPattern("MM.dd. HH:mm:ss").format(Instant.now().atZone(ZoneId.systemDefault()))
        val e = sp(c).edit().putString("lastRes", "$t  ${if (ok) "✓" else "✗"} $msg")
        if (ok) e.putLong("lastSent", System.currentTimeMillis())
        e.apply()
    }

    fun battery(c: Context): Int = try {
        (c.getSystemService(Context.BATTERY_SERVICE) as BatteryManager).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    } catch (e: Exception) {
        -1
    }

    // ---------- sor (offline puffer) ----------

    private fun qfile(c: Context) = File(c.filesDir, "track_queue.txt")

    fun queued(c: Context): Int = synchronized(lock) {
        val f = qfile(c)
        if (!f.exists()) 0 else f.readLines().count { it.isNotBlank() }
    }

    fun enqueue(c: Context, fx: Fix) = synchronized(lock) {
        val f = qfile(c)
        val lines = if (f.exists()) f.readLines().filter { it.isNotBlank() }.toMutableList() else mutableListOf()
        lines += fx.toLine()
        while (lines.size > 5000) lines.removeAt(0)
        f.writeText(lines.joinToString("\n") + "\n")
    }

    /** A sorban álló pozíciók elküldése a legrégebbitől; hibánál megáll. */
    fun flush(c: Context) = synchronized(lock) {
        val f = qfile(c)
        if (!f.exists()) return@synchronized
        val lines = f.readLines().filter { it.isNotBlank() }.toMutableList()
        var sent = 0
        while (lines.isNotEmpty()) {
            val fx = Fix.fromLine(lines[0])
            if (fx == null) { lines.removeAt(0); continue }
            val (ok, msg) = send(c, fx)
            if (!ok) {
                setResult(c, false, msg + (if (lines.size > 1) " (sorban: ${lines.size})" else ""))
                break
            }
            lines.removeAt(0)
            sent++
            setResult(c, true, msg + (if (sent > 1) " ($sent db)" else ""))
            if (sent >= 300) break
        }
        f.writeText(if (lines.isEmpty()) "" else lines.joinToString("\n") + "\n")
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** Egy pozíció elküldése; (siker, üzenet). */
    fun send(c: Context, fx: Fix): Pair<Boolean, String> {
        val base = url(c)
        if (base.isBlank()) return false to "nincs cím megadva"
        val id = deviceId(c)
        val q = "id=${enc(id)}&lat=${fx.lat}&lon=${fx.lon}&timestamp=${fx.time / 1000}" +
            "&speed=${fx.speed * 1.943844f}&bearing=${fx.bearing}&altitude=${fx.alt}&accuracy=${fx.acc}&batt=${fx.batt}"
        val sep = if (base.contains("?")) "&" else "?"
        return try {
            when (format(c)) {
                FMT_JSON -> {
                    val iso = Instant.ofEpochMilli(fx.time).atZone(ZoneId.systemDefault()).toOffsetDateTime().toString()
                    val body = "{\"id\":\"${id.replace("\"", "")}\",\"lat\":${fx.lat},\"lon\":${fx.lon},\"acc\":${fx.acc}," +
                        "\"alt\":${fx.alt},\"speed\":${fx.speed},\"bearing\":${fx.bearing},\"batt\":${fx.batt}," +
                        "\"time\":\"$iso\",\"ts\":${fx.time / 1000}}"
                    http(c, "POST", base, body)
                }
                FMT_GET -> http(c, "GET", base + sep + q, null)
                else -> http(c, "POST", base + sep + q, "")
            }
        } catch (e: Exception) {
            false to (e.javaClass.simpleName + ": " + (e.message ?: "")).take(120)
        }
    }

    private fun http(c: Context, method: String, url: String, body: String?): Pair<Boolean, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 15_000
        conn.requestMethod = method
        conn.setRequestProperty("User-Agent", "Naptar-Tracker")
        val tok = token(c)
        if (tok.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer $tok")
        if (body != null) {
            conn.doOutput = true
            if (body.isNotEmpty()) conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            val bytes = body.toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
        }
        val code = conn.responseCode
        val txt = try {
            (if (code < 400) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        } catch (e: Exception) {
            ""
        }
        conn.disconnect()
        return (code in 200..299) to ("HTTP $code" + if (txt.isNotBlank()) " " + txt.trim().take(60) else "")
    }

    // ---------- szolgáltatás indítása / őrkutya ----------

    fun hasLocation(c: Context) =
        c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasBackground(c: Context) = Build.VERSION.SDK_INT < 29 ||
        c.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun batteryExempt(c: Context) =
        (c.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(c.packageName)

    fun start(c: Context) {
        if (!enabled(c) || !hasLocation(c)) return
        try {
            c.startForegroundService(Intent(c, TrackService::class.java))
        } catch (e: Exception) {
            setResult(c, false, "indítás tiltva: " + (e.message ?: "").take(60))
        }
        scheduleWatchdog(c)
    }

    fun stop(c: Context) {
        c.stopService(Intent(c, TrackService::class.java))
        val am = c.getSystemService(AlarmManager::class.java)
        am.cancel(watchdogIntent(c))
    }

    private fun watchdogIntent(c: Context) = PendingIntent.getBroadcast(
        c, 4711, Intent(c, TrackWatchdog::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    fun scheduleWatchdog(c: Context, delayMs: Long = 15 * 60_000L) {
        if (!enabled(c)) return
        try {
            val am = c.getSystemService(AlarmManager::class.java)
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + delayMs, watchdogIntent(c))
        } catch (e: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    fun lastKnown(c: Context): Location? {
        if (!hasLocation(c)) return null
        val lm = c.getSystemService(LocationManager::class.java)
        var best: Location? = null
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
            val l = try { lm.getLastKnownLocation(p) } catch (e: Exception) { null } ?: continue
            if (best == null || l.time > best.time + 60_000 || (l.time >= best.time - 60_000 && l.accuracy < best.accuracy)) best = l
        }
        return best
    }
}

/** Előtérszolgáltatás: helyfrissítések + időzített küldés. */
class TrackService : Service() {

    private val exec = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private var best: Location? = null
    private var lastSendAt = 0L
    private var lm: LocationManager? = null

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) = onFix(location)
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("régi API")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    private val tick = object : Runnable {
        override fun run() {
            maybeSend(force = false)
            handler.postDelayed(this, Track.intervalMs(this@TrackService).coerceAtLeast(30_000L))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        lm = getSystemService(LocationManager::class.java)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!goForeground()) {
            stopSelf(); return START_NOT_STICKY
        }
        if (!Track.enabled(this)) {
            stopSelf(); return START_NOT_STICKY
        }
        requestUpdates()
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 20_000L)
        Track.scheduleWatchdog(this)
        if (intent?.action == ACTION_SEND_NOW) maybeSend(force = true)
        return START_STICKY
    }

    private fun goForeground(): Boolean {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CH) == null) {
            nm.createNotificationChannel(NotificationChannel(CH, "Pozíciókövetés", NotificationManager.IMPORTANCE_LOW))
        }
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(NOTIF_ID, buildNotification())
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun buildNotification(): Notification {
        val pi = PendingIntent.getActivity(
            this, 1, Intent(this, TrackingActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val res = Track.lastResult(this)
        return Notification.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_location)
            .setContentTitle("Pozíciókövetés aktív (${Track.intervalMin(this)} percenként)")
            .setContentText(if (res.isBlank()) "Még nem volt küldés" else res)
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
    }

    @SuppressLint("MissingPermission")
    private fun requestUpdates() {
        val m = lm ?: return
        if (!Track.hasLocation(this)) return
        try {
            m.removeUpdates(listener)
        } catch (e: Exception) {
        }
        val minTime = (Track.intervalMs(this) / 2).coerceIn(10_000L, 300_000L)
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            try {
                if (m.isProviderEnabled(p)) m.requestLocationUpdates(p, minTime, 0f, listener, Looper.getMainLooper())
            } catch (e: Exception) {
            }
        }
    }

    private fun onFix(l: Location) {
        val b = best
        if (b == null || l.time > b.time + 30_000 || l.accuracy <= b.accuracy || l.time - b.time > 0 && l.accuracy < 100) best = l
        maybeSend(force = false)
    }

    private fun maybeSend(force: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val interval = Track.intervalMs(this)
        if (!force && lastSendAt != 0L && now - lastSendAt < interval - 15_000L) return
        val l = best ?: Track.lastKnown(this) ?: return
        lastSendAt = now
        best = null
        val fx = Fix.of(this, l)
        val pm = getSystemService(PowerManager::class.java)
        val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "naptar:track")
        wl.acquire(60_000L)
        exec.execute {
            try {
                Track.enqueue(this, fx)
                Track.flush(this)
                getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification())
            } finally {
                if (wl.isHeld) wl.release()
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // ha a felhasználó/rendszer kisöpri az appot, hamar újraindítjuk
        Track.scheduleWatchdog(this, 5_000L)
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacks(tick)
        try {
            lm?.removeUpdates(listener)
        } catch (e: Exception) {
        }
        if (Track.enabled(this)) Track.scheduleWatchdog(this, 60_000L)
        super.onDestroy()
    }

    companion object {
        const val CH = "track"
        const val NOTIF_ID = 77
        const val ACTION_SEND_NOW = "hu.kardos.naptar.SEND_NOW"

        @Volatile
        var running = false
    }
}

/** Őrkutya: újraindítja a szolgáltatást, ha a rendszer leállította. */
class TrackWatchdog : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (!Track.enabled(c)) return
        if (!TrackService.running) {
            Track.start(c)
            // ha az indítás nem sikerült, legalább az utolsó ismert pozíciót küldjük el
            if (!TrackService.running) {
                val l = Track.lastKnown(c)
                if (l != null) {
                    val pr = goAsync()
                    Thread {
                        try {
                            Track.enqueue(c, Fix.of(c, l))
                            Track.flush(c)
                        } finally {
                            pr.finish()
                        }
                    }.start()
                }
            }
        }
        Track.scheduleWatchdog(c)
    }
}

/** Indulás telefon-újraindítás / app-frissítés után. */
class TrackBoot : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (Track.enabled(c)) Track.start(c)
        CalendarChangeJob.schedule(c)
    }
}
