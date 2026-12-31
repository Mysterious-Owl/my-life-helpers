package com.mylifehelpers.widget

import android.app.Activity
import android.app.AlertDialog
import android.appwidget.AppWidgetManager
import android.os.Bundle

/** Asks which to-do list a widget shows, after a tap on its title. */
class ChooseListActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = Store.get(this)
        val widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val lists = listOf<Pair<String?, String>>(null to "All to-dos") + TodoRows.lists(store.taskLists)
        val shown = lists.indexOfFirst { it.first == store.widgetList(widgetId) }.coerceAtLeast(0)
        AlertDialog.Builder(this).setTitle("Show on this widget")
            .setSingleChoiceItems(lists.map { it.second }.toTypedArray(), shown) { dialog, i ->
                store.setWidgetList(widgetId, lists[i].first)
                Widgets.renderAll(this)
                dialog.dismiss()
            }
            .setOnDismissListener { finish() }
            .show()
    }
}
