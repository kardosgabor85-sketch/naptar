package hu.kardos.naptar

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter

class MainActivity : Activity() {

    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var monthView: MonthView
    private lateinit var monthBox: LinearLayout
    private lateinit var timeGrid: TimeGridView
    private lateinit var gridBox: LinearLayout
    private lateinit var daysLabel: TextView
    private lateinit var daysSeek: android.widget.SeekBar
    private lateinit var tabs: LinearLayout
    private var cur: LocalDate = LocalDate.now()
    private var mode = 0          // 0 = hónap, 1 = napok (idővonal)
    private var gridDays = 1
    private var scrolledOnce = false
    private val prefs by lazy { getSharedPreferences("naptar", MODE_PRIVATE) }
    private var pendingDay: LocalDate? = null
    private var lastEvents: List<Ev> = emptyList()
    private val d by lazy { resources.displayMetrics.density }
    private fun dp(v: Int) = (v * d).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        mode = prefs.getInt("viewMode", 0)
        gridDays = prefs.getInt("gridDays", 1).coerceIn(1, 7)
        setContentView(buildUi())
        handleIntent(intent)
        applyMode()
        if (!CalendarRepo.hasPermission(this)) {
            requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR), 1)
        }
        CalendarChangeJob.schedule(this)
        Track.start(this)
        Info.updateAsync(this)
        BtAuto.register(this)
        if (BtAuto.enabled(this)) { val app = applicationContext; Thread { BtAuto.check(app, reason = "app megnyitás") }.start() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
        reload()
    }

    private fun handleIntent(i: Intent?) {
        val epochDay = i?.getLongExtra(EXTRA_DAY, Long.MIN_VALUE) ?: Long.MIN_VALUE
        if (epochDay != Long.MIN_VALUE) {
            val day = LocalDate.ofEpochDay(epochDay)
            cur = day
            mode = 1
            gridDays = 1
            if (::timeGrid.isInitialized) applyMode()
            i?.removeExtra(EXTRA_DAY)
        }
    }

    override fun onResume() {
        super.onResume()
        if (::timeGrid.isInitialized) timeGrid.fitHours(Prefs.startHour(this), Prefs.endHour(this))
        reload()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        reload()
        WeekWidgetProvider.updateAll(this)
    }

    // ---------- UI ----------

    private fun buildUi(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(col, FrameLayout.LayoutParams(-1, -1))

        // felső sáv
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(4), 0)
        }
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleView = TextView(this).apply {
            textSize = 24f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-condensed", Typeface.NORMAL)
        }
        subtitleView = TextView(this).apply {
            textSize = 14f
            setTextColor(0xFFAAAAAA.toInt())
            typeface = Typeface.create("sans-serif-condensed", Typeface.NORMAL)
        }
        titles.addView(titleView)
        titles.addView(subtitleView)
        bar.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(iconButton(R.drawable.ic_view) {
            mode = if (mode == 0) 1 else 0
            applyMode()
        })
        bar.addView(iconButton(R.drawable.ic_today) {
            cur = LocalDate.now(); scrolledOnce = false; reload()
        })
        bar.addView(iconButton(R.drawable.ic_settings) {
            startActivity(Intent(this, SettingsActivity::class.java))
        })
        col.addView(bar, LinearLayout.LayoutParams(-1, dp(56)))

        // napok fejléce
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xFF2A2A2A.toInt())
        }
        for (n in Hu.daysUpper) {
            head.addView(TextView(this).apply {
                text = n
                textSize = 14f
                setTextColor(0xFFAAAAAA.toInt())
                setPadding(dp(6), dp(8), 0, dp(8))
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        monthBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        monthBox.addView(head, LinearLayout.LayoutParams(-1, -2))
        monthView = MonthView(this).apply {
            onDayClick = { day -> cur = day; mode = 1; applyMode() }
            onSwipe = { delta -> cur = cur.plusMonths(delta.toLong()); reload() }
        }
        monthBox.addView(monthView, LinearLayout.LayoutParams(-1, 0, 1f))
        col.addView(monthBox, LinearLayout.LayoutParams(-1, 0, 1f))

        // idővonal (1–7 nap)
        gridBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        timeGrid = TimeGridView(this).apply {
            onEventClick = { ev -> startActivity(EventEditActivity.editIntent(this@MainActivity, ev)) }
            onNewClick = { t -> startActivity(EventEditActivity.newAtIntent(this@MainActivity, t)) }
            onDayClick = { day -> cur = day; gridDays = 1; daysSeek.progress = 0; applyMode() }
            onSwipe = { delta ->
                cur = cur.plusDays((delta * (if (gridDays == 7) 7 else gridDays)).toLong())
                reload()
            }
        }
        gridBox.addView(timeGrid, LinearLayout.LayoutParams(-1, 0, 1f))
        val daysRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xFF202020.toInt())
            setPadding(dp(16), 0, dp(8), 0)
        }
        daysLabel = TextView(this).apply {
            textSize = 17f
            setTextColor(0xFFAAAAAA.toInt())
            typeface = Typeface.create("sans-serif-condensed", Typeface.NORMAL)
        }
        daysRow.addView(daysLabel, LinearLayout.LayoutParams(dp(72), -2))
        daysSeek = android.widget.SeekBar(this).apply {
            max = 6
            progress = gridDays - 1
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: android.widget.SeekBar?, p: Int, fromUser: Boolean) {
                    if (gridDays != p + 1) {
                        gridDays = p + 1
                        prefs.edit().putInt("gridDays", gridDays).apply()
                        reload()
                    }
                }
                override fun onStartTrackingTouch(s: android.widget.SeekBar?) {}
                override fun onStopTrackingTouch(s: android.widget.SeekBar?) {}
            })
        }
        daysRow.addView(daysSeek, LinearLayout.LayoutParams(0, -2, 1f))
        gridBox.addView(daysRow, LinearLayout.LayoutParams(-1, dp(48)))
        col.addView(gridBox, LinearLayout.LayoutParams(-1, 0, 1f))

        // alsó naptár-fülek
        tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(Color.BLACK)
            addView(tabs, ViewGroup.LayoutParams(-2, -1))
        }
        col.addView(scroll, LinearLayout.LayoutParams(-1, dp(56)))

        // + gomb
        val fab = TextView(this).apply {
            text = "+"
            textSize = 34f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF3A3A3A.toInt())
            }
            elevation = 6f * d
            setOnClickListener { startActivity(EventEditActivity.newIntent(this@MainActivity, if (mode == 1) cur else null)) }
        }
        root.addView(fab, FrameLayout.LayoutParams(dp(64), dp(64)).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            rightMargin = dp(18)
            bottomMargin = dp(56 + 18)
        })
        return root
    }

    private fun iconButton(res: Int, click: () -> Unit) = ImageButton(this).apply {
        setImageResource(res)
        setBackgroundColor(Color.TRANSPARENT)
        setPadding(dp(12), dp(12), dp(12), dp(12))
        layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
        setOnClickListener { click() }
    }

    private fun buildTabs(cals: List<Cal>) {
        tabs.removeAllViews()
        val hidden = Prefs.hidden(this)
        if (cals.isEmpty() && !CalendarRepo.hasPermission(this)) {
            tabs.addView(TextView(this).apply {
                text = "Koppints ide a naptár-hozzáférés engedélyezéséhez"
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), 0, dp(16), 0)
                setOnClickListener {
                    requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), 1)
                }
            }, LinearLayout.LayoutParams(-2, -1))
            return
        }
        val shown = Prefs.tabCals(this)
        for (cal in cals) {
            if (shown != null && cal.id !in shown) continue
            val isHidden = cal.id in hidden
            val tab = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setOnClickListener {
                    val h = Prefs.hidden(this@MainActivity).toMutableSet()
                    if (!h.add(cal.id)) h.remove(cal.id)
                    Prefs.setHidden(this@MainActivity, h)
                    reload()
                    WeekWidgetProvider.updateAll(this@MainActivity)
                }
                setOnLongClickListener {
                    pickColor("${cal.name} színe", cal.baseColor) { color ->
                        Prefs.setCalColor(this@MainActivity, cal.id, color)
                        reload()
                        WeekWidgetProvider.updateAll(this@MainActivity)
                    }
                    true
                }
            }
            tab.addView(TextView(this).apply {
                text = cal.name
                textSize = 15f
                maxLines = 1
                setTextColor(if (isHidden) 0xFF666666.toInt() else Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(dp(12), 0, dp(12), dp(6))
            }, LinearLayout.LayoutParams(-2, 0, 1f).apply { gravity = Gravity.CENTER })
            tab.addView(View(this).apply {
                setBackgroundColor(cal.color)
                alpha = if (isHidden) 0.25f else 1f
            }, LinearLayout.LayoutParams(-1, dp(5)))
            tabs.addView(tab, LinearLayout.LayoutParams(-2, -1).apply {
                rightMargin = dp(3)
            }.also { it.width = ViewGroup.LayoutParams.WRAP_CONTENT })
            tab.minimumWidth = dp(110)
        }
    }

    // ---------- adatok ----------

    private fun applyMode() {
        prefs.edit().putInt("viewMode", mode).putInt("gridDays", gridDays).apply()
        monthBox.visibility = if (mode == 0) View.VISIBLE else View.GONE
        gridBox.visibility = if (mode == 1) View.VISIBLE else View.GONE
        if (daysSeek.progress != gridDays - 1) daysSeek.progress = gridDays - 1
        if (mode == 1 && !scrolledOnce) {
            timeGrid.fitHours(Prefs.startHour(this), Prefs.endHour(this))
            scrolledOnce = true
        }
        reload()
    }

    private fun gridStart(): LocalDate =
        if (gridDays == 7) cur.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY)) else cur

    private fun updateTitle() {
        val today = LocalDate.now()
        if (mode == 0) {
            titleView.text = "${cur.year}. ${Hu.months[cur.monthValue - 1]}"
            subtitleView.visibility = View.GONE
            return
        }
        subtitleView.visibility = View.VISIBLE
        daysLabel.text = "$gridDays NAP"
        val st = gridStart()
        if (gridDays == 1) {
            titleView.text = EventEditActivity.fmtDate(st)
            val diff = java.time.temporal.ChronoUnit.DAYS.between(today, st)
            subtitleView.text = when (diff) {
                0L -> "Ma"
                1L -> "Holnap"
                -1L -> "Tegnap"
                else -> (if (diff > 0) "+" else "\u2212") + Math.abs(diff) + " nap"
            }
        } else {
            val en = st.plusDays((gridDays - 1).toLong())
            titleView.text = EventEditActivity.fmtDate(st).substringBefore(",") + " – " +
                (if (en.month == st.month) "${en.dayOfMonth}." else EventEditActivity.fmtDate(en).substringBefore(","))
            subtitleView.text = "Hét " + st.get(java.time.temporal.IsoFields.WEEK_OF_WEEK_BASED_YEAR)
        }
    }

    private fun reload() {
        updateTitle()
        val ctx = applicationContext
        val m0 = mode
        val c0 = cur
        val g0 = gridDays
        Thread {
            val cals = CalendarRepo.calendars(ctx)
            val from: LocalDate
            val to: LocalDate
            if (m0 == 0) {
                from = YearMonth.from(c0).atDay(1).with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
                to = from.plusDays(42)
            } else {
                from = if (g0 == 7) c0.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY)) else c0
                to = from.plusDays(g0.toLong())
            }
            val evs = CalendarRepo.events(ctx, from, to)
            runOnUiThread {
                if (m0 != mode || c0 != cur || g0 != gridDays) return@runOnUiThread
                lastEvents = evs
                if (mode == 0) monthView.setData(YearMonth.from(cur), evs)
                else timeGrid.setData(from, gridDays, evs)
                buildTabs(cals)
            }
        }.start()
    }

    private fun showDay(day: LocalDate) {
        val list = lastEvents.filter { !day.isBefore(it.startDate) && !day.isAfter(it.endDate) }
        val head = "${Hu.months[day.monthValue - 1]} ${day.dayOfMonth}., ${Hu.daysLong[day.dayOfWeek.value - 1]}"
        val tf = DateTimeFormatter.ofPattern("HH:mm")
        val b = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle(head)
        if (list.isEmpty()) {
            b.setMessage("Nincs esemény ezen a napon.")
        } else {
            val items = list.map { ev ->
                val s = SpannableStringBuilder()
                s.append("●  ")
                s.setSpan(ForegroundColorSpan(Colors.readable(ev.color)), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val time = when {
                    ev.allDay -> "egész nap"
                    else -> {
                        val st = if (ev.startDate == day) ev.startTime.format(tf) else "00:00"
                        val et = if (ev.endTime.toLocalDate() == day) ev.endTime.format(tf) else "24:00"
                        "$st–$et"
                    }
                }
                s.append(time).append("   ").append(ev.title)
                s as CharSequence
            }.toTypedArray()
            b.setItems(items) { _, which -> startActivity(EventEditActivity.editIntent(this, list[which])) }
        }
        b.setPositiveButton("Új esemény") { _, _ -> startActivity(EventEditActivity.newIntent(this, day)) }
        b.setNegativeButton("Bezár", null)
        val dlg = b.create()
        dlg.show()
        dlg.listView?.setOnItemLongClickListener { _, _, pos, _ ->
            val ev = list[pos]
            val txt = CalendarRepo.dump(this, ev.id)
            AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Részletek: " + ev.title)
                .setView(android.widget.ScrollView(this).apply {
                    addView(TextView(this@MainActivity).apply {
                        text = txt
                        textSize = 12f
                        setTextIsSelectable(true)
                        setPadding(dp(20), dp(8), dp(20), dp(8))
                    })
                })
                .setPositiveButton("Másolás") { _, _ ->
                    val cm = getSystemService(android.content.ClipboardManager::class.java)
                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("esemeny", txt))
                    Toast.makeText(this, "Vágólapra másolva", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Bezár", null)
                .show()
            true
        }
    }

    /** Színválasztó: 16 szín + "Alapértelmezett" (null). */
    private fun pickColor(title: String, base: Int?, onPick: (Int?) -> Unit) {
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(4))
        }
        var dlg: AlertDialog? = null
        val perRow = 4
        for (r in 0 until Palette.colors.size / perRow) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (k in 0 until perRow) {
                val col = Palette.colors[r * perRow + k]
                row.addView(View(this).apply {
                    background = GradientDrawable().apply {
                        setColor(col)
                        cornerRadius = 6f * d
                    }
                    setOnClickListener { onPick(col); dlg?.dismiss() }
                }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { setMargins(dp(5), dp(5), dp(5), dp(5)) })
            }
            grid.addView(row)
        }
        dlg = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title)
            .setView(grid)
            .setNeutralButton("Alapértelmezett") { _, _ -> onPick(null) }
            .setNegativeButton("Mégse", null)
            .create()
        dlg.show()
    }

    private fun openSafe(i: Intent) {
        try {
            startActivity(i)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "Nincs naptáralkalmazás, ami ezt meg tudná nyitni.", Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        const val EXTRA_DAY = "hu.kardos.naptar.DAY"
    }
}
