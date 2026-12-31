package com.mylifehelpers.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.view.View
import android.widget.RemoteViews
import java.time.LocalDate
import kotlin.concurrent.thread

/** Card bills and to-dos in one list. A tap on a circle marks one paid or done, another tap takes it back. */
class TodoWidget : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_TAP) return super.onReceive(context, intent)
        intent.getStringExtra(EXTRA_PATH)?.let { return context.startActivity(MainActivity.intent(context, it)) }

        val store = Store.get(context)
        val key = intent.getStringExtra(EXTRA_KEY) ?: return
        val done = intent.getBooleanExtra(EXTRA_DONE, false)
        val id = key.substringAfter(':')
        if (!store.signedIn) return
        when (key.substringBefore(':')) {
            "task" -> store.setTaskDone(id, done)
            "bill" -> store.setPaid(id, Store.today(), done)
            "missing" -> Bills(store.config, store.bills).missing(LocalDate.now()).find { it.cardId == id }?.let(store::payMissing)
        }
        Widgets.renderAll(context)
        SyncJob.schedule(context)
        if (key.startsWith("task:")) return
        // A reminder of this bill goes away, or comes back tomorrow.
        val pending = goAsync()
        thread {
            try { Reminders.update(context) } finally { pending.finish() }
        }
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        Widgets.renderAll(context)
        SyncJob.schedule(context)
        SyncJob.keepUp(context)
    }

    override fun onDisabled(context: Context) = SyncJob.keepUp(context)

    companion object {
        private const val ACTION_TAP = "com.mylifehelpers.widget.TODO"
        private const val EXTRA_KEY = "key"
        private const val EXTRA_DONE = "done"
        private const val EXTRA_PATH = "path"
        private const val MAX_ROWS = 60 // Android limits the size of a widget

        fun render(context: Context): RemoteViews {
            val store = Store.get(context)
            val views = RemoteViews(context.packageName, R.layout.todo_widget)
            val rows = if (store.signedIn) TodoRows.build(store.config, store.bills, store.tasks, LocalDate.now()) else emptyList()
            val open = rows.count { it is TodoRow.Item && !it.done }

            views.setTextViewText(R.id.todo_title, when {
                !store.signedIn -> "Bills and to-do"
                open == 0 -> "All done"
                else -> "$open to do"
            })
            views.setViewVisibility(R.id.todo_add, if (store.signedIn) View.VISIBLE else View.GONE)
            views.setOnClickPendingIntent(R.id.todo_add, PendingIntent.getActivity(context, 0,
                Intent(context, TaskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            views.setOnClickPendingIntent(android.R.id.background, Reminders.openApp(context, "/home"))

            views.setViewVisibility(R.id.todo_list, if (rows.isEmpty()) View.GONE else View.VISIBLE)
            views.setViewVisibility(R.id.todo_message, if (rows.isEmpty()) View.VISIBLE else View.GONE)
            views.setTextViewText(R.id.todo_message, if (store.signedIn) "Nothing to pay or do" else "Tap to log in")

            // Mutable, because each row fills in what it stands for.
            views.setPendingIntentTemplate(R.id.todo_list, PendingIntent.getBroadcast(context, 0,
                Intent(context, TodoWidget::class.java).setAction(ACTION_TAP).addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE))
            val items = RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(2)
            rows.take(MAX_ROWS).forEach { row ->
                when (row) {
                    is TodoRow.Heading -> items.addItem(row.title.hashCode().toLong(), heading(context, row))
                    is TodoRow.Item -> items.addItem(row.key.hashCode().toLong(), item(context, row))
                }
            }
            views.setRemoteAdapter(R.id.todo_list, items.build())
            return views
        }

        private fun heading(context: Context, row: TodoRow.Heading) =
            RemoteViews(context.packageName, R.layout.todo_heading).apply { setTextViewText(R.id.heading, row.title) }

        private fun item(context: Context, row: TodoRow.Item) = RemoteViews(context.packageName, R.layout.todo_row).apply {
            val bill = !row.key.startsWith("task:")
            setTextViewText(R.id.row_title, if (row.star) "★ ${row.title}" else row.title)
            setTextViewText(R.id.row_amount, row.amount)
            setViewVisibility(R.id.row_amount, if (row.amount.isEmpty()) View.GONE else View.VISIBLE)
            setTextViewText(R.id.row_date, row.date)
            setViewVisibility(R.id.row_date, if (row.date.isEmpty()) View.GONE else View.VISIBLE)
            // Android reuses rows, so everything that can differ is set every time.
            val strike = if (row.done) Paint.STRIKE_THRU_TEXT_FLAG else 0
            setInt(R.id.row_title, "setPaintFlags", Paint.ANTI_ALIAS_FLAG or strike)
            for (text in listOf(R.id.row_title, R.id.row_amount)) setColor(text, "setTextColor", if (row.done) R.color.muted else R.color.ink)
            setColor(R.id.row_date, "setTextColor", if (row.urgent) R.color.error else R.color.muted)
            setImageViewResource(R.id.row_tick, if (row.done) R.drawable.ic_ticked else R.drawable.ic_untick)
            setContentDescription(R.id.row_tick, when {
                row.done -> "Undo ${row.title}"
                bill -> "Mark ${row.title} bill paid"
                else -> "Mark ${row.title} done"
            })
            setOnClickFillInIntent(R.id.row_tick, Intent().putExtra(EXTRA_KEY, row.key).putExtra(EXTRA_DONE, !row.done))
            setOnClickFillInIntent(R.id.row_text, Intent().putExtra(EXTRA_PATH, if (bill) "/cards" else "/tasks"))
        }
    }
}
