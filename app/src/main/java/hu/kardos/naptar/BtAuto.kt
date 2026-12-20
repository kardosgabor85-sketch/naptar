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
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings

/**
 * Bluetooth-automatika: kijelölt Wi-Fi-re csatlakozáskor kikapcsolja a Bluetooth-t,
 * a Wi-Fi elhagyásakor (ha nincs repülő mód) visszakapcsolja – de csak ha ő kapcsolta ki.
 * Ha otthon kézzel bekapcsolod, nem nyúl hozzá a következő hazaérkezésig.
 * (Az Android 13+ csak a régebbi célverziójú appoknak engedi a csendes kapcsolást: targetSdk 32.)
 */
object BtAuto {
    private fun sp(c: Context) = c.getSharedPreferences("btauto", Context.MODE_PRIVATE)

    fun enabled(c: Context) = sp(c).getBoolean("on", false)
    fun ssids(c: Context): List<String> =
        (sp(c).getString("ssids", "") ?: "").split("\n").map { it.trim() }.filter { it.isNotEmpty() }

    fun save(c: Context, on: Boolean, ssids: List<String>) {
        sp(c).edit().putBoolean("on", on).putString("ssids", ssids.joinToString("\n")).apply()
        if (on) register(c) else unregister(c)
    }

    fun lastAction(c: Context) = sp(c).getString("last", "") ?: ""
    private fun note(c: Context, msg: String) {
        val t = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("MM.dd. HH:mm"))
        sp(c).edit().putString("last", "$t  $msg").apply()
    }

    fun hasBtPermission(c: Context) = Build.VERSION.SDK_INT < 31 ||
        c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    /** Az aktuális Wi-Fi neve idézőjelek nélkül, vagy null (helyengedély és bekapcsolt helymeghatározás kell). */
    @Suppress("DEPRECATION")
    fun currentSsid(c: Context): String? {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        var onWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        if (!onWifi) {
            // az aktív hálózat lehet mobilnet is, miközben a Wi-Fi is csatlakozva van
            onWifi = cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
        }
        if (!onWifi) return null
        val wm = c.applicationContext.getSystemService(WifiManager::class.java)
        val s = wm.connectionInfo?.ssid ?: return null
        val clean = s.trim('"')
        return if (clean.isBlank() || clean == "<unknown ssid>") "" else clean
    }

    private fun airplane(c: Context) = Settings.Global.getInt(c.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0

    @SuppressLint("MissingPermission")
    private fun btOn(c: Context): Boolean? = try {
        c.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled
    } catch (e: Exception) {
        null
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private fun setBt(c: Context, on: Boolean): Boolean = try {
        val a = c.getSystemService(BluetoothManager::class.java)?.adapter
        if (a == null) false else if (on) a.enable() else a.disable()
    } catch (e: Exception) {
        false
    }

    /** Hálózatváltáskor: döntés a Wi-Fi alapján. */
    fun check(c: Context, delayedLeave: Boolean = false) {
        if (!enabled(c)) return
        val list = ssids(c)
        val ssid = currentSsid(c)
        if (ssid == "") return   // Wi-Fi-n van, de a név nem olvasható (helymeghatározás ki?): nem döntünk
        val onListed = ssid != null && list.any { it.equals(ssid, ignoreCase = true) }
        val p = sp(c)
        val wasOnListed = p.getBoolean("onListed", false)

        if (onListed && !wasOnListed) {
            // megérkezés a kijelölt Wi-Fi-re
            p.edit().putBoolean("onListed", true).putBoolean("pendingLeave", false).apply()
            cancelLeave(c)
            if (btOn(c) == true) {
                if (setBt(c, false)) {
                    p.edit().putBoolean("offByApp", true).apply()
                    note(c, "Bluetooth KI ($ssid)")
                } else note(c, "Bluetooth kikapcsolás nem sikerült")
            } else {
                p.edit().putBoolean("offByApp", false).apply()
            }
        } else if (!onListed && wasOnListed) {
            if (!delayedLeave) {
                // a Wi-Fi gyakran csak egy pillanatra szakad meg: 90 mp múlva nézzük meg újra
                scheduleLeave(c)
                return
            }
            p.edit().putBoolean("onListed", false).apply()
            if (p.getBoolean("offByApp", false)) {
                p.edit().putBoolean("offByApp", false).apply()
                if (airplane(c)) {
                    note(c, "Wi-Fi elhagyva, repülő mód: Bluetooth marad kikapcsolva")
                } else if (btOn(c) == false) {
                    if (setBt(c, true)) note(c, "Bluetooth BE (elhagytad a Wi-Fi-t)")
                    else note(c, "Bluetooth bekapcsolás nem sikerült")
                }
            }
        } else if (onListed) {
            cancelLeave(c)   // közben visszacsatlakozott
        }
    }

    // ---------- figyelés: hálózati visszahívás PendingIntenttel (az app futása nélkül is) ----------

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
        }
    }

    fun unregister(c: Context) {
        try {
            c.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(netIntent(c))
        } catch (e: Exception) {
        }
        cancelLeave(c)
    }

    private fun leaveIntent(c: Context) = PendingIntent.getBroadcast(
        c, 4731, Intent(c, BtAutoReceiver::class.java).setAction(BtAutoReceiver.ACTION_LEAVE),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun scheduleLeave(c: Context) {
        if (sp(c).getBoolean("pendingLeave", false)) return
        sp(c).edit().putBoolean("pendingLeave", true).apply()
        val am = c.getSystemService(AlarmManager::class.java)
        val at = System.currentTimeMillis() + 90_000L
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
        check(c, delayedLeave = true)
    }
}

class BtAutoReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        val app = c.applicationContext
        when (intent.action) {
            ACTION_LEAVE -> BtAuto.onLeaveAlarm(app)
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                BtAuto.register(app); BtAuto.check(app)
            }
            else -> BtAuto.check(app)
        }
    }

    companion object {
        const val ACTION_NET = "hu.kardos.naptar.BT_NET"
        const val ACTION_LEAVE = "hu.kardos.naptar.BT_LEAVE"
    }
}
