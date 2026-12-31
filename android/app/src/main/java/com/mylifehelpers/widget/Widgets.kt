package com.mylifehelpers.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.widget.RemoteViews
import java.time.LocalDate
import java.time.ZoneId

/** What the widgets share. */
object Widgets {
    const val ACTION_LOG = "com.mylifehelpers.widget.LOG"
    const val ACTION_UNDO = "com.mylifehelpers.widget.UNDO"
    const val ACTION_NEW_DAY = "com.mylifehelpers.widget.NEW_DAY"
    const val EXTRA_SERIES = "series"
    const val EXTRA_AMOUNT = "amount"
    const val EXTRA_CONFIRM = "confirm"
    val DARK = 0xFF141518.toInt()

    private const val IMMUTABLE = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

    fun any(context: Context) = AppWidgetManager.getInstance(context).run {
        listOf(LogWidget::class.java, QuickWidget::class.java, TodoWidget::class.java).any { getAppWidgetIds(ComponentName(context, it)).isNotEmpty() }
    }

    fun renderAll(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val single = manager.getAppWidgetIds(ComponentName(context, LogWidget::class.java))
        val quick = manager.getAppWidgetIds(ComponentName(context, QuickWidget::class.java))
        val todo = manager.getAppWidgetIds(ComponentName(context, TodoWidget::class.java))
        single.forEach { manager.updateAppWidget(it, LogWidget.render(context, it)) }
        quick.forEach { manager.updateAppWidget(it, QuickWidget.render(context)) }
        if (todo.isNotEmpty()) manager.updateAppWidget(todo, TodoWidget.render(context))
        if (single.isEmpty() && quick.isEmpty() && todo.isEmpty()) return

        // Totals start again at midnight, and "today" is another day.
        val midnight = LocalDate.now().plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val alarms = context.getSystemService(AlarmManager::class.java)
        val newDay = broadcast(context, ACTION_NEW_DAY)
        // Exact, because Android may delay a normal alarm by an hour.
        if (alarms.canScheduleExactAlarms()) alarms.setExact(AlarmManager.RTC, midnight + 1000, newDay)
        else alarms.set(AlarmManager.RTC, midnight + 1000, newDay)
    }

    // The data URI makes each button's intent distinct; extras alone would not.
    private fun Intent.forSeries(seriesId: String, amount: Double) =
        setData(Uri.Builder().scheme("widget").authority("log").appendPath(seriesId).appendPath("$amount").build())
            .putExtra(EXTRA_SERIES, seriesId).putExtra(EXTRA_AMOUNT, amount)

    fun broadcast(context: Context, action: String, seriesId: String = "", amount: Double = 0.0, confirm: Boolean = false): PendingIntent =
        PendingIntent.getBroadcast(context, if (confirm) 1 else 0,
            Intent(context, LogWidget::class.java).setAction(action).forSeries(seriesId, amount).putExtra(EXTRA_CONFIRM, confirm)
                // Without this Android may hold a tap back while it is busy or the app is cached.
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND), IMMUTABLE)

    /** Opens the "how much, what time" window. An [amount] of 0 means it was not chosen yet. */
    fun ask(context: Context, seriesId: String, amount: Double = 0.0): PendingIntent =
        PendingIntent.getActivity(context, 0, Intent(context, EntryActivity::class.java).forSeries(seriesId, amount)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK), IMMUTABLE)

    fun tint(views: RemoteViews, id: Int, color: Int, strength: Float) =
        views.setColorInt(id, "setColorFilter", mix(color, Color.WHITE, strength), mix(color, DARK, strength))

    fun mix(color: Int, base: Int, strength: Float): Int {
        fun channel(of: (Int) -> Int) = (of(color) * strength + of(base) * (1 - strength)).toInt()
        return Color.rgb(channel(Color::red), channel(Color::green), channel(Color::blue))
    }
}
