package hu.kardos.naptar

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.CalendarContract
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Reminders
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

class EventEditActivity : Activity() {

    private data class WCal(val id: Long, val name: String, val color: Int, val account: String, val accountType: String)

    private val zone = ZoneId.systemDefault()
    private val d by lazy { resources.displayMetrics.density }
    private fun dp(v: Int) = (v * d).toInt()

    // állapot
    private var eventId = -1L
    private var instBegin = 0L
    private var seriesStart = 0L
    private var origRrule: String? = null
    private var cals: List<WCal> = emptyList()
    private var cal: WCal? = null
    private var start: LocalDateTime = LocalDateTime.now()
    private var end: LocalDateTime = LocalDateTime.now()
    private var allDay = false
    private var colorMode = 0          // 0 = naptár színe, 1 = Google színkulcs, 2 = bővített (helyi)
    private var colorKey: String? = null
    private var localColor: Int = 0
    private val reminders = mutableListOf<Int>()
    private var rrule: String? = null

    // nézetek
    private lateinit var header: LinearLayout
    private lateinit var calText: TextView
    private lateinit var titleEdit: EditText
    private lateinit var startDate: TextView
    private lateinit var startTime: TextView
    private lateinit var endDate: TextView
    private lateinit var endTime: TextView
    private lateinit var allDaySwitch: Switch
    private lateinit var locEdit: EditText
    private lateinit var descEdit: EditText
    private lateinit var remList: LinearLayout
    private lateinit var rrText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        if (checkSelfPermission(Manifest.permission.WRITE_CALENDAR) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR), 2)
        }
        cals = loadCalendars()
        eventId = intent.getLongExtra(EXTRA_EVENT_ID, -1L)
        if (eventId > 0) loadEvent() else initNew()
        setContentView(buildUi())
        refreshAll()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        cals = loadCalendars()
        if (cal == null) cal = cals.firstOrNull()
        refreshAll()
    }

    // ---------- betöltés ----------

    private fun loadCalendars(): List<WCal> {
        val out = mutableListOf<WCal>()
        if (!CalendarRepo.hasPermission(this)) return out
        try {
            contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                arrayOf(
                    CalendarContract.Calendars._ID,
                    CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                    CalendarContract.Calendars.CALENDAR_COLOR,
                    CalendarContract.Calendars.ACCOUNT_NAME,
                    CalendarContract.Calendars.ACCOUNT_TYPE
                ),
                CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL + ">=" + CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR,
                null, CalendarContract.Calendars._ID
            )?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    out += WCal(
                        id, c.getString(1) ?: "", Prefs.calColor(this, id) ?: opaque(c.getInt(2)),
                        c.getString(3) ?: "", c.getString(4) ?: ""
                    )
                }
            }
        } catch (e: Exception) {
        }
        return out
    }

    private fun initNew() {
        val epochDay = intent.getLongExtra(EXTRA_DAY, Long.MIN_VALUE)
        val startMs = intent.getLongExtra(EXTRA_START, Long.MIN_VALUE)
        val now = LocalDateTime.now()
        start = if (startMs != Long.MIN_VALUE) {
            Instant.ofEpochMilli(startMs).atZone(zone).toLocalDateTime()
        } else if (epochDay != Long.MIN_VALUE) {
            val day = LocalDate.ofEpochDay(epochDay)
            if (day == LocalDate.now()) now.truncatedTo(ChronoUnit.HOURS).plusHours(1) else day.atTime(9, 0)
        } else now.truncatedTo(ChronoUnit.HOURS).plusHours(1)
        end = start.plusHours(1)
        val last = Prefs.lastCal(this)
        cal = cals.firstOrNull { it.id == last } ?: cals.firstOrNull()
        reminders += 30
    }

    private fun loadEvent() {
        instBegin = intent.getLongExtra(EXTRA_BEGIN, 0L)
        val instEnd = intent.getLongExtra(EXTRA_END, 0L)
        try {
            contentResolver.query(
                ContentUris.withAppendedId(Events.CONTENT_URI, eventId),
                arrayOf(
                    Events.TITLE, Events.DTSTART, Events.DTEND, Events.ALL_DAY,
                    Events.EVENT_LOCATION, Events.DESCRIPTION, Events.CALENDAR_ID,
                    Events.RRULE, Events.EVENT_COLOR_KEY
                ), null, null, null
            )?.use { c ->
                if (c.moveToFirst()) {
                    titleInit = c.getString(0) ?: ""
                    seriesStart = c.getLong(1)
                    val dtEnd = if (c.isNull(2)) 0L else c.getLong(2)
                    allDay = c.getInt(3) != 0
                    locInit = c.getString(4) ?: ""
                    val rawDesc = c.getString(5)
                    descInit = Bc2.strip(rawDesc)
                    bc2Init = Bc2.color(rawDesc)
                    val calId = c.getLong(6)
                    cal = cals.firstOrNull { it.id == calId }
                    origRrule = c.getString(7)
                    rrule = origRrule
                    colorKey = c.getString(8)
                    val b = if (instBegin != 0L) instBegin else seriesStart
                    val e = if (instEnd != 0L) instEnd else if (dtEnd != 0L) dtEnd else b + 3600_000L
                    if (instBegin == 0L) instBegin = b
                    if (allDay) {
                        start = Instant.ofEpochMilli(b).atZone(ZoneOffset.UTC).toLocalDate().atStartOfDay()
                        var ed = Instant.ofEpochMilli(e).atZone(ZoneOffset.UTC).toLocalDate().minusDays(1)
                        if (ed.isBefore(start.toLocalDate())) ed = start.toLocalDate()
                        end = ed.atStartOfDay()
                    } else {
                        start = Instant.ofEpochMilli(b).atZone(zone).toLocalDateTime()
                        end = Instant.ofEpochMilli(e).atZone(zone).toLocalDateTime()
                    }
                }
            }
            contentResolver.query(
                Reminders.CONTENT_URI, arrayOf(Reminders.MINUTES),
                Reminders.EVENT_ID + "=?", arrayOf(eventId.toString()), null
            )?.use { c -> while (c.moveToNext()) reminders += c.getInt(0) }
        } catch (e: Exception) {
        }
        val lc = Prefs.evColor(this, eventId) ?: bc2Init
        if (lc != null) {
            colorMode = 2; localColor = lc
        } else if (colorKey != null) {
            colorMode = 1
        }
        if (cal == null) cal = cals.firstOrNull()
    }

    private var titleInit = ""
    private var locInit = ""
    private var descInit = ""
    private var bc2Init: Int? = null

    private fun googleColors(): List<Pair<String, Int>> {
        val c0 = cal ?: return emptyList()
        val out = mutableListOf<Pair<String, Int>>()
        try {
            contentResolver.query(
                CalendarContract.Colors.CONTENT_URI,
                arrayOf(CalendarContract.Colors.COLOR_KEY, CalendarContract.Colors.COLOR),
                CalendarContract.Colors.ACCOUNT_NAME + "=? AND " + CalendarContract.Colors.ACCOUNT_TYPE + "=? AND " +
                    CalendarContract.Colors.COLOR_TYPE + "=" + CalendarContract.Colors.TYPE_EVENT,
                arrayOf(c0.account, c0.accountType), null
            )?.use { c ->
                while (c.moveToNext()) out += (c.getString(0) ?: "") to opaque(c.getInt(1))
            }
        } catch (e: Exception) {
        }
        return out.sortedBy { it.first.toIntOrNull() ?: 999 }
    }

    private fun currentColor(): Int = when (colorMode) {
        2 -> localColor
        1 -> googleColors().firstOrNull { it.first == colorKey }?.second ?: (cal?.color ?: 0xFF3A6EA5.toInt())
        else -> cal?.color ?: 0xFF3A6EA5.toInt()
    }

    // ---------- UI ----------

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF1C1C1C.toInt())
        }

        header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(4), dp(8), dp(8))
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_close)
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(52), dp(52)))
        top.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        top.addView(TextView(this).apply {
            text = "✓  MENTÉS"
            textSize = 18f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener { save() }
        })
        header.addView(top)

        val calRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        calText = TextView(this).apply {
            textSize = 20f
            setTextColor(Color.WHITE)
            setPadding(dp(16), dp(10), dp(8), dp(10))
            setOnClickListener { chooseCalendar() }
        }
        calRow.addView(calText, LinearLayout.LayoutParams(0, -2, 1f))
        calRow.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_palette)
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener { chooseColor() }
        }, LinearLayout.LayoutParams(dp(52), dp(52)))
        header.addView(calRow)
        root.addView(header)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(24))
        }
        root.addView(ScrollView(this).apply {
            addView(content)
        }, LinearLayout.LayoutParams(-1, 0, 1f))

        titleEdit = EditText(this).apply {
            setText(titleInit)
            hint = "Cím"
            textSize = 26f
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF777777.toInt())
            background = null
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setPadding(dp(20), dp(18), dp(20), dp(18))
        }
        content.addView(titleEdit)
        content.addView(divider())

        fun timeRow(label: String): Pair<TextView, TextView> {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(20), dp(10), dp(20), dp(10))
            }
            val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            left.addView(TextView(this).apply {
                text = label; textSize = 12f; setTextColor(0xFF999999.toInt())
            })
            val date = TextView(this).apply { textSize = 19f; setTextColor(Color.WHITE) }
            left.addView(date)
            row.addView(left, LinearLayout.LayoutParams(0, -2, 1f))
            val time = TextView(this).apply {
                textSize = 24f; setTextColor(Color.WHITE)
                setPadding(dp(12), dp(8), 0, dp(8))
            }
            row.addView(time)
            content.addView(row)
            return date to time
        }
        timeRow("KEZDÉS").let { startDate = it.first; startTime = it.second }
        timeRow("BEFEJEZÉS").let { endDate = it.first; endTime = it.second }
        startDate.setOnClickListener { pickDate(true) }
        startTime.setOnClickListener { pickTime(true) }
        endDate.setOnClickListener { pickDate(false) }
        endTime.setOnClickListener { pickTime(false) }
        content.addView(divider())

        val adRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(12), dp(16), dp(12))
        }
        adRow.addView(TextView(this).apply {
            text = zone.id
            textSize = 15f
            setTextColor(0xFF999999.toInt())
        }, LinearLayout.LayoutParams(0, -2, 1f))
        allDaySwitch = Switch(this).apply {
            text = "Egész napos  "
            textSize = 17f
            setTextColor(Color.WHITE)
            isChecked = allDay
            setOnCheckedChangeListener { _, v ->
                allDay = v
                if (v && end.toLocalDate().isBefore(start.toLocalDate())) end = start
                refreshTimes()
            }
        }
        adRow.addView(allDaySwitch)
        content.addView(adRow)

        locEdit = boxEdit("Helyszín", locInit, false)
        descEdit = boxEdit("Leírás", descInit, true)
        content.addView(box(locEdit))
        content.addView(box(descEdit))

        // emlékeztetők
        val remBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        remBox.addView(sectionLabel("EMLÉKEZTETŐ"))
        remList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        remBox.addView(remList)
        remBox.addView(TextView(this).apply {
            text = "🔔+   Emlékeztető"
            textSize = 17f
            setTextColor(0xFFAAAAAA.toInt())
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setOnClickListener { addReminder() }
        })
        content.addView(box(remBox))

        // ismétlődés
        val rrBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rrBox.addView(sectionLabel("ISMÉTLŐDÉS"))
        rrText = TextView(this).apply {
            textSize = 17f
            setTextColor(Color.WHITE)
            setPadding(dp(16), dp(6), dp(16), dp(14))
            setOnClickListener { chooseRepeat() }
        }
        rrBox.addView(rrText)
        rrBox.setOnClickListener { chooseRepeat() }
        content.addView(box(rrBox))

        if (eventId > 0) {
            content.addView(TextView(this).apply {
                text = "🗑  Esemény törlése"
                textSize = 17f
                setTextColor(0xFFFF6B6B.toInt())
                setPadding(dp(20), dp(20), dp(20), dp(20))
                setOnClickListener { confirmDelete() }
            })
        }
        return root
    }

    private fun divider() = View(this).apply {
        setBackgroundColor(0xFF333333.toInt())
        layoutParams = LinearLayout.LayoutParams(-1, dp(1))
    }

    private fun sectionLabel(t: String) = TextView(this).apply {
        text = t
        textSize = 13f
        setTextColor(0xFF999999.toInt())
        setPadding(dp(16), dp(14), dp(16), dp(4))
    }

    private fun boxEdit(hintText: String, value: String, multi: Boolean) = EditText(this).apply {
        setText(value)
        hint = hintText
        textSize = 17f
        setTextColor(Color.WHITE)
        setHintTextColor(0xFF888888.toInt())
        background = null
        setPadding(dp(16), dp(18), dp(16), dp(18))
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
            (if (multi) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
        if (multi) minLines = 2
    }

    private fun box(v: View): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xFF2E2E2E.toInt()); cornerRadius = 4f * d
            }
        }
        wrap.addView(v, LinearLayout.LayoutParams(-1, -2))
        wrap.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(14), dp(10), dp(14), dp(4)) }
        return wrap
    }

    // ---------- frissítés ----------

    private fun refreshAll() {
        val c = currentColor()
        header.setBackgroundColor(c)
        window.statusBarColor = c
        val txt = Colors.onColor(c)
        calText.setTextColor(txt)
        calText.text = (cal?.name ?: "Nincs írható naptár") + "  ▾"
        refreshTimes()
        refreshReminders()
        rrText.text = repeatLabel(rrule)
    }

    private fun refreshTimes() {
        startDate.text = fmtDate(start.toLocalDate())
        endDate.text = fmtDate(end.toLocalDate())
        val tv = if (allDay) View.GONE else View.VISIBLE
        startTime.visibility = tv
        endTime.visibility = tv
        startTime.text = String.format("%02d:%02d", start.hour, start.minute)
        endTime.text = String.format("%02d:%02d", end.hour, end.minute)
    }

    private fun refreshReminders() {
        remList.removeAllViews()
        for ((i, m) in reminders.withIndex()) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(6), dp(8), dp(6))
            }
            row.addView(TextView(this).apply {
                text = "🔔   " + reminderLabel(m)
                textSize = 18f
                setTextColor(Color.WHITE)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(TextView(this).apply {
                text = "✕"
                textSize = 20f
                setTextColor(Color.WHITE)
                setPadding(dp(16), dp(8), dp(16), dp(8))
                setOnClickListener { reminders.removeAt(i); refreshReminders() }
            })
            remList.addView(row)
        }
    }

    // ---------- választók ----------

    private fun dlg() = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)

    private fun chooseCalendar() {
        if (cals.isEmpty()) return
        dlg().setTitle("Naptár")
            .setItems(cals.map { it.name + if (it.account != it.name) "  (${it.account})" else "" }.toTypedArray()) { _, w ->
                cal = cals[w]
                if (colorMode == 1) colorMode = 0
                refreshAll()
            }.show()
    }

    private fun swatchGrid(colors: List<Int>, selected: Int?, onPick: (Int) -> Unit): LinearLayout {
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val per = 6
        var row: LinearLayout? = null
        for ((i, col) in colors.withIndex()) {
            if (i % per == 0) {
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                grid.addView(row)
            }
            row!!.addView(View(this).apply {
                background = GradientDrawable().apply {
                    setColor(col)
                    cornerRadius = 3f * d
                    if (i == selected) setStroke(dp(3), Color.WHITE) else setStroke(dp(1), 0x33FFFFFF)
                }
                setOnClickListener { onPick(i) }
            }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { setMargins(dp(5), dp(5), dp(5), dp(5)) })
        }
        val rest = (per - colors.size % per) % per
        for (k in 0 until rest) row?.addView(View(this), LinearLayout.LayoutParams(0, dp(42), 1f).apply { setMargins(dp(5), dp(5), dp(5), dp(5)) })
        return grid
    }

    private fun chooseColor() {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        var dialog: AlertDialog? = null
        val g = googleColors()
        if (g.isNotEmpty()) {
            col.addView(sectionLabel("A Google Naptár támogatja"))
            val sel = if (colorMode == 1) g.indexOfFirst { it.first == colorKey } else -1
            col.addView(swatchGrid(g.map { it.second }, sel) { i ->
                colorMode = 1; colorKey = g[i].first
                dialog?.dismiss(); refreshAll()
            })
        }
        col.addView(sectionLabel("Bővített színpaletta (csak ebben az appban)"))
        val ext = (if (colorMode == 2 && localColor !in Palette.extended) listOf(localColor) else emptyList()) + Palette.extended.toList()
        val selExt = if (colorMode == 2) ext.indexOf(localColor) else -1
        col.addView(swatchGrid(ext, selExt) { i ->
            colorMode = 2; localColor = ext[i]
            dialog?.dismiss(); refreshAll()
        })
        val calRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(5), dp(16), dp(5), dp(8))
            setOnClickListener { colorMode = 0; dialog?.dismiss(); refreshAll() }
        }
        calRow.addView(View(this).apply {
            background = GradientDrawable().apply {
                setColor(cal?.color ?: Color.GRAY); cornerRadius = 3f * d
                if (colorMode == 0) setStroke(dp(3), Color.WHITE)
            }
        }, LinearLayout.LayoutParams(dp(42), dp(42)))
        calRow.addView(TextView(this).apply {
            text = "   NAPTÁR SZÍNE"
            textSize = 17f
            setTextColor(Color.WHITE)
        })
        col.addView(calRow)
        dialog = dlg().setView(ScrollView(this).apply { addView(col) })
            .setNegativeButton("Mégse", null)
            .create()
        dialog.show()
    }

    private fun pickDate(isStart: Boolean) {
        val cur = if (isStart) start else end
        DatePickerDialog(this, { _, y, m, dd ->
            val nd = LocalDate.of(y, m + 1, dd)
            if (isStart) {
                val dur = Duration.between(start, end)
                start = nd.atTime(start.toLocalTime())
                end = start.plus(dur)
            } else {
                end = nd.atTime(end.toLocalTime())
                if (end.isBefore(start)) start = end.minus(Duration.ofHours(1)).let { if (allDay) end else it }
            }
            refreshTimes()
        }, cur.year, cur.monthValue - 1, cur.dayOfMonth).show()
    }

    private fun pickTime(isStart: Boolean) {
        val cur = if (isStart) start else end
        TimePickerDialog(this, { _, h, m ->
            if (isStart) {
                val dur = Duration.between(start, end)
                start = start.withHour(h).withMinute(m)
                end = start.plus(dur)
            } else {
                end = end.withHour(h).withMinute(m)
                if (!end.isAfter(start)) end = end.plusDays(1)
            }
            refreshTimes()
        }, cur.hour, cur.minute, true).show()
    }

    private val remOptions = intArrayOf(0, 5, 10, 15, 30, 60, 120, 1440, 2880, 10080)

    private fun addReminder() {
        dlg().setTitle("Emlékeztető")
            .setItems(remOptions.map { reminderLabel(it) }.toTypedArray()) { _, w ->
                val m = remOptions[w]
                if (m !in reminders) {
                    reminders += m; reminders.sort(); refreshReminders()
                }
            }.show()
    }

    private val repeatOptions = listOf(
        "Egyszeri esemény" to null,
        "Naponta" to "FREQ=DAILY",
        "Hetente" to "FREQ=WEEKLY",
        "Kéthetente" to "FREQ=WEEKLY;INTERVAL=2",
        "Havonta" to "FREQ=MONTHLY",
        "Évente" to "FREQ=YEARLY"
    )

    private fun repeatLabel(r: String?): String {
        if (r == null) return "Egyszeri esemény"
        val base = repeatOptions.firstOrNull { it.second != null && r.startsWith(it.second!!) && r.contains("INTERVAL") == it.second!!.contains("INTERVAL") }
        return base?.first ?: "Egyéni ismétlődés"
    }

    private fun chooseRepeat() {
        dlg().setTitle("Ismétlődés")
            .setItems(repeatOptions.map { it.first }.toTypedArray()) { _, w ->
                rrule = repeatOptions[w].second
                rrText.text = repeatLabel(rrule)
            }.show()
    }

    // ---------- mentés / törlés ----------

    private fun save() {
        if (eventId > 0 && origRrule != null) {
            dlg().setTitle("Ismétlődő esemény")
                .setItems(arrayOf("Csak ez az alkalom", "Az összes alkalom")) { _, w -> doSave(w == 0) }
                .setNegativeButton("Mégse", null)
                .show()
        } else doSave(false)
    }

    private fun doSave(single: Boolean) {
        if (checkSelfPermission(Manifest.permission.WRITE_CALENDAR) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR), 2)
            Toast.makeText(this, "Engedélyezd a naptár írását, majd ments újra.", Toast.LENGTH_LONG).show()
            return
        }
        val c0 = cal ?: run {
            Toast.makeText(this, "Nincs írható naptár.", Toast.LENGTH_LONG).show(); return
        }
        val b: Long
        val e: Long
        val tz: String
        if (allDay) {
            val ed = if (end.toLocalDate().isBefore(start.toLocalDate())) start.toLocalDate() else end.toLocalDate()
            b = start.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            e = ed.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            tz = "UTC"
        } else {
            b = start.atZone(zone).toInstant().toEpochMilli()
            e = end.atZone(zone).toInstant().toEpochMilli()
            tz = zone.id
            if (e <= b) {
                Toast.makeText(this, "A befejezés legyen később, mint a kezdés.", Toast.LENGTH_LONG).show(); return
            }
        }

        val cv = ContentValues()
        cv.put(Events.TITLE, titleEdit.text.toString().trim())
        cv.put(Events.EVENT_LOCATION, locEdit.text.toString().trim())
        cv.put(Events.DESCRIPTION, Bc2.build(descEdit.text.toString().trim(), if (colorMode == 2) localColor else null))
        cv.put(Events.CALENDAR_ID, c0.id)
        cv.put(Events.ALL_DAY, if (allDay) 1 else 0)
        cv.put(Events.EVENT_TIMEZONE, tz)
        val r = rrule
        if (r != null) {
            val dtStart = if (eventId > 0 && origRrule != null) seriesStart + (b - instBegin) else b
            cv.put(Events.DTSTART, dtStart)
            cv.putNull(Events.DTEND)
            cv.put(Events.DURATION, if (allDay) "P${(e - b) / 86_400_000L}D" else "P${(e - b) / 1000L}S")
            cv.put(Events.RRULE, r)
        } else {
            cv.put(Events.DTSTART, b)
            cv.put(Events.DTEND, e)
            if (eventId > 0) {
                cv.putNull(Events.RRULE)
                cv.putNull(Events.DURATION)
            }
        }

        val id: Long
        try {
            if (single) {
                // kivétel: csak ez az előfordulás változik
                val ex = ContentValues(cv)
                ex.remove(Events.CALENDAR_ID)
                ex.remove(Events.RRULE)
                ex.remove(Events.DURATION)
                ex.put(Events.DTSTART, b)
                ex.put(Events.DTEND, e)
                ex.put(Events.ORIGINAL_INSTANCE_TIME, instBegin)
                val u = contentResolver.insert(
                    android.net.Uri.withAppendedPath(Events.CONTENT_EXCEPTION_URI, eventId.toString()), ex
                ) ?: throw IllegalStateException("kivétel")
                id = ContentUris.parseId(u)
            } else if (eventId > 0) {
                contentResolver.update(ContentUris.withAppendedId(Events.CONTENT_URI, eventId), cv, null, null)
                id = eventId
            } else {
                val uri = contentResolver.insert(Events.CONTENT_URI, cv) ?: throw IllegalStateException("insert")
                id = ContentUris.parseId(uri)
            }
        } catch (ex: Exception) {
            Toast.makeText(this, "Mentés sikertelen: ${ex.message}", Toast.LENGTH_LONG).show()
            return
        }
        Prefs.setLastCal(this, c0.id)

        // bővített szín a BC-vel kompatibilis rejtett tulajdonságba is (így a Google szinkronizálja)
        writeExtColor(c0, id, if (colorMode == 2) localColor else null)

        // szín
        try {
            val ccv = ContentValues()
            if (colorMode == 1 && colorKey != null) ccv.put(Events.EVENT_COLOR_KEY, colorKey)
            else ccv.putNull(Events.EVENT_COLOR_KEY)
            contentResolver.update(ContentUris.withAppendedId(Events.CONTENT_URI, id), ccv, null, null)
        } catch (ex: Exception) {
        }
        Prefs.setEvColor(this, id, null) // a szín a leírásban (BC2-Color) utazik, a Google szinkronizálja

        // emlékeztetők
        try {
            contentResolver.delete(Reminders.CONTENT_URI, Reminders.EVENT_ID + "=?", arrayOf(id.toString()))
            for (m in reminders) {
                val rv = ContentValues()
                rv.put(Reminders.EVENT_ID, id)
                rv.put(Reminders.MINUTES, m)
                rv.put(Reminders.METHOD, Reminders.METHOD_ALERT)
                contentResolver.insert(Reminders.CONTENT_URI, rv)
            }
        } catch (ex: Exception) {
        }

        WeekWidgetProvider.updateAll(this)
        Toast.makeText(this, "Mentve", Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun writeExtColor(c0: WCal, id: Long, color: Int?) {
        val name = Prefs.extColorName(this) ?: return
        try {
            val uri = CalendarContract.ExtendedProperties.CONTENT_URI.buildUpon()
                .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
                .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, c0.account)
                .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, c0.accountType)
                .build()
            contentResolver.delete(
                uri,
                CalendarContract.ExtendedProperties.EVENT_ID + "=? AND " + CalendarContract.ExtendedProperties.NAME + "=?",
                arrayOf(id.toString(), name)
            )
            if (color != null) {
                val sample = Prefs.extColorSample(this).trim()
                val value = when {
                    sample.startsWith("#") && sample.length == 9 -> String.format("#%08X", color)
                    sample.startsWith("#") -> String.format("#%06X", color and 0xFFFFFF)
                    sample.toLongOrNull() != null -> color.toString()
                    else -> String.format("%06X", color and 0xFFFFFF)
                }
                val cv = ContentValues()
                cv.put(CalendarContract.ExtendedProperties.EVENT_ID, id)
                cv.put(CalendarContract.ExtendedProperties.NAME, name)
                cv.put(CalendarContract.ExtendedProperties.VALUE, value)
                contentResolver.insert(uri, cv)
            }
        } catch (e: Exception) {
        }
    }

    private fun confirmDelete() {
        if (origRrule != null) {
            dlg().setTitle("Ismétlődő esemény törlése")
                .setItems(arrayOf("Csak ez az alkalom", "Az összes alkalom")) { _, w ->
                    if (w == 0) deleteSingle() else deleteAll()
                }
                .setNegativeButton("Mégse", null).show()
            return
        }
        dlg().setTitle("Esemény törlése").setMessage("Biztosan törlöd?")
            .setPositiveButton("Törlés") { _, _ ->
                try {
                    contentResolver.delete(ContentUris.withAppendedId(Events.CONTENT_URI, eventId), null, null)
                    Prefs.setEvColor(this, eventId, null)
                    WeekWidgetProvider.updateAll(this)
                    finish()
                } catch (ex: Exception) {
                    Toast.makeText(this, "Törlés sikertelen: ${ex.message}", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Mégse", null).show()
    }

    private fun deleteSingle() {
        try {
            val ex = ContentValues()
            ex.put(Events.ORIGINAL_INSTANCE_TIME, instBegin)
            ex.put(Events.STATUS, Events.STATUS_CANCELED)
            contentResolver.insert(android.net.Uri.withAppendedPath(Events.CONTENT_EXCEPTION_URI, eventId.toString()), ex)
            WeekWidgetProvider.updateAll(this)
            finish()
        } catch (ex: Exception) {
            Toast.makeText(this, "Törlés sikertelen: ${ex.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun deleteAll() {
        try {
            contentResolver.delete(ContentUris.withAppendedId(Events.CONTENT_URI, eventId), null, null)
            Prefs.setEvColor(this, eventId, null)
            WeekWidgetProvider.updateAll(this)
            finish()
        } catch (ex: Exception) {
            Toast.makeText(this, "Törlés sikertelen: ${ex.message}", Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        const val EXTRA_EVENT_ID = "hu.kardos.naptar.EVENT_ID"
        const val EXTRA_BEGIN = "hu.kardos.naptar.BEGIN"
        const val EXTRA_END = "hu.kardos.naptar.END"
        const val EXTRA_DAY = "hu.kardos.naptar.NEW_DAY"
        const val EXTRA_START = "hu.kardos.naptar.NEW_START"

        fun newAtIntent(c: Context, t: LocalDateTime): Intent =
            Intent(c, EventEditActivity::class.java)
                .putExtra(EXTRA_START, t.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())

        private val shortMonths = arrayOf("jan.", "febr.", "márc.", "ápr.", "máj.", "jún.", "júl.", "aug.", "szept.", "okt.", "nov.", "dec.")

        fun fmtDate(d: LocalDate) = "${shortMonths[d.monthValue - 1]} ${d.dayOfMonth}., ${Hu.daysShort[d.dayOfWeek.value - 1]}"

        fun reminderLabel(m: Int) = when {
            m == 0 -> "Kezdéskor"
            m < 60 -> "$m perc"
            m < 1440 -> "${m / 60} óra"
            m % 10080 == 0 -> "${m / 10080} hét"
            else -> "${m / 1440} nap"
        }

        fun newIntent(c: Context, day: LocalDate?): Intent {
            val i = Intent(c, EventEditActivity::class.java)
            if (day != null) i.putExtra(EXTRA_DAY, day.toEpochDay())
            return i
        }

        fun editIntent(c: Context, ev: Ev): Intent =
            Intent(c, EventEditActivity::class.java)
                .putExtra(EXTRA_EVENT_ID, ev.id)
                .putExtra(EXTRA_BEGIN, ev.begin)
                .putExtra(EXTRA_END, ev.end)
    }
}
