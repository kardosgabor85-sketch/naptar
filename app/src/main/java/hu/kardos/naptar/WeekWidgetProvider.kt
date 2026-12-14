package hu.kardos.naptar

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.RemoteViews
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.IsoFields
import java.time.temporal.TemporalAdjusters

class WeekWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        for (id in ids) update(ctx, mgr, id)
        CalendarChangeJob.schedule(ctx)
    }

    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, newOptions: Bundle) {
        update(ctx, mgr, id)
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        val mgr = AppWidgetManager.getInstance(ctx)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        when (intent.action) {
            ACTION_PREV -> {
                Prefs.setWeekOffset(ctx, id, Prefs.weekOffset(ctx, id) - 1); update(ctx, mgr, id)
            }
            ACTION_NEXT -> {
                Prefs.setWeekOffset(ctx, id, Prefs.weekOffset(ctx, id) + 1); update(ctx, mgr, id)
            }
            ACTION_REFRESH -> {
                Prefs.setWeekOffset(ctx, id, 0); update(ctx, mgr, id)
            }
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> updateAll(ctx)
        }
    }

    companion object {
        const val ACTION_PREV = "hu.kardos.naptar.PREV"
        const val ACTION_NEXT = "hu.kardos.naptar.NEXT"
        const val ACTION_REFRESH = "hu.kardos.naptar.REFRESH"
        private val DAY_IDS = intArrayOf(R.id.day0, R.id.day1, R.id.day2, R.id.day3, R.id.day4, R.id.day5, R.id.day6)

        fun updateAll(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, WeekWidgetProvider::class.java))
            for (id in ids) update(ctx, mgr, id)
            AgendaWidgetProvider.updateAll(ctx)
        }

        fun update(ctx: Context, mgr: AppWidgetManager, id: Int) {
            if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return
            val rv = RemoteViews(ctx.packageName, R.layout.widget_week)
            val offset = Prefs.weekOffset(ctx, id)
            val weekStart = LocalDate.now().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                .plusWeeks(offset.toLong())
            val mid = weekStart.plusDays(3)

            // fejléc
            val t = SpannableStringBuilder(Hu.months[mid.monthValue - 1])
            val yStart = t.length
            t.append(" ").append(mid.year.toString())
            t.setSpan(ForegroundColorSpan(0xFFAAAAAA.toInt()), yStart, t.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            rv.setTextViewText(R.id.title, t)
            rv.setTextViewText(R.id.week, "Hét " + weekStart.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR))
            rv.setInt(R.id.root, "setBackgroundColor", Color.argb(Prefs.bgAlpha(ctx), 0, 0, 0))

            if (!CalendarRepo.hasPermission(ctx)) {
                rv.setViewVisibility(R.id.msg, View.VISIBLE)
                rv.setTextViewText(R.id.msg, "Nyisd meg a Naptár appot, és engedélyezd a naptár elérését.")
                rv.setViewVisibility(R.id.cols, View.GONE)
                rv.setOnClickPendingIntent(R.id.msg, openApp(ctx, id, null, 99))
            } else {
                rv.setViewVisibility(R.id.msg, View.GONE)
                rv.setViewVisibility(R.id.cols, View.VISIBLE)
                val opts = mgr.getAppWidgetOptions(id)
                var wDp = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
                var hDp = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
                if (wDp <= 0) wDp = 340
                if (hDp <= 0) hDp = 420
                val gridHDp = (hDp - 8 - 48 - 34).coerceAtLeast(120)
                val gridWDp = (wDp - 8).coerceAtLeast(150)

                val evs = CalendarRepo.events(ctx, weekStart, weekStart.plusDays(7))
                val sh = Prefs.startHour(ctx)
                val eh = Prefs.endHour(ctx).coerceAtLeast(sh + 1)
                var density = ctx.resources.displayMetrics.density
                if (gridWDp * density > 1300) density = 1300f / gridWDp
                var ok = false
                var tries = 0
                while (!ok && tries < 3) {
                    try {
                        val bmp = WeekRenderer.render(
                            (gridWDp * density).toInt(), (gridHDp * density).toInt(), density,
                            weekStart, evs, sh, eh, WidgetStyle.load(ctx)
                        )
                        rv.setImageViewBitmap(R.id.grid, bmp)
                        ok = true
                    } catch (e: Throwable) {
                        density *= 0.6f
                        tries++
                    }
                }
                for (i in 0..6) {
                    rv.setOnClickPendingIntent(DAY_IDS[i], openApp(ctx, id, weekStart.plusDays(i.toLong()), i))
                }
            }

            rv.setOnClickPendingIntent(R.id.title_box, openApp(ctx, id, null, 9))
            rv.setOnClickPendingIntent(
                R.id.btn_add,
                PendingIntent.getActivity(
                    ctx, id * 100 + 50, EventEditActivity.newIntent(ctx, null),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            rv.setOnClickPendingIntent(R.id.btn_refresh, broadcast(ctx, id, ACTION_REFRESH, 51))
            rv.setOnClickPendingIntent(R.id.btn_prev, broadcast(ctx, id, ACTION_PREV, 52))
            rv.setOnClickPendingIntent(R.id.btn_next, broadcast(ctx, id, ACTION_NEXT, 53))
            rv.setOnClickPendingIntent(
                R.id.btn_settings,
                PendingIntent.getActivity(
                    ctx, id * 100 + 54, Intent(ctx, SettingsActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )

            try {
                mgr.updateAppWidget(id, rv)
            } catch (e: Exception) {
            }
        }

        private fun broadcast(ctx: Context, id: Int, action: String, code: Int): PendingIntent {
            val i = Intent(ctx, WeekWidgetProvider::class.java)
                .setAction(action)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            return PendingIntent.getBroadcast(
                ctx, id * 100 + code, i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun openApp(ctx: Context, id: Int, day: LocalDate?, code: Int): PendingIntent {
            val i = Intent(ctx, MainActivity::class.java)
                .setData(Uri.parse("naptar://w/$id/$code"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (day != null) i.putExtra(MainActivity.EXTRA_DAY, day.toEpochDay())
            return PendingIntent.getActivity(
                ctx, id * 100 + code, i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
