package hu.kardos.naptar

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class TrackingActivity : Activity() {

    private val d by lazy { resources.displayMetrics.density }
    private fun dp(v: Int) = (v * d).toInt()

    private lateinit var onSwitch: Switch
    private lateinit var urlEdit: EditText
    private lateinit var devEdit: EditText
    private lateinit var tokenEdit: EditText
    private lateinit var fmtGroup: RadioGroup
    private lateinit var intSpinner: Spinner
    private lateinit var checklist: LinearLayout
    private lateinit var status: TextView
    private val intervals = intArrayOf(1, 2, 5, 10, 15, 30, 60)
    private val dists = intArrayOf(50, 100, 200, 500)
    private lateinit var distSpinner: Spinner
    private lateinit var motionSwitch: Switch

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Pozíciókövetés"
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(32))
        }

        onSwitch = Switch(this).apply {
            text = "Pozíció küldése"
            textSize = 19f
            isChecked = Track.enabled(this@TrackingActivity)
            setPadding(0, dp(8), 0, dp(8))
            setOnCheckedChangeListener { _, v -> if (v) turnOn() else turnOff() }
        }
        col.addView(onSwitch)

        status = TextView(this).apply {
            textSize = 14f
            setPadding(0, dp(4), 0, dp(8))
        }
        col.addView(status)

        col.addView(header("Szerver"))
        urlEdit = edit("pl. https://valami.hu/pozicio", Track.url(this), InputType.TYPE_TEXT_VARIATION_URI)
        col.addView(urlEdit)
        col.addView(small("Pl. https://valami.hu/pozicio (a jelenlét-bothoz JSON formátummal). Traccarhoz: http://szerver:5055."))

        col.addView(header("Formátum"))
        fmtGroup = RadioGroup(this)
        val fmts = listOf(
            "Traccar / OsmAnd (POST, paraméterek az URL-ben)",
            "JSON POST (lat, lon, acc, alt, speed, batt, time…)",
            "GET paraméterekkel (?id=…&lat=…&lon=…)"
        )
        for ((i, f) in fmts.withIndex()) {
            fmtGroup.addView(RadioButton(this).apply { text = f; id = 100 + i; textSize = 15f })
        }
        fmtGroup.check(100 + Track.format(this))
        col.addView(fmtGroup)

        col.addView(header("Eszközazonosító (a neved)"))
        devEdit = edit("", Track.deviceId(this), InputType.TYPE_CLASS_TEXT)
        col.addView(devEdit)
        col.addView(small("A jelenlét-botnak a nevedet írd ide (pl. Gábor). Traccarban ezzel az azonosítóval vedd fel az eszközt."))

        col.addView(header("Token (opcionális)"))
        tokenEdit = edit("Authorization: Bearer …", Track.token(this), InputType.TYPE_CLASS_TEXT)
        col.addView(tokenEdit)

        col.addView(header("Küldés gyakorisága (ha a szerver nem szabja meg)"))
        intSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@TrackingActivity, android.R.layout.simple_spinner_dropdown_item,
                intervals.map { if (it == 1) "percenként" else "$it percenként" }
            )
            setSelection(intervals.indexOf(Track.intervalMin(this@TrackingActivity)).coerceAtLeast(0))
        }
        col.addView(intSpinner)

        col.addView(header("Akkukímélés"))
        col.addView(small("Csak akkor küld, ha ennél többet mozdult (közben 20–30 percenként életjelet ad):"))
        distSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@TrackingActivity, android.R.layout.simple_spinner_dropdown_item, dists.map { "$it m" })
            setSelection(dists.indexOf(Track.minDist(this@TrackingActivity)).coerceAtLeast(0))
        }
        col.addView(distSpinner)
        motionSwitch = Switch(this).apply {
            text = "Mozgásérzékelés: álló helyzetben ne mérjen"
            textSize = 15f
            isChecked = Track.motion(this@TrackingActivity)
            setPadding(0, dp(10), 0, dp(10))
        }
        col.addView(motionSwitch)

        col.addView(Button(this).apply {
            text = "Mentés"
            setOnClickListener { saveForm(); Toast.makeText(this@TrackingActivity, "Mentve", Toast.LENGTH_SHORT).show() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })

        col.addView(Button(this).apply {
            text = "Teszt küldés most"
            setOnClickListener { testSend() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

        col.addView(header("Hogy a telefon ne állítsa le"))
        checklist = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(checklist)
        col.addView(small(
            "Xiaomin ezen felül: a Legutóbbi alkalmazások listájában húzd lefelé (vagy nyomd hosszan) a Naptár kártyáját, " +
                "és tedd rá a lakatot, így a takarítás sem zárja be."
        ))

        setContentView(ScrollView(this).apply { addView(col) })
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    // ---------- űrlap ----------

    private fun saveForm() {
        val fmt = (fmtGroup.checkedRadioButtonId - 100).coerceIn(0, 2)
        val interval = intervals[intSpinner.selectedItemPosition.coerceIn(0, intervals.size - 1)]
        Track.save(
            this, onSwitch.isChecked, urlEdit.text.toString(), fmt, interval,
            tokenEdit.text.toString(), devEdit.text.toString()
        )
        Track.saveMotion(
            this, dists[distSpinner.selectedItemPosition.coerceIn(0, dists.size - 1)], motionSwitch.isChecked
        )
        if (onSwitch.isChecked) Track.start(this)
        refresh()
    }

    private fun turnOn() {
        if (urlEdit.text.isBlank()) {
            Toast.makeText(this, "Előbb add meg a szerver címét.", Toast.LENGTH_LONG).show()
            onSwitch.isChecked = false
            return
        }
        if (!Track.hasLocation(this)) {
            askLocation()
            onSwitch.isChecked = false
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 12)
        }
        saveForm()
    }

    private fun turnOff() {
        saveForm()
        Track.stop(this)
        refresh()
    }

    private fun testSend() {
        saveForm()
        if (!Track.hasLocation(this)) {
            askLocation(); return
        }
        status.text = "Küldés…"
        Thread {
            val l = Track.lastKnown(this)
            val res = if (l == null) false to "nincs még ismert pozíció (kapcsold be a helymeghatározást)"
            else Track.send(this, Fix.of(this, l))
            runOnUiThread {
                AlertDialog.Builder(this)
                    .setTitle(if (res.first) "Sikeres küldés ✓" else "Sikertelen ✗")
                    .setMessage(res.second + if (l != null) "\n\n${l.latitude}, ${l.longitude} (±${l.accuracy.toInt()} m)" else "")
                    .setPositiveButton("OK", null).show()
                refresh()
            }
        }.start()
    }

    // ---------- engedélyek / ellenőrzőlista ----------

    private fun askLocation() {
        requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 10)
    }

    private fun askBackground() {
        if (Build.VERSION.SDK_INT < 29) return
        AlertDialog.Builder(this)
            .setTitle("Hely a háttérben")
            .setMessage("A következő képernyőn válaszd a „Mindig engedélyez” lehetőséget, különben a telefon zárolt állapotban nem adja ki a pozíciót.")
            .setPositiveButton("Tovább") { _, _ ->
                requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 11)
            }
            .setNegativeButton("Mégse", null).show()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 10 && Track.hasLocation(this) && !Track.hasBackground(this)) askBackground()
        refresh()
    }

    private fun openBatterySettings() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            openAppDetails()
        }
    }

    private fun openAutostart() {
        val tries = listOf(
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            ComponentName("com.miui.securitycenter", "com.miui.powercenter.PowerSettings")
        )
        for (cn in tries) {
            try {
                startActivity(Intent().setComponent(cn)); return
            } catch (e: Exception) {
            }
        }
        openAppDetails()
    }

    private fun openAppDetails() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
        }
    }

    private fun refresh() {
        val running = TrackService.running
        val last = Track.lastResult(this)
        val q = Track.queued(this)
        status.text = (if (Track.enabled(this)) (if (running) "● Fut" else "○ Bekapcsolva, de most nem fut (az őrkutya újraindítja)") else "Kikapcsolva") +
            (if (last.isNotBlank()) "\nUtolsó: $last" else "") +
            (if (q > 0) "\nKüldésre vár: $q pozíció" else "") +
            (if (Track.serverNext(this) > 0) "\nA szerver kérése: ${Track.serverNext(this)} mp-enként" else "")

        checklist.removeAllViews()
        checkRow("Helyengedély", Track.hasLocation(this)) { askLocation() }
        if (Build.VERSION.SDK_INT >= 29) checkRow("Hely „Mindig engedélyez”", Track.hasBackground(this)) {
            if (!Track.hasLocation(this)) askLocation() else askBackground()
        }
        if (Build.VERSION.SDK_INT >= 33) checkRow(
            "Értesítések (a futás jelzéséhez)",
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        ) { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 12) }
        checkRow("Hálózati hely (Google helymeghatározás pontossága) – épületben is friss hely", Track.networkLocation(this)) {
            try {
                startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            } catch (e: Exception) {
                openAppDetails()
            }
        }
        checkRow("Akkumulátor-optimalizálás kikapcsolva", Track.batteryExempt(this)) { openBatterySettings() }
        if (Build.VERSION.SDK_INT >= 31) checkRow("Pontos ébresztés (időben küldjön alvó telefonról is)", Track.canExact(this)) {
            try {
                startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
            } catch (e: Exception) {
                openAppDetails()
            }
        }
        checkRow("Xiaomi: automatikus indítás engedélyezése", null) { openAutostart() }
        checkRow("Xiaomi: Akkumulátorkímélő → „Nincs korlátozás”", null) { openAppDetails() }
    }

    /** ok: true = pipa, false = hiányzik, null = nem ellenőrizhető (kézi lépés). */
    private fun checkRow(text: String, ok: Boolean?, action: () -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        row.addView(TextView(this).apply {
            this.text = when (ok) { true -> "✅"; false -> "❌"; null -> "➡️" }
            textSize = 18f
            setPadding(0, 0, dp(10), 0)
        })
        row.addView(TextView(this).apply {
            this.text = text
            textSize = 15f
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (ok != true) {
            row.addView(Button(this).apply {
                this.text = "Beállítás"
                setOnClickListener { action() }
            })
        }
        checklist.addView(row)
    }

    // ---------- építőkockák ----------

    private fun header(t: String) = TextView(this).apply {
        text = t
        textSize = 16f
        setTextColor(0xFF8AB4F8.toInt())
        setPadding(0, dp(18), 0, dp(4))
    }

    private fun small(t: String) = TextView(this).apply {
        text = t
        textSize = 13f
        setTextColor(0xFF999999.toInt())
    }

    private fun edit(hintText: String, value: String, type: Int) = EditText(this).apply {
        hint = hintText
        setText(value)
        inputType = InputType.TYPE_CLASS_TEXT or type
        textSize = 16f
        isSingleLine = true
    }

    @Suppress("unused")
    private fun spacer() = View(this)
}
