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
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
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
    val speed: Float, val bearing: Float, val time: Long, val batt: Int, val wifi: String = ""
) {
    fun toLine() = "$lat;$lon;$acc;$alt;$speed;$bearing;$time;$batt;$wifi"

    companion object {
        fun fromLine(s: String): Fix? = try {
            val p = s.split(";")
            Fix(p[0].toDouble(), p[1].toDouble(), p[2].toFloat(), p[3].toDouble(), p[4].toFloat(), p[5].toFloat(), p[6].toLong(), p[7].toInt(), p.getOrElse(8) { "" })
        } catch (e: Exception) {
            null
        }

        fun of(c: Context, l: Location) = Fix(
            l.latitude, l.longitude, l.accuracy, l.altitude, l.speed, l.bearing, l.time, Track.battery(c), WifiScan.recent(c)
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
    fun format(c: Context) = sp(c).getInt("fmt", FMT_JSON)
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

    /** A szerver által kért következő küldés (mp), ha friss; különben a beállított időköz. */
    fun nextMs(c: Context): Long {
        val p = sp(c)
        val s = p.getInt("srvNext", 0)
        val at = p.getLong("srvAt", 0L)
        return if (s > 0 && System.currentTimeMillis() - at < 6 * 3600_000L) s * 1000L else intervalMs(c)
    }

    fun serverNext(c: Context) = sp(c).getInt("srvNext", 0)

    private fun parseServerReply(c: Context, body: String) {
        val m = Regex("\"kovetkezo\"\\s*:\\s*(\\d+)").find(body) ?: return
        val v = m.groupValues[1].toIntOrNull() ?: return
        sp(c).edit().putInt("srvNext", v.coerceIn(10, 7200)).putLong("srvAt", System.currentTimeMillis()).apply()
    }

    /** Sugár-szűrő (m): ennél kisebb elmozdulásnál nem küld, csak életjelet. */
    fun minDist(c: Context) = sp(c).getInt("minDist", 100)
    /** Mozgásérzékelés: álló helyzetben nem mér. */
    fun motion(c: Context) = sp(c).getBoolean("motion", true)
    fun saveMotion(c: Context, minDist: Int, motion: Boolean) {
        sp(c).edit().putInt("minDist", minDist).putBoolean("motion", motion).apply()
    }
    /** Életjel álló helyzetben (ms): legalább 20 perc, vagy amit a szerver kér, ha az ritkább. */
    fun heartbeatMs(c: Context) = maxOf(20 * 60_000L, nextMs(c))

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
            "&speed=${fx.speed * 1.943844f}&bearing=${fx.bearing}&altitude=${fx.alt}&accuracy=${fx.acc}&batt=${fx.batt}" +
            (if (fx.wifi.isNotEmpty()) "&wifi=${enc(fx.wifi)}" else "")
        val sep = if (base.contains("?")) "&" else "?"
        return try {
            when (format(c)) {
                FMT_JSON -> {
                    val iso = Instant.ofEpochMilli(fx.time).atZone(ZoneId.systemDefault()).toOffsetDateTime().toString()
                    val body = "{\"id\":\"${id.replace("\"", "")}\",\"lat\":${fx.lat},\"lon\":${fx.lon},\"acc\":${fx.acc}," +
                        "\"alt\":${fx.alt},\"speed\":${fx.speed},\"bearing\":${fx.bearing},\"batt\":${fx.batt}," +
                        "\"time\":\"$iso\",\"ts\":${fx.time / 1000},\"kuldve\":${System.currentTimeMillis() / 1000}," +
                        "\"wifi\":${org.json.JSONObject.quote(fx.wifi)}}"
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
        if (code in 200..299) parseServerReply(c, txt)
        return (code in 200..299) to ("HTTP $code" + if (txt.isNotBlank()) " " + txt.trim().take(60) else "")
    }

    // ---------- szolgáltatás indítása / őrkutya ----------

    fun hasLocation(c: Context) =
        c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasBackground(c: Context) = Build.VERSION.SDK_INT < 29 ||
        c.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Van-e hálózati (Wi-Fi/cella) helymeghatározás: a "Google helymeghatározás pontossága" kell hozzá. */
    fun networkLocation(c: Context): Boolean = try {
        c.getSystemService(LocationManager::class.java).isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    } catch (e: Exception) {
        false
    }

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
        am.cancel(tickIntent(c))
    }

    private fun watchdogIntent(c: Context) = PendingIntent.getBroadcast(
        c, 4711, Intent(c, TrackWatchdog::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun tickIntent(c: Context) = PendingIntent.getBroadcast(
        c, 4712, Intent(c, TrackWatchdog::class.java).setAction(TrackWatchdog.ACTION_TICK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    fun canExact(c: Context) = Build.VERSION.SDK_INT < 31 || c.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    /** A következő küldés ébresztője (pontos, ha engedélyezett; különben a rendszer csoportosítja). */
    fun scheduleTick(c: Context, delayMs: Long) {
        if (!enabled(c)) return
        try {
            val am = c.getSystemService(AlarmManager::class.java)
            val at = System.currentTimeMillis() + delayMs
            if (canExact(c)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, tickIntent(c))
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, tickIntent(c))
        } catch (e: Exception) {
        }
    }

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

/**
 * Előtérszolgáltatás. Hálózati hely (Wi-Fi/cella) folyamatosan, ritkán – ez alig fogyaszt;
 * GPS csak küldéskor, és csak ha a hálózati hely nem elég pontos. A küldés gyakoriságát a szerver
 * válasza ("kovetkezo") szabja meg, az ébresztést AlarmManager adja (alvó telefonnál is).
 */
class TrackService : Service() {

    private val exec = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private var best: Location? = null
    private var lastSendAt = 0L
    private var lm: LocationManager? = null
    private var gpsWaiting = false
    private var networkOk = true
    private var currentMinTime = 0L
    private var lastSentLoc: Location? = null
    private var lastRealSendAt = 0L
    private var stillCount = 0
    private var stationary = false
    private var pendingForce = false
    private var sensors: SensorManager? = null

    private val motionTrigger = object : TriggerEventListener() {
        override fun onTrigger(event: TriggerEvent?) {
            handler.post {
                stationary = false
                stillCount = 0
                currentMinTime = 0L
                requestNetworkUpdates()
                lastSendAt = 0L          // most azonnal mérjen
                notifyState()
                due(force = false)
            }
        }
    }

    private val netListener = object : LocationListener {
        override fun onLocationChanged(location: Location) = onFix(location)
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("régi API")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    private val gpsListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            onFix(location)
            if (gpsWaiting && location.accuracy <= GOOD_ACC) finishGps()
        }
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) { if (gpsWaiting) finishGps() }
        @Deprecated("régi API")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    private val gpsTimeout = Runnable { if (gpsWaiting) finishGps() }

    override fun onBind(intent: Intent?): IBinder? = null

    /** Az értesítés újrarajzolása (pl. új esemény / friss időjárás). */
    fun refreshNotif() {
        handler.post { notifyState() }
    }

    private var btCallback: android.net.ConnectivityManager.NetworkCallback? = null
    private var flushCallback: android.net.ConnectivityManager.NetworkCallback? = null
    private var wifiJoinCallback: android.net.ConnectivityManager.NetworkCallback? = null
    private var lastWifiJoinSend = 0L

    /** Ha a küldés nem sikerült (alvó telefonnál a hálózat késve ébred), pár percen belül újrapróbálja. */
    private fun flushSoon(ms: Long) {
        handler.postDelayed({
            exec.execute {
                if (Track.queued(this) > 0) {
                    Track.flush(this)
                    try { getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification()) } catch (e: Exception) {}
                }
            }
        }, ms)
    }

    override fun onCreate() {
        super.onCreate()
        running = true
        instance = this
        if (BtAuto.enabled(this)) {
            try {
                val cb = BtAuto.liveCallback(this)
                getSystemService(android.net.ConnectivityManager::class.java).registerNetworkCallback(
                    android.net.NetworkRequest.Builder().addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI).build(), cb
                )
                btCallback = cb
            } catch (e: Exception) {
            }
        }
        lm = getSystemService(LocationManager::class.java)
        sensors = getSystemService(SensorManager::class.java)
        try {
            // Wi-Fi-re csatlakozáskor azonnali jel: így egy ismert helyen a csatlakozás elég az érkezéshez
            val wcb = object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastWifiJoinSend < 5 * 60_000L) return
                    lastWifiJoinSend = now
                    handler.postDelayed({ if (Track.enabled(this@TrackService)) due(force = true) }, 4_000L)
                }
            }
            getSystemService(android.net.ConnectivityManager::class.java).registerNetworkCallback(
                android.net.NetworkRequest.Builder().addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI).build(), wcb
            )
            wifiJoinCallback = wcb
        } catch (e: Exception) {
        }
        try {
            // amint újra van (nem tiltott) hálózat, a sorban álló pozíciók azonnal mennek
            val cb = object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) { flushSoon(3_000L) }
                override fun onBlockedStatusChanged(network: android.net.Network, blocked: Boolean) {
                    if (!blocked) flushSoon(1_000L)
                }
            }
            getSystemService(android.net.ConnectivityManager::class.java).registerDefaultNetworkCallback(cb)
            flushCallback = cb
        } catch (e: Exception) {
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!goForeground()) {
            stopSelf(); return START_NOT_STICKY
        }
        if (!Track.enabled(this)) {
            stopSelf(); return START_NOT_STICKY
        }
        requestNetworkUpdates()
        Track.scheduleWatchdog(this)
        try { getSystemService(NotificationManager::class.java).cancel(Info.NOTIF_ID) } catch (e: Exception) {}
        when (intent?.action) {
            ACTION_SEND_NOW -> due(force = true)
            else -> due(force = lastSendAt == 0L)
        }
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
        val info = try { Info.content(this) } catch (e: Exception) { null }
        if (info != null) {
            // a beállított tömör info (esemény / időjárás) – a helyküldésről nem ír semmit
            return Notification.Builder(this, CH)
                .setSmallIcon(Info.iconRes(this))
                .setContentTitle(info.first)
                .setContentText(info.second)
                .setOngoing(true)
                .setShowWhen(false)
                .setOnlyAlertOnce(true)
                .setContentIntent(Info.openAppIntent(this))
                .build()
        }
        val res = Track.lastResult(this)
        val next = Track.nextMs(this) / 1000
        val koz = if (next >= 60) "${next / 60} percenként" else "${next} mp múlva"
        return Notification.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_location)
            .setContentTitle(if (stationary) "Pozíciókövetés: áll, mozgásra vár" else "Pozíciókövetés aktív ($koz)")
            .setContentText(if (res.isBlank()) "Még nem volt küldés" else res)
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setContentIntent(pi)
            .build()
    }

    private fun notifyState() {
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification())
        } catch (e: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun requestNetworkUpdates() {
        if (stationary) return
        val m = lm ?: return
        if (!Track.hasLocation(this)) return
        val minTime = (Track.nextMs(this) / 2).coerceIn(30_000L, 600_000L)
        if (minTime == currentMinTime) return
        currentMinTime = minTime
        try {
            m.removeUpdates(netListener)
        } catch (e: Exception) {
        }
        // "fused" (Android 12+): Wi-Fi + cella + GPS okosan kombinálva, épületben is ad helyet
        var ok = false
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                if (m.allProviders.contains(LocationManager.FUSED_PROVIDER)) {
                    m.requestLocationUpdates(LocationManager.FUSED_PROVIDER, minTime, 0f, netListener, Looper.getMainLooper())
                    ok = true
                }
            } catch (e: Exception) {
            }
        }
        try {
            if (m.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                m.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, minTime, 0f, netListener, Looper.getMainLooper())
                ok = true
            }
        } catch (e: Exception) {
        }
        networkOk = ok
        try {
            // passzív: más appok (pl. térkép) által kért helyeket is felhasználjuk, ingyen
            m.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, 30_000L, 0f, netListener, Looper.getMainLooper())
        } catch (e: Exception) {
        }
    }

    private fun onFix(l: Location) {
        val b = best
        val now = System.currentTimeMillis()
        val bStale = b == null || now - b.time > 5 * 60_000L
        if (bStale || l.accuracy <= b!!.accuracy || l.time - b.time > 60_000L) best = l
    }

    /** Esedékes-e a küldés; ha igen, pontos-e a hely, kell-e GPS. */
    private fun due(force: Boolean) {
        WifiScan.trigger(this)   // friss Wi-Fi lista a helyfelismeréshez (a rendszer korlátozza, ingyen)
        val now = SystemClock.elapsedRealtime()
        val urgent = Track.nextMs(this) < 60_000L   // a szerver azonnali helyet kért (!GPS <név>)
        if (stationary && !force && !urgent) {
            // áll a telefon: nem mérünk, csak életjelet küldünk az utolsó helyről
            val since = now - lastRealSendAt
            val hb = Track.heartbeatMs(this)
            if (since >= hb - 15_000L) {
                val l = lastSentLoc ?: Track.lastKnown(this)
                if (l != null) {
                    // pár másodperc a Wi-Fi keresésnek, hogy friss lista menjen az életjellel
                    acquireWake(15_000L)
                    lastSendAt = now
                    handler.postDelayed({ send(l) }, 5_000L)
                    return
                }
            } else {
                Track.scheduleTick(this, hb - since)
                return
            }
        }
        val interval = Track.nextMs(this)
        if (!force && !urgent && lastSendAt != 0L && now - lastSendAt < interval - 15_000L) {
            Track.scheduleTick(this, interval - (now - lastSendAt))
            return
        }
        if (gpsWaiting) return
        pendingForce = force || urgent
        val b = best ?: Track.lastKnown(this)
        val fresh = b != null && System.currentTimeMillis() - b.time < 3 * 60_000L
        if (fresh && b!!.accuracy <= GOOD_ACC) {
            deliver(b)
        } else {
            startGps()
        }
    }

    /** Sugár-szűrő: csak elmozdulásnál (vagy életjelként) küld; két álló mérés után mozgásra vár. */
    private fun deliver(l: Location) {
        val now = SystemClock.elapsedRealtime()
        val last = lastSentLoc
        val radius = maxOf(Track.minDist(this).toFloat(), minOf(l.accuracy, 300f))
        val moved = last == null || l.distanceTo(last) > radius
        val heartbeatDue = now - lastRealSendAt >= Track.heartbeatMs(this) - 15_000L
        if (!pendingForce && !moved && !heartbeatDue) {
            lastSendAt = now
            stillCount++
            if (stillCount >= 2 && Track.motion(this)) enterStationary()
            Track.scheduleTick(this, if (stationary) Track.heartbeatMs(this) - (now - lastRealSendAt) else Track.nextMs(this))
            return
        }
        if (moved) stillCount = 0
        send(l)
    }

    private fun enterStationary() {
        if (stationary) return
        val sm = sensors ?: return
        val sensor = sm.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION) ?: return   // nincs ilyen érzékelő: marad a sugár-szűrő
        try {
            if (!sm.requestTriggerSensor(motionTrigger, sensor)) return
        } catch (e: Exception) {
            return
        }
        stationary = true
        currentMinTime = 0L
        try {
            lm?.removeUpdates(netListener)
        } catch (e: Exception) {
        }
        notifyState()
    }

    @SuppressLint("MissingPermission")
    private fun startGps() {
        val m = lm ?: return
        try {
            if (!m.isProviderEnabled(LocationManager.GPS_PROVIDER) && !networkOk) {
                finishGps(); return
            }
            gpsWaiting = true
            acquireWake(70_000L)
            m.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, gpsListener, Looper.getMainLooper())
            // közben azonnali hálózati/fused helyet is kérünk (épületben ez szokott sikerülni)
            for (p in listOf("fused", LocationManager.NETWORK_PROVIDER)) {
                try {
                    if (m.allProviders.contains(p) && (p == "fused" || m.isProviderEnabled(p)))
                        m.requestLocationUpdates(p, 1000L, 0f, gpsListener, Looper.getMainLooper())
                } catch (e: Exception) {
                }
            }
            handler.postDelayed(gpsTimeout, GPS_TIMEOUT)
        } catch (e: Exception) {
            finishGps()
        }
    }

    private fun finishGps() {
        gpsWaiting = false
        handler.removeCallbacks(gpsTimeout)
        try {
            lm?.removeUpdates(gpsListener)
        } catch (e: Exception) {
        }
        val l = best ?: Track.lastKnown(this)
        if (l != null) deliver(l) else Track.scheduleTick(this, 60_000L)
    }

    private var wl: PowerManager.WakeLock? = null

    private fun acquireWake(ms: Long) {
        try {
            val w = wl ?: getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "naptar:track").also { it.setReferenceCounted(false); wl = it }
            w.acquire(ms)
        } catch (e: Exception) {
        }
    }

    private fun send(l: Location) {
        lastSendAt = SystemClock.elapsedRealtime()
        lastRealSendAt = lastSendAt
        lastSentLoc = l
        pendingForce = false
        val fx = Fix.of(this, l)
        acquireWake(60_000L)
        exec.execute {
            try {
                Track.enqueue(this, fx)
                Track.flush(this)
                if (Track.queued(this) > 0) {
                    // nem ment el: ébren tartva 30 mp, 1,5 és 3 perc múlva újra
                    acquireWake(200_000L)
                    flushSoon(30_000L); flushSoon(90_000L); flushSoon(180_000L)
                }
                getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification())
            } finally {
                handler.post {
                    // a szerver válasza alapján: következő ébresztés + a hálózati hely ritmusa
                    Track.scheduleTick(this, if (stationary) Track.heartbeatMs(this) else Track.nextMs(this))
                    requestNetworkUpdates()
                }
                try { wl?.release() } catch (e: Exception) {}
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        Track.scheduleWatchdog(this, 5_000L)
    }

    override fun onDestroy() {
        running = false
        instance = null
        btCallback?.let { try { getSystemService(android.net.ConnectivityManager::class.java).unregisterNetworkCallback(it) } catch (e: Exception) {} }
        btCallback = null
        flushCallback?.let { try { getSystemService(android.net.ConnectivityManager::class.java).unregisterNetworkCallback(it) } catch (e: Exception) {} }
        flushCallback = null
        wifiJoinCallback?.let { try { getSystemService(android.net.ConnectivityManager::class.java).unregisterNetworkCallback(it) } catch (e: Exception) {} }
        wifiJoinCallback = null
        handler.removeCallbacksAndMessages(null)
        try {
            lm?.removeUpdates(netListener)
            lm?.removeUpdates(gpsListener)
        } catch (e: Exception) {
        }
        try { wl?.release() } catch (e: Exception) {}
        try { sensors?.cancelTriggerSensor(motionTrigger, sensors?.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)) } catch (e: Exception) {}
        if (Track.enabled(this)) Track.scheduleWatchdog(this, 60_000L)
        Info.updateAsync(this)
        super.onDestroy()
    }

    companion object {
        const val CH = "track"
        const val NOTIF_ID = 77
        const val ACTION_SEND_NOW = "hu.kardos.naptar.SEND_NOW"
        const val ACTION_TICK = "hu.kardos.naptar.TICK"
        private const val GOOD_ACC = 150f        // m: ennél pontosabb hálózati hely elég, nem kell GPS
        private const val GPS_TIMEOUT = 60_000L  // ms: ennyit vár friss helyre

        @Volatile
        var running = false

        @Volatile
        var instance: TrackService? = null
    }
}

/** Őrkutya és küldési ébresztő: újraindítja a szolgáltatást, ha a rendszer leállította. */
class TrackWatchdog : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (!Track.enabled(c)) return
        if (intent.action == ACTION_TICK && TrackService.running) {
            try {
                c.startForegroundService(Intent(c, TrackService::class.java).setAction(TrackService.ACTION_TICK))
            } catch (e: Exception) {
            }
            return
        }
        if (!TrackService.running) {
            Track.start(c)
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

    companion object {
        const val ACTION_TICK = "hu.kardos.naptar.WD_TICK"
    }
}

/** Indulás telefon-újraindítás / app-frissítés után. */
class TrackBoot : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (Track.enabled(c)) Track.start(c)
        CalendarChangeJob.schedule(c)
        Info.updateAsync(c)
        BtAuto.register(c)
    }
}


/** A környező Wi-Fi hálózatok (csatlakozás nélkül): a bot ezekből tanulja meg az ismert helyeket. */
object WifiScan {
    private fun clean(s: String?) = (s ?: "").removeSurrounding("\"").replace(Regex("[,|;\"\\\\]"), "_").take(32)

    /** A csatlakoztatott Wi-Fi BSSID-je (kisbetűs), vagy null. */
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun connected(c: Context): String? = try {
        val info = c.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java).connectionInfo
        val b = info?.bssid?.lowercase()
        if (b == null || b == "02:00:00:00:00:00" || b == "00:00:00:00:00:00" || info.networkId == -1) null else b
    } catch (e: Exception) {
        null
    }

    /**
     * A legerősebb 10 hálózat a 10 percnél frissebb keresésből: "bssid|dBm|név[|c],..."
     * A csatlakoztatott hálózat mindig benne van, "c" jelöléssel (ha csatlakozik, ott van).
     */
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun recent(c: Context): String = try {
        val wm = c.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
        val now = SystemClock.elapsedRealtime() * 1000L
        val conn = connected(c)
        val items = wm.scanResults
            .filter { now - it.timestamp < 10 * 60_000_000L && !it.BSSID.isNullOrBlank() }
            .sortedByDescending { it.level }
            .distinctBy { it.BSSID.lowercase() }
            .take(10)
            .map { it.BSSID.lowercase() + "|" + it.level + "|" + clean(it.SSID) + (if (it.BSSID.lowercase() == conn) "|c" else "") }
            .toMutableList()
        if (conn != null && items.none { it.startsWith("$conn|") }) {
            val info = wm.connectionInfo
            items.add(0, conn + "|" + info.rssi + "|" + clean(info.ssid) + "|c")
        }
        items.joinToString(",")
    } catch (e: Exception) {
        ""
    }

    fun trigger(c: Context) {
        try {
            @Suppress("DEPRECATION")
            c.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java).startScan()
        } catch (e: Exception) {
        }
    }
}
