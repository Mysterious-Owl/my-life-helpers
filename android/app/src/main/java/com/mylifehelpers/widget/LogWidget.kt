package com.mylifehelpers.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.view.View
import android.widget.RemoteViews
import android.widget.Toast

/** One series with its total, goal and up to three amounts. Also receives the taps of both widgets. */
class LogWidget : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        val store = Store.get(context)
        val seriesId = intent.getStringExtra(Widgets.EXTRA_SERIES).orEmpty()
        when (intent.action) {
            Widgets.ACTION_LOG -> if (store.signedIn) {
                val amount = intent.getDoubleExtra(Widgets.EXTRA_AMOUNT, 0.0)
                store.log(seriesId, amount)
                if (intent.getBooleanExtra(Widgets.EXTRA_CONFIRM, false)) {
                    store.series().find { it.id == seriesId }?.let {
                        Toast.makeText(context, "${it.title}: ${it.format(amount)} logged", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            Widgets.ACTION_UNDO -> store.undo(seriesId)
            Widgets.ACTION_NEW_DAY -> Unit
            else -> return super.onReceive(context, intent)
        }
        Widgets.renderAll(context)
        SyncJob.schedule(context)
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        Widgets.renderAll(context)
        SyncJob.schedule(context)
        SyncJob.keepUp(context)
    }

    override fun onDisabled(context: Context) = SyncJob.keepUp(context)

    override fun onDeleted(context: Context, ids: IntArray) = ids.forEach(Store.get(context)::removeWidget)

    companion object {
        private fun openSetup(context: Context, widgetId: Int): PendingIntent {
            val intent = Intent(context, WidgetSetupActivity::class.java)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            return PendingIntent.getActivity(context, widgetId, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }

        fun render(context: Context, widgetId: Int, chosen: Series? = null): RemoteViews {
            val store = Store.get(context)
            val views = RemoteViews(context.packageName, R.layout.widget)
            val series = chosen ?: store.series().find { it.id == store.widgetSeries(widgetId) }

            if (series == null) {
                views.setTextViewText(R.id.name, if (store.signedIn) "Tap to choose a series" else "Tap to log in")
                views.setTextViewText(R.id.total, "")
                views.setTextViewText(R.id.target, "")
                views.setViewVisibility(R.id.chips, View.GONE)
                views.setViewVisibility(R.id.undo, View.GONE)
                views.setInt(R.id.liquid, "setImageLevel", 0)
                views.setOnClickPendingIntent(android.R.id.background,
                    if (store.signedIn) openSetup(context, widgetId) else Reminders.openApp(context, "/home"))
                return views
            }

            val total = store.totalToday(series.id)
            val offline = context.getSystemService(ConnectivityManager::class.java).activeNetwork == null
            views.setTextViewText(R.id.name, series.title)
            views.setTextViewText(R.id.total, number(total))
            views.setTextViewText(R.id.target, when {
                offline && store.queue().isNotEmpty() -> "saved, will sync later"
                series.goal > 0 && total >= series.goal -> "goal reached"
                series.goal > 0 -> "of ${series.format(series.goal)}"
                else -> series.unit.ifEmpty { "times" }
            })

            Widgets.tint(views, R.id.tint, series.color, 0.16f)
            Widgets.tint(views, R.id.liquid, series.color, 0.42f)
            val level = if (series.goal > 0) (total / series.goal * 10_000).toInt().coerceIn(0, 10_000) else 0
            views.setInt(R.id.liquid, "setImageLevel", level)

            views.setViewVisibility(R.id.chips, View.VISIBLE)
            listOf(R.id.chip1, R.id.chip2, R.id.chip3).forEachIndexed { i, chip ->
                val amount = series.amounts.getOrNull(i)
                views.setViewVisibility(chip, if (amount == null) View.GONE else View.VISIBLE)
                if (amount != null) {
                    views.setTextViewText(chip, "+${series.format(amount)}")
                    views.setOnClickPendingIntent(chip,
                        if (series.askTime) Widgets.ask(context, series.id, amount)
                        else Widgets.broadcast(context, Widgets.ACTION_LOG, series.id, amount))
                }
            }
            views.setViewVisibility(R.id.undo, if (store.canUndo(series.id)) View.VISIBLE else View.GONE)
            views.setOnClickPendingIntent(R.id.undo, Widgets.broadcast(context, Widgets.ACTION_UNDO, series.id))
            views.setOnClickPendingIntent(android.R.id.background, Reminders.openApp(context, "/home"))
            return views
        }
    }
}
