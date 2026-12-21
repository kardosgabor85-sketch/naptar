package hu.kardos.naptar

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

class SettingsActivity : Activity() {

    private var st = WidgetStyle()
    private var startHour = 8
    private var endHour = 22
    private var bgAlpha = 0
    private lateinit var preview: ImageView
    private lateinit var previewBox: LinearLayout
    private var previewEvents: List<Ev> = emptyList()
    private val weekStart: LocalDate = LocalDate.now().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    private val d by lazy { resources.displayMetrics.density }
    private fun dp(v: Int) = (v * d).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        st = WidgetStyle.load(this)
        startHour = Prefs.startHour(this)
        endHour = Prefs.endHour(this)
        bgAlpha = Prefs.bgAlpha(this)
        previewEvents = CalendarRepo.events(this, weekStart, weekStart.plusDays(7))

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // élő előnézet (fixen felül)
        previewBox = LinearLayout(this).apply {
            setBackgroundColor(0xFF0E1A2E.toInt())
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        preview = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_XY }
        previewBox.addView(preview, LinearLayout.LayoutParams(-1, dp(250)))
        // fülek: Widget | Naptár | Értesítés | Automatika
        fun newTab() = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), dp(24))
        }
        val tWidget = newTab()
        val tCal = newTab()
        val tNotif = newTab()
        val tAuto = newTab()
        val tabs = listOf("Widget" to tWidget, "Naptár" to tCal, "Értesítés" to tNotif, "Automatika" to tAuto)
        val tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xFF1E1E1E.toInt())
        }
        root.addView(tabBar, LinearLayout.LayoutParams(-1, dp(48)))
        root.addView(previewBox)
        val holder = ScrollView(this)
        root.addView(holder, LinearLayout.LayoutParams(-1, 0, 1f))
        var col = tWidget

        // --- órák
        col.addView(header("Megjelenített órák"))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val sp = NumberPicker(this).apply {
            minValue = 0; maxValue = 23; value = startHour
            setFormatter { String.format("%02d:00", it) }
        }
        val ep = NumberPicker(this).apply {
            minValue = 1; maxValue = 24; value = endHour
            setFormatter { String.format("%02d:00", it) }
        }
        sp.setOnValueChangedListener { _, _, v ->
            startHour = v
            if (endHour <= v) { endHour = v + 1; ep.value = endHour }
            changed()
        }
        ep.setOnValueChangedListener { _, _, v ->
            endHour = v
            if (v <= startHour) { startHour = v - 1; sp.value = startHour }
            changed()
        }
        row.addView(TextView(this).apply { text = "kezdete  " })
        row.addView(sp)
        row.addView(TextView(this).apply { text = "    vége  " })
        row.addView(ep)
        col.addView(row)

        // --- betűk
        col.addView(header("Betűméret"))
        col.addView(slider("Események", 8f, 16f, st.eventSize) { v -> st = st.copy(eventSize = v) })
        col.addView(slider("Napok (fejléc)", 8f, 16f, st.headerSize) { v -> st = st.copy(headerSize = v) })
        col.addView(slider("Órák", 7f, 14f, st.hourSize) { v -> st = st.copy(hourSize = v) })

        // --- rács
        col.addView(header("Rács"))
        col.addView(percent("Rácsvonalak erőssége", st.grid, 60) { st = st.copy(grid = it) })
        col.addView(switch("Vízszintes vonalak (órák)", st.hLines) { st = st.copy(hLines = it) })
        col.addView(switch("Függőleges vonalak (napok)", st.vLines) { st = st.copy(vLines = it) })
        col.addView(switch("Lekerekített eseményblokkok", st.rounded) { st = st.copy(rounded = it) })

        // --- árnyalatok
        col.addView(header("Árnyalatok"))
        col.addView(percent("Zebracsíkozás (minden 2. óra)", st.zebra, 40) { st = st.copy(zebra = it) })
        col.addView(percent("Hétvége kiemelése", st.weekend, 40) { st = st.copy(weekend = it) })
        col.addView(label("Csíkozás és hétvége színe"))
        col.addView(swatches(SHADES, st.zebraColor) { st = st.copy(zebraColor = it) })
        col.addView(percent("Mai nap kiemelése", st.today, 70) { st = st.copy(today = it) })
        col.addView(label("Mai nap színe"))
        col.addView(swatches(TODAY_SHADES, st.todayColor) { st = st.copy(todayColor = it) })
        col.addView(percent("Widget háttér sötétítése", bgAlpha * 100 / 255, 100) { bgAlpha = it * 255 / 100 })

        col.addView(Button(this).apply {
            text = "Alaphelyzet"
            setOnClickListener {
                st = WidgetStyle()
                WidgetStyle.save(this@SettingsActivity, st)
                recreate()
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })

        col = tNotif
        // --- értesítési sáv
        col.addView(header("Értesítési sáv"))
        col.addView(TextView(this).apply {
            text = "Mit mutasson tömören az állandó értesítés (GPS-t nem használ; ha fut a helyküldés, annak az értesítésében jelenik meg):"
            textSize = 14f
        })
        val rg = android.widget.RadioGroup(this)
        for ((i, n) in Info.modeNames.withIndex()) {
            rg.addView(android.widget.RadioButton(this).apply { text = n; id = 300 + i; textSize = 15f })
        }
        rg.check(300 + Info.mode(this))
        rg.setOnCheckedChangeListener { _, id ->
            Info.setMode(this, id - 300)
            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 21)
            Info.updateAsync(this)
        }
        col.addView(rg)

        col = tAuto
        // --- Bluetooth-automatika
        col.addView(header("Bluetooth-automatika"))
        col.addView(TextView(this).apply {
            text = "Kijelölt Wi-Fi-re csatlakozáskor kikapcsolja a Bluetooth-t, elhagyásakor visszakapcsolja " +
                "(repülő módban nem). Ha otthon kézzel bekapcsolod, a következő érkezésig bekapcsolva marad."
            textSize = 14f
        })
        val btStatus = TextView(this).apply { textSize = 13f; setTextColor(0xFF999999.toInt()) }
        val ssidEdit = android.widget.EditText(this).apply {
            hint = "Wi-Fi nevek, soronként egy"
            setText(BtAuto.ssids(this@SettingsActivity).joinToString("\n"))
            minLines = 2
            textSize = 15f
        }
        fun ssidList() = ssidEdit.text.toString().split("\n").map { it.trim() }.filter { it.isNotEmpty() }
        val btSwitch = Switch(this).apply {
            text = "Bluetooth automatikus kapcsolása"
            textSize = 15f
            isChecked = BtAuto.enabled(this@SettingsActivity)
            setPadding(0, dp(10), 0, dp(10))
        }
        fun btRefresh() {
            val cur = BtAuto.currentSsid(this@SettingsActivity)
            val bt = BtAuto.btOn(this@SettingsActivity)
            btStatus.text = "Most: " + when (cur) { null -> "nincs Wi-Fi"; "" -> "Wi-Fi (a név nem olvasható)"; else -> cur } +
                " · Bluetooth: " + when (bt) { true -> "BE"; false -> "KI"; null -> "?" } +
                (if (!BtAuto.hasBtPermission(this@SettingsActivity)) "\n⚠️ Kell a „Közeli eszközök” engedély" else "") +
                BtAuto.logText(this@SettingsActivity).let { if (it.isBlank()) "" else "\n\nNapló:\n$it" }
        }
        fun btPerms() {
            val need = mutableListOf<String>()
            if (!Track.hasLocation(this)) need += android.Manifest.permission.ACCESS_FINE_LOCATION
            if (android.os.Build.VERSION.SDK_INT >= 31 && !BtAuto.hasBtPermission(this)) need += android.Manifest.permission.BLUETOOTH_CONNECT
            if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 22)
        }
        btSwitch.setOnCheckedChangeListener { _, v ->
            if (v) btPerms()
            BtAuto.save(this, v, ssidList())
            btRefresh()
        }
        col.addView(btSwitch)

        val alwaysSwitch = Switch(this).apply {
            text = "Wi-Fi elhagyásakor mindig kapcsolja vissza (akkor is, ha kézzel kapcsoltad ki)"
            textSize = 15f
            isChecked = BtAuto.alwaysOn(this@SettingsActivity)
            setPadding(0, dp(6), 0, dp(6))
        }
        val delays = intArrayOf(0, 10, 15, 30, 60, 90, 120)
        val delaySpinner = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(
                this@SettingsActivity, android.R.layout.simple_spinner_dropdown_item,
                delays.map { if (it == 0) "azonnal" else "$it mp után" }
            )
            setSelection(delays.indexOf(BtAuto.leaveDelay(this@SettingsActivity)).coerceAtLeast(0))
        }
        fun saveOpts() = BtAuto.saveOptions(
            this, delays[delaySpinner.selectedItemPosition.coerceIn(0, delays.size - 1)], alwaysSwitch.isChecked
        )
        alwaysSwitch.setOnCheckedChangeListener { _, _ -> saveOpts() }
        delaySpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) = saveOpts()
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }
        col.addView(alwaysSwitch)
        col.addView(TextView(this).apply {
            text = "Lecsatlakozás után ennyi idő múlva számít elhagyásnak (routerek közti váltásnál rövid megszakadás lehet):"
            textSize = 13f
            setTextColor(0xFF999999.toInt())
            setPadding(0, dp(8), 0, 0)
        })
        col.addView(delaySpinner)
        col.addView(ssidEdit)
        col.addView(Button(this).apply {
            text = "Jelenlegi Wi-Fi hozzáadása"
            setOnClickListener {
                btPerms()
                if (BtAuto.currentSsid(this@SettingsActivity) == null) {
                    android.widget.Toast.makeText(this@SettingsActivity, "Most nem vagy Wi-Fi-n.", android.widget.Toast.LENGTH_LONG).show()
                } else {
                    val name = BtAuto.addCurrent(this@SettingsActivity)
                    ssidEdit.setText(BtAuto.ssids(this@SettingsActivity).joinToString("\n"))
                    if (name == null) android.widget.Toast.makeText(
                        this@SettingsActivity,
                        "A Wi-Fi neve nem olvasható (helymeghatározás ki?), de a hálózat átjáróját eltároltam, így is fel fogja ismerni.",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                    BtAuto.save(this@SettingsActivity, btSwitch.isChecked, BtAuto.ssids(this@SettingsActivity))
                }
                btStatus.postDelayed({ btRefresh() }, 1500)
            }
        })
        // teszt gombok: működik-e egyáltalán a kapcsolás ezen a telefonon
        val testRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((label, on) in listOf("Teszt: BT KI" to false, "Teszt: BT BE" to true)) {
            testRow.addView(Button(this).apply {
                text = label
                setOnClickListener {
                    btPerms()
                    Thread {
                        val r = BtAuto.setBt(this@SettingsActivity, on)
                        BtAuto.log(this@SettingsActivity, "Kézi teszt (${if (on) "BE" else "KI"}): $r")
                        runOnUiThread {
                            android.widget.Toast.makeText(this@SettingsActivity, "Bluetooth ${if (on) "BE" else "KI"}: $r", android.widget.Toast.LENGTH_LONG).show()
                            btRefresh()
                        }
                    }.start()
                }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        col.addView(testRow)
        col.addView(btStatus)
        btRefresh()
        ssidEdit.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) { BtAuto.saveSsids(this@SettingsActivity, ssidList()) }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })

        col = tCal
        // --- alsó sor naptárai
        col.addView(header("Alsó sor naptárai"))
        col.addView(TextView(this).apply {
            text = "Melyik naptár fülei legyenek az app alján (koppintás = elrejt/megjelenít, hosszan nyomva = szín):"
            textSize = 14f
        })
        val allCals = CalendarRepo.calendars(this)
        val chosen = (Prefs.tabCals(this) ?: allCals.map { it.id }.toSet()).toMutableSet()
        for (cal in allCals) {
            col.addView(android.widget.CheckBox(this).apply {
                text = cal.name + if (cal.account.isNotBlank() && cal.account != cal.name) "  (${cal.account})" else ""
                textSize = 15f
                isChecked = cal.id in chosen
                buttonTintList = android.content.res.ColorStateList.valueOf(cal.color)
                setOnCheckedChangeListener { _, v ->
                    if (v) chosen.add(cal.id) else chosen.remove(cal.id)
                    Prefs.setTabCals(this@SettingsActivity, if (chosen.size == allCals.size) null else chosen.toSet())
                }
            })
        }
        if (allCals.isEmpty()) col.addView(TextView(this).apply { text = "(nincs naptár-hozzáférés)" })

        col = tAuto
        col.addView(header("Pozíciókövetés"))
        col.addView(Button(this).apply {
            text = "📍 Pozíciókövetés (küldés szerverre)"
            setOnClickListener { startActivity(android.content.Intent(this@SettingsActivity, TrackingActivity::class.java)) }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        col = tCal
        col.addView(header("Üzleti Naptár színek"))
        col.addView(Button(this).apply {
            text = "Színadatok vizsgálata (Üzleti Naptár)"
            setOnClickListener {
                val txt = CalendarRepo.extendedDump(this@SettingsActivity, LocalDate.now().minusDays(7), 21)
                android.app.AlertDialog.Builder(this@SettingsActivity)
                    .setTitle("Rejtett eseménytulajdonságok")
                    .setMessage(txt)
                    .setPositiveButton("OK", null)
                    .show()
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        // fülsáv
        val tabViews = mutableListOf<TextView>()
        fun select(i: Int) {
            holder.removeAllViews()
            holder.addView(tabs[i].second)
            holder.scrollTo(0, 0)
            previewBox.visibility = if (i == 0) View.VISIBLE else View.GONE
            for ((k, tv) in tabViews.withIndex()) {
                tv.setTextColor(if (k == i) 0xFF8AB4F8.toInt() else 0xFFAAAAAA.toInt())
                tv.background = if (k == i) {
                    val alja = GradientDrawable().apply { setColor(0xFF8AB4F8.toInt()) }
                    android.graphics.drawable.LayerDrawable(arrayOf<android.graphics.drawable.Drawable>(alja)).apply {
                        setLayerInset(0, 0, dp(45), 0, 0)   // csak alul egy 3 dp-s kék csík
                    }
                } else null
            }
            getSharedPreferences("naptar", MODE_PRIVATE).edit().putInt("settingsTab", i).apply()
            if (i == 0) preview.post { renderPreview() }
        }
        for ((i, t) in tabs.withIndex()) {
            val tv = TextView(this).apply {
                text = t.first
                textSize = 15f
                gravity = Gravity.CENTER
                setOnClickListener { select(i) }
            }
            tabViews += tv
            tabBar.addView(tv, LinearLayout.LayoutParams(0, -1, 1f))
        }
        select(getSharedPreferences("naptar", MODE_PRIVATE).getInt("settingsTab", 0).coerceIn(0, tabs.size - 1))

        setContentView(root)
        preview.post { renderPreview() }
    }

    override fun onPause() {
        super.onPause()
        WidgetStyle.save(this, st)
        Prefs.save(this, startHour, endHour, bgAlpha)
        WeekWidgetProvider.updateAll(this)
    }

    private fun changed() = renderPreview()

    private fun renderPreview() {
        val w = preview.width
        val h = preview.height
        if (w <= 0 || h <= 0) return
        try {
            preview.setImageBitmap(WeekRenderer.render(w, h, d, weekStart, previewEvents, startHour, endHour, st))
            preview.setBackgroundColor(Color.argb(bgAlpha, 0, 0, 0))
        } catch (e: Exception) {
        }
    }

    // ---------- építőkockák ----------

    private fun header(t: String) = TextView(this).apply {
        text = t
        textSize = 17f
        setTextColor(0xFF8AB4F8.toInt())
        setPadding(0, dp(22), 0, dp(4))
    }

    private fun label(t: String) = TextView(this).apply {
        text = t
        textSize = 15f
        setPadding(0, dp(10), 0, dp(2))
    }

    /** Fél pontos lépésekben állítható méret. */
    private fun slider(name: String, minV: Float, maxV: Float, cur: Float, set: (Float) -> Unit): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val lbl = label("")
        val sb = SeekBar(this).apply {
            max = ((maxV - minV) * 2).toInt()
            progress = ((cur - minV) * 2).toInt().coerceIn(0, max)
        }
        fun value() = minV + sb.progress / 2f
        fun upd() {
            val v = value()
            lbl.text = "$name: " + (if (v % 1f == 0f) v.toInt().toString() else v.toString())
        }
        upd()
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                upd(); set(value()); changed()
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        box.addView(lbl)
        box.addView(sb)
        return box
    }

    private fun percent(name: String, cur: Int, maxV: Int, set: (Int) -> Unit): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val lbl = label("")
        val sb = SeekBar(this).apply { max = maxV; progress = cur.coerceIn(0, maxV) }
        fun upd() { lbl.text = "$name: ${sb.progress}%" }
        upd()
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                upd(); set(p); changed()
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        box.addView(lbl)
        box.addView(sb)
        return box
    }

    private fun switch(name: String, cur: Boolean, set: (Boolean) -> Unit) = Switch(this).apply {
        text = name
        textSize = 15f
        isChecked = cur
        setPadding(0, dp(10), 0, dp(10))
        setOnCheckedChangeListener { _, v -> set(v); changed() }
    }

    private fun swatches(colors: IntArray, cur: Int, set: (Int) -> Unit): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val views = mutableListOf<View>()
        fun bg(c: Int, sel: Boolean) = GradientDrawable().apply {
            setColor(c)
            cornerRadius = 6f * d
            setStroke(if (sel) dp(3) else dp(1), if (sel) 0xFF8AB4F8.toInt() else 0x55FFFFFF)
        }
        for (c in colors) {
            val v = View(this).apply {
                background = bg(c, c == cur)
                setOnClickListener {
                    set(c)
                    for ((i, vv) in views.withIndex()) vv.background = bg(colors[i], colors[i] == c)
                    changed()
                }
            }
            views += v
            row.addView(v, LinearLayout.LayoutParams(0, dp(36), 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
        }
        return row
    }

    companion object {
        private val SHADES = intArrayOf(
            0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFF4A90E2.toInt(), 0xFF33B679.toInt(),
            0xFFF6BF26.toInt(), 0xFF8E24AA.toInt(), 0xFFE67C73.toInt()
        )
        private val TODAY_SHADES = intArrayOf(
            0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFF4A90E2.toInt(), 0xFF33B679.toInt(),
            0xFFF6BF26.toInt(), 0xFF8E24AA.toInt(), 0xFFE67C73.toInt()
        )
    }
}
