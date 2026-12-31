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

/** Card bills by how soon they have to be paid. */
class BillsWidget : ListWidget(Kind.BILLS)

/** The to-do list. */
class TodoWidget : ListWidget(Kind.TODO)

/** What both share: a list where a tap on a circle marks one paid or done, and another tap takes it back. */
abstract class ListWidget(private val kind: Kind) : AppWidgetProvider() {
    enum class Kind(val widget: Class<out ListWidget>, val path: String) {
        BILLS(BillsWidget::class.java, "/cards"), TODO(TodoWidget::class.java, "/tasks")
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_TAP) return super.onReceive(context, intent)
        intent.getStringExtra(EXTRA_PATH)?.let {
            return context.startActivity(if (it == NEW_TASK) newTask(context, intent.getStringExtra(TaskActivity.EXTRA_LIST)) else MainActivity.intent(context, it))
        }
        val store = Store.get(context)
        if (intent.hasExtra(EXTRA_FOLD)) {
            store.setShowDone(kind.name, !intent.getBooleanExtra(EXTRA_FOLD, true))
            return Widgets.renderAll(context)
        }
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

    override fun onDeleted(context: Context, ids: IntArray) = ids.forEach(Store.get(context)::removeWidget)

    override fun onDisabled(context: Context) = SyncJob.keepUp(context)

    companion object {
        private const val ACTION_TAP = "com.mylifehelpers.widget.TODO"
        private const val EXTRA_KEY = "key"
        private const val EXTRA_DONE = "done"
        private const val EXTRA_PATH = "path"
        private const val EXTRA_FOLD = "fold"
        private const val NEW_TASK = "new-task"
        private const val MAX_ROWS = 60 // Android limits the size of a widget

        private const val WINDOW = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        private const val IMMUTABLE = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        private fun newTask(context: Context, list: String?) =
            Intent(context, TaskActivity::class.java).addFlags(WINDOW).putExtra(TaskActivity.EXTRA_LIST, list)

        fun render(context: Context, kind: Kind, widgetId: Int): RemoteViews {
            val store = Store.get(context)
            val today = LocalDate.now()
            val showDone = store.showDone(kind.name)
            val list = store.widgetList(widgetId)
            val content = when {
                !store.signedIn -> WidgetContent(if (kind == Kind.BILLS) "Card bills" else "To-do", "", emptyList())
                kind == Kind.BILLS -> BillRows.build(store.config, store.bills, today, showDone)
                else -> TodoRows.build(store.tasks, store.taskLists, list, today, showDone)
            }
            val views = RemoteViews(context.packageName, R.layout.list_widget)
            views.setTextViewText(R.id.list_title, content.title)
            views.setText(R.id.list_summary, content.summary)
            views.setViewVisibility(R.id.list_add, if (store.signedIn && kind == Kind.TODO) View.VISIBLE else View.GONE)
            views.setOnClickPendingIntent(R.id.list_add, PendingIntent.getActivity(context, widgetId, newTask(context, list), IMMUTABLE))
            views.setOnClickPendingIntent(android.R.id.background, Reminders.openApp(context, if (store.signedIn) kind.path else "/home"))

            // With more than one list, the title opens the choice of lists.
            val choice = store.signedIn && kind == Kind.TODO && TodoRows.lists(store.taskLists).size > 1
            views.setViewVisibility(R.id.list_choose, if (choice) View.VISIBLE else View.GONE)
            views.setOnClickPendingIntent(R.id.list_head, if (!choice) Reminders.openApp(context, if (store.signedIn) kind.path else "/home")
                else PendingIntent.getActivity(context, widgetId, Intent(context, ChooseListActivity::class.java).addFlags(WINDOW)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId), IMMUTABLE))

            val rows = content.rows.take(MAX_ROWS)
            views.setViewVisibility(R.id.list, if (rows.isEmpty()) View.GONE else View.VISIBLE)
            views.setViewVisibility(R.id.list_message, if (store.signedIn) View.GONE else View.VISIBLE)

            // Mutable, because each row fills in what it stands for.
            views.setPendingIntentTemplate(R.id.list, PendingIntent.getBroadcast(context, 0,
                Intent(context, kind.widget).setAction(ACTION_TAP).addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE))
            val items = RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(3)
            rows.forEachIndexed { i, row ->
                // The rows of a section form one block with round corners.
                val first = rows.getOrNull(i - 1).let { it == null || it is WidgetRow.Heading }
                val last = rows.getOrNull(i + 1).let { it == null || it is WidgetRow.Heading }
                val block = when {
                    first && last -> R.drawable.block_single
                    first -> R.drawable.block_top
                    last -> R.drawable.block_bottom
                    else -> R.drawable.block_middle
                }
                when (row) {
                    is WidgetRow.Heading -> items.addItem((row.title + row.path).hashCode().toLong(), heading(context, kind, row))
                    is WidgetRow.Item -> items.addItem(row.key.hashCode().toLong(), item(context, row, block))
                    is WidgetRow.NewTask -> items.addItem(1, newTaskRow(context, row, block, list))
                }
            }
            views.setRemoteAdapter(R.id.list, items.build())
            return views
        }

        // Android reuses rows, so everything that can differ is set every time.
        private fun RemoteViews.setText(id: Int, text: CharSequence) {
            setTextViewText(id, text)
            setViewVisibility(id, if (text.isEmpty()) View.GONE else View.VISIBLE)
        }

        private fun color(tone: Tone?, normal: Int) = when (tone) {
            Tone.LATE -> R.color.error
            Tone.GRACE -> R.color.grace
            else -> normal
        }

        private fun heading(context: Context, kind: Kind, row: WidgetRow.Heading) = RemoteViews(context.packageName, R.layout.list_heading).apply {
            setTextViewText(R.id.heading, row.title)
            setTextViewText(R.id.heading_note, row.note)
            for (text in listOf(R.id.heading, R.id.heading_note)) setColor(text, "setTextColor", color(row.tone, R.color.muted))
            setViewVisibility(R.id.heading_arrow, if (row.folded == null) View.GONE else View.VISIBLE)
            setImageViewResource(R.id.heading_arrow, if (row.folded == true) R.drawable.ic_down else R.drawable.ic_up)
            setContentDescription(R.id.heading_arrow, if (row.folded == true) "Show" else "Hide")
            setOnClickFillInIntent(R.id.heading_row,
                if (row.folded != null) Intent().putExtra(EXTRA_FOLD, !row.folded) else Intent().putExtra(EXTRA_PATH, row.path ?: kind.path))
        }

        private fun newTaskRow(context: Context, row: WidgetRow.NewTask, block: Int, list: String?) = RemoteViews(context.packageName, R.layout.list_new).apply {
            setInt(R.id.link, "setBackgroundResource", block)
            setTextViewText(R.id.link, row.title)
            setOnClickFillInIntent(R.id.link, Intent().putExtra(EXTRA_PATH, NEW_TASK).putExtra(TaskActivity.EXTRA_LIST, list))
        }

        private fun item(context: Context, row: WidgetRow.Item, block: Int) = RemoteViews(context.packageName, R.layout.list_row).apply {
            val bill = !row.key.startsWith("task:")
            setInt(R.id.row, "setBackgroundResource", block)
            setTextViewText(R.id.row_title, row.title)
            setInt(R.id.row_title, "setPaintFlags", Paint.ANTI_ALIAS_FLAG or if (row.done) Paint.STRIKE_THRU_TEXT_FLAG else 0)
            setColor(R.id.row_title, "setTextColor", if (row.done) R.color.muted else R.color.ink)
            setText(R.id.row_details, row.details)
            setText(R.id.row_time, row.time)
            setColor(R.id.row_time, "setTextColor", color(row.tone, R.color.ink))
            setViewVisibility(R.id.row_star, if (row.star) View.VISIBLE else View.GONE)
            setImageViewResource(R.id.row_tick, when {
                row.done -> R.drawable.ic_ticked
                row.tone == Tone.LATE -> R.drawable.ic_untick_late
                row.tone == Tone.GRACE -> R.drawable.ic_untick_grace
                else -> R.drawable.ic_untick
            })
            setContentDescription(R.id.row_tick, when {
                row.done -> "Undo ${row.title}"
                bill -> "Mark ${row.title} bill paid"
                else -> "Mark ${row.title} done"
            })
            setOnClickFillInIntent(R.id.row_tick, Intent().putExtra(EXTRA_KEY, row.key).putExtra(EXTRA_DONE, !row.done))
            setOnClickFillInIntent(R.id.row_text, Intent().putExtra(EXTRA_PATH, row.path ?: if (bill) "/cards" else "/tasks"))
        }
    }
}
