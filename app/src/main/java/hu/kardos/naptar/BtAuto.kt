package hu.kardos.naptar

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Bluetooth-automatika: kijelölt Wi-Fi-re csatlakozáskor kikapcsolja a Bluetooth-t,
 * a Wi-Fi elhagyásakor (ha nincs repülő mód) visszakapcsolja – de csak ha ő kapcsolta ki.
 * Ha otthon kézzel bekapcsolod, nem nyúl hozzá a következő hazaérkezésig.
 *
 * Felismerés: a Wi-Fi neve (előtérben), vagy – mert háttérből az Android sokszor nem adja ki
 * a nevet – a hálózat átjárójának címe, amit a „Jelenlegi Wi-Fi hozzáadása” gomb eltárol.
 * Figyelés: hálózati visszahívás (az app futása nélkül), a helyküldés szolgáltatásában élő
 * figyelés, és 10 percenkénti ellenőrzés – így a lecsatlakozást is észreveszi.
 * (Az Android 13+ csak a régebbi célverziójú appoknak engedi a csendes kapcsolást: targetSdk 32.)
 */
object BtAuto {
    private fun sp(c: Context) = c.getSharedPreferences("btauto", Context.MODE_PRIVATE)

    fun enabled(c: Context) = sp(c).getBoolean("on", false)
    fun ssids(c: Context): List<String> =
        (sp(c).getString("ssids", "") ?: "").split("\n").map { it.trim() }.filter { it.isNotEmpty() }

    /** Eltárolt átjárók (Wi-Fi név nélküli felismeréshez). */
    private fun gateways(c: Context): Set<String> = sp(c).getStringSet("gws", emptySet()) ?: emptySet()

    /** Mennyi idő után számít a Wi-Fi elhagyása (mp; 0 = azonnal). */
    fun leaveDelay(c: Context) = sp(c).getInt("leaveDelay", 30)
    /** true: elhagyáskor mindig bekapcsol (akkor is, ha kézzel kapcsoltad ki). false: csak ha ő kapcsolta ki. */
    fun alwaysOn(c: Context) = sp(c).getBoolean("alwaysOn", true)

    fun saveOptions(c: Context, delay: Int, always: Boolean) {
        sp(c).edit().putInt("leaveDelay", delay).putBoolean("alwaysOn", always).apply()
    }

    fun save(c: Context, on: Boolean, ssids: List<String>) {
        val wasOn = enabled(c)
        sp(c).edit().putBoolean("on", on).putString("ssids", ssids.joinToString("\n")).apply()
        // bekapcsoláskor nem kell "teljes kör": a mostani Wi-Fi-t érkezésnek vesszük
        if (on && !wasOn) sp(c).edit().putBoolean("onListed", false).apply()
        if (on) {
            register(c)
            val app = c.applicationContext
            Thread { check(app, reason = "beállítás") }.start()
        } else unregister(c)
    }

    fun saveSsids(c: Context, ssids: List<String>) {
        sp(c).edit().putString("ssids", ssids.joinToString("\n")).apply()
    }

    /** A „Jelenlegi Wi-Fi hozzáadása” gomb: név + átjáró eltárolása. Visszaadja a nevet vagy null-t. */
    fun addCurrent(c: Context): String? {
        val w = wifiState(c)
        if (w.gateway != null) sp(c).edit().putStringSet("gws", gateways(c) + w.gateway).apply()
        val name = w.ssid?.takeIf { it.isNotEmpty() }
        if (name != null && ssids(c).none { it.equals(name, true) }) {
            sp(c).edit().putString("ssids", (ssids(c) + name).joinToString("\n")).apply()
        }
        log(c, "Hozzáadva: ${name ?: "(név nem olvasható)"} · átjáró ${w.gateway ?: "?"}")
        return name
    }

    // ---------- napló ----------

    fun log(c: Context, msg: String) {
        val t = LocalDateTime.now().format(DateTimeFormatter.ofPattern("MM.dd. HH:mm:ss"))
        val old = (sp(c).getString("log", "") ?: "").split("\n").filter { it.isNotBlank() }
        sp(c).edit().putString("log", (listOf("$t  $msg") + old).take(20).joinToString("\n")).apply()
    }

    fun logText(c: Context) = sp(c).getString("log", "") ?: ""
    fun lastAction(c: Context) = logText(c).lineSequence().firstOrNull() ?: ""

    // ---------- állapot ----------

    fun hasBtPermission(c: Context) = Build.VERSION.SDK_INT < 31 ||
        c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    data class WifiState(val onWifi: Boolean, val ssid: String?, val gateway: String?)

    @Suppress("DEPRECATION")
    fun wifiState(c: Context): WifiState {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        var wifiNet: Network? = null
        for (n in cm.allNetworks) {
            if (cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) { wifiNet = n; break }
        }
        if (wifiNet == null) return WifiState(false, null, null)
        val gw = try {
            cm.getLinkProperties(wifiNet)?.routes?.firstOrNull { it.isDefaultRoute && it.gateway != null }?.gateway?.hostAddress
        } catch (e: Exception) { null }
        val raw = try { c.applicationContext.getSystemService(WifiManager::class.java).connectionInfo?.ssid } catch (e: Exception) { null }
        val clean = raw?.trim('"')
        val ssid = if (clean.isNullOrBlank() || clean == "<unknown ssid>") "" else clean
        return WifiState(true, ssid, gw)
    }

    /** A beállítások képernyőnek: a név, "" ha nem olvasható, null ha nincs Wi-Fi. */
    fun currentSsid(c: Context): String? = wifiState(c).let { if (!it.onWifi) null else it.ssid }

    private fun airplane(c: Context) = Settings.Global.getInt(c.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0

    @SuppressLint("MissingPermission")
    fun btOn(c: Context): Boolean? = try {
        c.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled
    } catch (e: Exception) {
        null
    }

    /** Kapcsolás; a valódi eredményt 3 mp-ig ellenőrzi (a rendszer csendben is megtagadhatja). Háttérszálról! */
    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    fun setBt(c: Context, on: Boolean): String {
        if (!hasBtPermission(c)) return "nincs „Közeli eszközök” engedély"
        val a = try { c.getSystemService(BluetoothManager::class.java)?.adapter } catch (e: Exception) { null }
            ?: return "nincs Bluetooth-adapter"
        val accepted = try {
            if (on) a.enable() else a.disable()
        } catch (e: SecurityException) {
            return "a rendszer megtagadta (${e.message?.take(60)})"
        } catch (e: Exception) {
            return "hiba: ${e.message?.take(60)}"
        }
        if (!accepted) return "a rendszer elutasította (Xiaomi: engedélyezd az appnak a Bluetooth kapcsolását)"
        for (i in 0 until 6) {
            Thread.sleep(500)
            if (a.isEnabled == on) return "OK"
        }
        return "elfogadta, de nem kapcsolt (lehet, hogy rákérdezett a telefonon)"
    }

    /** Döntés a Wi-Fi alapján. Háttérszálról hívandó (setBt vár). */
    @Synchronized
    fun check(c: Context, delayedLeave: Boolean = false, reason: String = "") {
        if (!enabled(c)) return
        val w = wifiState(c)
        val list = ssids(c)
        val byName = !w.ssid.isNullOrEmpty() && list.any { it.equals(w.ssid, ignoreCase = true) }
        val byGw = w.onWifi && w.ssid.isNullOrEmpty() && w.gateway != null && w.gateway in gateways(c)
        if (w.onWifi && w.ssid == "" && !byGw) {
            log(c, "[$reason] Wi-Fi-n vagy, de a neve nem olvasható és az átjáró (${w.gateway}) ismeretlen – nem döntök")
            return
        }
        // ha név alapján felismerte, az átjárót is megjegyzi a későbbi háttérbeli felismeréshez
        if (byName && w.gateway != null && w.gateway !in gateways(c)) {
            sp(c).edit().putStringSet("gws", gateways(c) + w.gateway).apply()
        }
        val onListed = byName || byGw
        val p = sp(c)
        val wasOnListed = p.getBoolean("onListed", false)
        val label = w.ssid?.takeIf { it.isNotEmpty() } ?: "átjáró ${w.gateway}"

        if (onListed && !wasOnListed) {
            p.edit().putBoolean("onListed", true).apply()
            cancelLeave(c)
            when (btOn(c)) {
                true -> {
                    val r = setBt(c, false)
                    if (r == "OK") {
                        p.edit().putBoolean("offByApp", true).apply()
                        log(c, "[$reason] Megérkeztél ($label): Bluetooth KI")
                    } else log(c, "[$reason] Megérkeztél ($label): kikapcsolás NEM sikerült – $r")
                }
                false -> {
                    p.edit().putBoolean("offByApp", false).apply()
                    log(c, "[$reason] Megérkeztél ($label): a Bluetooth már ki volt kapcsolva")
                }
                null -> log(c, "[$reason] Megérkeztél ($label): a Bluetooth állapota nem olvasható")
            }
        } else if (!onListed && wasOnListed) {
            val delay = leaveDelay(c)
            if (!delayedLeave && delay > 0) {
                log(c, "[$reason] Lecsatlakoztál a Wi-Fi-ről – $delay mp múlva ellenőrzöm")
                scheduleLeave(c)
                return
            }
            p.edit().putBoolean("onListed", false).apply()
            if (!alwaysOn(c) && !p.getBoolean("offByApp", false)) {
                log(c, "Elmentél: a Bluetooth-t nem én kapcsoltam ki, nem nyúlok hozzá")
                return
            }
            p.edit().putBoolean("offByApp", false).apply()
            when {
                airplane(c) -> log(c, "Elmentél, de repülő mód van: Bluetooth marad kikapcsolva")
                btOn(c) == true -> log(c, "Elmentél: a Bluetooth már be van kapcsolva")
                else -> {
                    val r = setBt(c, true)
                    log(c, if (r == "OK") "Elmentél: Bluetooth BE" else "Elmentél: bekapcsolás NEM sikerült – $r")
                }
            }
        } else if (onListed) {
            cancelLeave(c)
        }
    }

    // ---------- figyelés ----------

    private fun netIntent(c: Context): PendingIntent {
        val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(
            c, 4730, Intent(c, BtAutoReceiver::class.java).setAction(BtAutoReceiver.ACTION_NET),
            PendingIntent.FLAG_UPDATE_CURRENT or mutable
        )
    }

    fun register(c: Context) {
        if (!enabled(c)) return
        try {
            val cm = c.getSystemService(ConnectivityManager::class.java)
            try { cm.unregisterNetworkCallback(netIntent(c)) } catch (e: Exception) {}
            cm.registerNetworkCallback(
                NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),
                netIntent(c)
            )
        } catch (e: Exception) {
            log(c, "Hálózatfigyelés indítása nem sikerült: ${e.message?.take(60)}")
        }
        schedulePoll(c)
    }

    fun unregister(c: Context) {
        try {
            c.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(netIntent(c))
        } catch (e: Exception) {
        }
        cancelLeave(c)
        try { c.getSystemService(AlarmManager::class.java).cancel(pollIntent(c)) } catch (e: Exception) {}
    }

    /** Élő figyelés (a helyküldés szolgáltatása tartja életben): azonnal látja a lecsatlakozást is. */
    fun liveCallback(c: Context): ConnectivityManager.NetworkCallback {
        val app = c.applicationContext
        return object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                Thread { Thread.sleep(3000); check(app, reason = "Wi-Fi fel") }.start()
            }
            override fun onLost(network: Network) {
                Thread { Thread.sleep(2000); check(app, reason = "Wi-Fi le") }.start()
            }
        }
    }

    private fun leaveIntent(c: Context) = PendingIntent.getBroadcast(
        c, 4731, Intent(c, BtAutoReceiver::class.java).setAction(BtAutoReceiver.ACTION_LEAVE),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun pollIntent(c: Context) = PendingIntent.getBroadcast(
        c, 4732, Intent(c, BtAutoReceiver::class.java).setAction(BtAutoReceiver.ACTION_POLL),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    /** 10 percenkénti biztonsági ellenőrzés (akkor is, ha a rendszer nem szólt a változásról). */
    fun schedulePoll(c: Context) {
        if (!enabled(c)) return
        try {
            c.getSystemService(AlarmManager::class.java)
                .setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 10 * 60_000L, pollIntent(c))
        } catch (e: Exception) {
        }
    }

    private fun scheduleLeave(c: Context) {
        if (sp(c).getBoolean("pendingLeave", false)) return
        sp(c).edit().putBoolean("pendingLeave", true).apply()
        val am = c.getSystemService(AlarmManager::class.java)
        val at = System.currentTimeMillis() + leaveDelay(c) * 1000L
        try {
            if (Track.canExact(c)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, leaveIntent(c))
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, leaveIntent(c))
        } catch (e: Exception) {
        }
    }

    private fun cancelLeave(c: Context) {
        sp(c).edit().putBoolean("pendingLeave", false).apply()
        try { c.getSystemService(AlarmManager::class.java).cancel(leaveIntent(c)) } catch (e: Exception) {}
    }

    fun onLeaveAlarm(c: Context) {
        sp(c).edit().putBoolean("pendingLeave", false).apply()
        check(c, delayedLeave = true, reason = "${leaveDelay(c)} mp után")
    }
}

class BtAutoReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        val app = c.applicationContext
        val pr = goAsync()
        Thread {
            try {
                when (intent.action) {
                    ACTION_LEAVE -> BtAuto.onLeaveAlarm(app)
                    ACTION_POLL -> {
                        BtAuto.check(app, reason = "időszakos")
                        BtAuto.schedulePoll(app)
                    }
                    else -> {
                        Thread.sleep(3000)
                        BtAuto.check(app, reason = "hálózatváltás")
                    }
                }
            } catch (e: Exception) {
            } finally {
                pr.finish()
            }
        }.start()
    }

    companion object {
        const val ACTION_NET = "hu.kardos.naptar.BT_NET"
        const val ACTION_LEAVE = "hu.kardos.naptar.BT_LEAVE"
        const val ACTION_POLL = "hu.kardos.naptar.BT_POLL"
    }
}
