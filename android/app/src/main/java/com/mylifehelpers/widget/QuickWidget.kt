package com.mylifehelpers.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.view.View
import android.widget.RemoteViews

/** Up to eight buttons, chosen in Settings. A tap logs at once, or asks first if the series is set to. */
class QuickWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        Widgets.renderAll(context)
        SyncJob.schedule(context)
        SyncJob.keepUp(context)
    }

    override fun onDisabled(context: Context) = SyncJob.keepUp(context)

    companion object {
        fun render(context: Context): RemoteViews {
            val store = Store.get(context)
            val views = RemoteViews(context.packageName, R.layout.quick_widget)
            views.setOnClickPendingIntent(android.R.id.background, Reminders.openApp(context, "/home"))

            val buttons = store.quickButtons()
            val empty = buttons.all { it == null }
            views.setViewVisibility(R.id.quick_message, if (empty) View.VISIBLE else View.GONE)
            if (empty) views.setTextViewText(R.id.quick_message, if (store.signedIn) "Tap to add something to log" else "Tap to log in")

            // Up to four buttons use one row; more use two.
            listOf(R.id.quick_row1 to buttons.take(4), R.id.quick_row2 to buttons.drop(4)).forEach { (row, cells) ->
                views.removeAllViews(row)
                val shown = cells.any { it != null }
                views.setViewVisibility(row, if (shown) View.VISIBLE else View.GONE)
                if (shown) (0 until 4).forEach { views.addView(row, cell(context, store, cells.getOrNull(it))) }
            }
            return views
        }

        private fun cell(context: Context, store: Store, series: Series?): RemoteViews {
            val cell = RemoteViews(context.packageName, R.layout.quick_cell)
            if (series == null) {
                cell.setViewVisibility(R.id.cell, View.INVISIBLE) // keeps the other buttons in place
                return cell
            }
            val total = store.totalToday(series.id)
            cell.setTextViewText(R.id.cell_top, if (total > 0) "${series.emoji} ${number(total)}" else series.emoji)
            cell.setTextViewText(R.id.cell_name, series.name)
            Widgets.tint(cell, R.id.cell_tint, series.color, if (total > 0) 0.42f else 0.16f)
            cell.setContentDescription(R.id.cell, "Log ${series.name}, ${series.format(total)} today")
            cell.setOnClickPendingIntent(R.id.cell,
                if (series.askAmount || series.askTime) Widgets.ask(context, series.id)
                else Widgets.broadcast(context, Widgets.ACTION_LOG, series.id, series.amounts.first(), confirm = true))
            return cell
        }
    }
}
