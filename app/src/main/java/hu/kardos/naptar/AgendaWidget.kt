package hu.kardos.naptar

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import java.time.LocalDate

/** Napirend (lista) widget. */
class AgendaWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        for (id in ids) update(ctx, mgr, id)
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        if (intent.action == ACTION_REFRESH) updateAll(ctx)
    }

    companion object {
        const val ACTION_REFRESH = "hu.kardos.naptar.AGENDA_REFRESH"

        fun updateAll(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, AgendaWidgetProvider::class.java))
            for (id in ids) update(ctx, mgr, id)
            if (ids.isNotEmpty()) {
                @Suppress("DEPRECATION")
                mgr.notifyAppWidgetViewDataChanged(ids, R.id.ag_list)
            }
        }

        fun update(ctx: Context, mgr: AppWidgetManager, id: Int) {
            val rv = RemoteViews(ctx.packageName, R.layout.widget_agenda)
            val today = LocalDate.now()
            rv.setTextViewText(R.id.ag_title, "Napirend · " + EventEditActivity.fmtDate(today))
            rv.setInt(R.id.ag_root, "setBackgroundColor", Color.argb(Prefs.bgAlpha(ctx), 0, 0, 0))

            val svc = Intent(ctx, AgendaService::class.java)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            svc.data = Uri.parse(svc.toUri(Intent.URI_INTENT_SCHEME))
            @Suppress("DEPRECATION")
            rv.setRemoteAdapter(R.id.ag_list, svc)
            rv.setEmptyView(R.id.ag_list, R.id.ag_empty)

            val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val template = PendingIntent.getActivity(
                ctx, 7000 + id, Intent(ctx, EventEditActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or mutable
            )
            rv.setPendingIntentTemplate(R.id.ag_list, template)

            rv.setOnClickPendingIntent(
                R.id.ag_add,
                PendingIntent.getActivity(
                    ctx, 7100 + id, EventEditActivity.newIntent(ctx, null),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            rv.setOnClickPendingIntent(
                R.id.ag_refresh,
                PendingIntent.getBroadcast(
                    ctx, 7200 + id,
                    Intent(ctx, AgendaWidgetProvider::class.java).setAction(ACTION_REFRESH),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            rv.setOnClickPendingIntent(
                R.id.ag_title,
                PendingIntent.getActivity(
                    ctx, 7300 + id, Intent(ctx, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            try {
                mgr.updateAppWidget(id, rv)
            } catch (e: Exception) {
            }
        }
    }
}

class AgendaService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory = AgendaFactory(applicationContext)
}

private class AgendaFactory(private val ctx: Context) : RemoteViewsService.RemoteViewsFactory {

    private sealed class Row {
        class Day(val date: LocalDate) : Row()
        class Item(val ev: Ev, val date: LocalDate) : Row()
    }

    private var rows: List<Row> = emptyList()

    override fun onCreate() {}

    override fun onDataSetChanged() {
        val today = LocalDate.now()
        val evs = CalendarRepo.events(ctx, today, today.plusDays(30))
        val out = mutableListOf<Row>()
        for (i in 0 until 30) {
            val day = today.plusDays(i.toLong())
            val list = evs.filter { !day.isBefore(it.startDate) && !day.isAfter(it.endDate) }
            if (list.isEmpty()) continue
            out += Row.Day(day)
            for (ev in list) out += Row.Item(ev, day)
            if (out.size > 150) break
        }
        rows = out
    }

    override fun onDestroy() {}

    override fun getCount(): Int = rows.size

    override fun getViewAt(position: Int): RemoteViews {
        val today = LocalDate.now()
        return when (val r = rows.getOrNull(position)) {
            is Row.Day -> RemoteViews(ctx.packageName, R.layout.agenda_day).apply {
                val diff = java.time.temporal.ChronoUnit.DAYS.between(today, r.date)
                val rel = when (diff) {
                    0L -> "Ma · "
                    1L -> "Holnap · "
                    else -> ""
                }
                setTextViewText(R.id.ag_day, rel + Hu.daysLong[r.date.dayOfWeek.value - 1] + ", " +
                    Hu.months[r.date.monthValue - 1] + " " + r.date.dayOfMonth + ".")
                setOnClickFillInIntent(R.id.ag_day, Intent().putExtra(EventEditActivity.EXTRA_DAY, r.date.toEpochDay()))
            }
            is Row.Item -> RemoteViews(ctx.packageName, R.layout.agenda_item).apply {
                val ev = r.ev
                setInt(R.id.ag_bar, "setBackgroundColor", ev.color)
                val time = when {
                    ev.allDay -> "egész nap"
                    ev.startDate != r.date && ev.endTime.toLocalDate() != r.date -> "egész nap"
                    ev.startDate != r.date -> "– " + String.format("%02d:%02d", ev.endTime.hour, ev.endTime.minute)
                    else -> String.format("%02d:%02d", ev.startTime.hour, ev.startTime.minute)
                }
                setTextViewText(R.id.ag_time, time)
                setTextViewText(R.id.ag_text, ev.title)
                setOnClickFillInIntent(
                    R.id.ag_item,
                    Intent()
                        .putExtra(EventEditActivity.EXTRA_EVENT_ID, ev.id)
                        .putExtra(EventEditActivity.EXTRA_BEGIN, ev.begin)
                        .putExtra(EventEditActivity.EXTRA_END, ev.end)
                )
            }
            null -> RemoteViews(ctx.packageName, R.layout.agenda_day)
        }
    }

    override fun getLoadingView(): RemoteViews? = null
    override fun getViewTypeCount(): Int = 2
    override fun getItemId(position: Int): Long = position.toLong()
    override fun hasStableIds(): Boolean = false
}
