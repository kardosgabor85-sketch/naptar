package hu.kardos.naptar

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

class SettingsActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(16))
        }
        fun label(t: String) = TextView(this).apply {
            text = t
            textSize = 16f
            setPadding(0, dp(18), 0, dp(6))
        }

        col.addView(label("Widget órarács"))
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val start = NumberPicker(this).apply {
            minValue = 0; maxValue = 23; value = Prefs.startHour(this@SettingsActivity)
            setFormatter { String.format("%02d:00", it) }
        }
        val end = NumberPicker(this).apply {
            minValue = 1; maxValue = 24; value = Prefs.endHour(this@SettingsActivity)
            setFormatter { String.format("%02d:00", it) }
        }
        row.addView(TextView(this).apply { text = "kezdete  " })
        row.addView(start)
        row.addView(TextView(this).apply { text = "    vége  " })
        row.addView(end)
        col.addView(row)

        val alphaLabel = label("")
        col.addView(alphaLabel)
        val seek = SeekBar(this).apply {
            max = 255
            progress = Prefs.bgAlpha(this@SettingsActivity)
        }
        fun updAlpha() {
            alphaLabel.text = "Widget háttér sötétítése: ${seek.progress * 100 / 255}%"
        }
        updAlpha()
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) = updAlpha()
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        col.addView(seek)

        col.addView(TextView(this).apply {
            text = "\nA naptárakat az app alján lévő fülekre koppintva rejtheted el vagy jelenítheted meg (az app és a widget is ezt követi)."
            textSize = 14f
        })

        col.addView(Button(this).apply {
            text = "Színadatok vizsgálata (Üzleti Naptár)"
            setOnClickListener {
                val txt = CalendarRepo.extendedDump(this@SettingsActivity, java.time.LocalDate.now().minusDays(7), 21)
                val name = Prefs.extColorName(this@SettingsActivity)
                android.app.AlertDialog.Builder(this@SettingsActivity)
                    .setTitle("Rejtett eseménytulajdonságok")
                    .setMessage((if (name != null) "Felismert színmező: $name\n\n" else "Színmezőt nem találtam.\n\n") + txt)
                    .setPositiveButton("OK", null)
                    .show()
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(24) })

        col.addView(Button(this).apply {
            text = "Mentés"
            setOnClickListener {
                if (end.value <= start.value) {
                    Toast.makeText(this@SettingsActivity, "A vége legyen később, mint a kezdete.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                Prefs.save(this@SettingsActivity, start.value, end.value, seek.progress)
                WeekWidgetProvider.updateAll(this@SettingsActivity)
                finish()
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(24) })

        setContentView(ScrollView(this).apply { addView(col) })
    }
}
