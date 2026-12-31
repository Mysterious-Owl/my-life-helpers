package com.mylifehelpers.widget

import android.app.Activity
import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import java.time.LocalDate
import java.time.ZoneId

/** What every widget does when it is added, updated or removed. */
abstract class Widget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        Widgets.changed(context)
        SyncJob.keepUp(context)
    }

    override fun onDeleted(context: Context, ids: IntArray) = ids.forEach(Store.get(context)::removeWidget)

    override fun onDisabled(context: Context) = SyncJob.keepUp(context)
}

/** What the widgets share. */
object Widgets {
    const val ACTION_LOG = "com.mylifehelpers.widget.LOG"
    const val ACTION_UNDO = "com.mylifehelpers.widget.UNDO"
    const val ACTION_NEW_DAY = "com.mylifehelpers.widget.NEW_DAY"
    const val EXTRA_SERIES = "series"
    const val EXTRA_AMOUNT = "amount"
    const val EXTRA_CONFIRM = "confirm"
    val DARK = 0xFF141518.toInt()

    const val IMMUTABLE = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

    /** For the small windows a widget opens: each time a new one, apart from the app itself. */
    const val WINDOW = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK

    /** The names that the website uses in window.LifeHelpers.addWidget. */
    val KINDS: Map<String, Class<out Widget>> = mapOf(
        "bills" to BillsWidget::class.java, "todo" to TodoWidget::class.java,
        "quick" to QuickWidget::class.java, "single" to LogWidget::class.java)

    fun any(context: Context) = AppWidgetManager.getInstance(context).run {
        KINDS.values.any { getAppWidgetIds(ComponentName(context, it)).isNotEmpty() }
    }

    /** A picture of the widget with the person's own data. Needs the main thread. */
    fun preview(activity: Activity, kind: String): Bitmap {
        val (views, width, height) = when (kind) {
            "bills" -> Triple(ListWidget.render(activity, ListWidget.Kind.BILLS, AppWidgetManager.INVALID_APPWIDGET_ID), 320, 260)
            "todo" -> Triple(ListWidget.render(activity, ListWidget.Kind.TODO, AppWidgetManager.INVALID_APPWIDGET_ID), 320, 210)
            "quick" -> Triple(QuickWidget.render(activity), 340, 150)
            else -> Triple(LogWidget.render(activity, AppWidgetManager.INVALID_APPWIDGET_ID, Store.get(activity).series().firstOrNull()), 250, 150)
        }
        val host = AppWidgetHostView(activity) // Android fills lists only inside one of these
        host.setPadding(0, 0, 0, 0)
        host.addView(views.apply(activity, host), FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val density = activity.resources.displayMetrics.density
        val bitmap = Bitmap.createBitmap((width * density).toInt(), (height * density).toInt(), Bitmap.Config.ARGB_8888)
        host.measure(View.MeasureSpec.makeMeasureSpec(bitmap.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(bitmap.height, View.MeasureSpec.EXACTLY))
        host.layout(0, 0, bitmap.width, bitmap.height)
        host.draw(Canvas(bitmap))
        return bitmap
    }

    /** After a tap: shows it at once, then sends it. */
    fun changed(context: Context) {
        renderAll(context)
        SyncJob.schedule(context)
    }

    fun renderAll(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        var any = false
        fun show(widget: Class<out Widget>, render: (Int) -> RemoteViews) =
            manager.getAppWidgetIds(ComponentName(context, widget)).forEach {
                manager.updateAppWidget(it, render(it))
                any = true
            }
        show(LogWidget::class.java) { LogWidget.render(context, it) }
        show(QuickWidget::class.java) { QuickWidget.render(context) }
        for (kind in ListWidget.Kind.entries) show(kind.widget) { ListWidget.render(context, kind, it) }
        if (!any) return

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
            .addFlags(WINDOW), IMMUTABLE)

    fun tint(views: RemoteViews, id: Int, color: Int, strength: Float) =
        views.setColorInt(id, "setColorFilter", mix(color, Color.WHITE, strength), mix(color, DARK, strength))

    fun mix(color: Int, base: Int, strength: Float): Int {
        fun channel(of: (Int) -> Int) = (of(color) * strength + of(base) * (1 - strength)).toInt()
        return Color.rgb(channel(Color::red), channel(Color::green), channel(Color::blue))
    }
}
