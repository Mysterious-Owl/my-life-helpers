package com.mylifehelpers.widget

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate

/** Small window to add a to-do from the widget. Works offline like the widgets. */
class TaskActivity : Activity() {
    private var date: LocalDate? = null
    private var list = TodoRows.MAIN

    companion object {
        const val EXTRA_LIST = "list"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_task)
        val title = findViewById<EditText>(R.id.task_title)
        val dateView = findViewById<TextView>(R.id.task_date)
        title.requestFocus()

        fun choose(chosen: LocalDate?) {
            date = chosen
            dateView.text = chosen?.let { "${TodoRows.label(it, LocalDate.now())} (tap to change)" } ?: "Add a date"
        }
        choose(savedInstanceState?.getString("date")?.let(LocalDate::parse))
        dateView.setOnClickListener {
            val from = date ?: LocalDate.now()
            DatePickerDialog(this, { _, year, month, day -> choose(LocalDate.of(year, month + 1, day)) }, from.year, from.monthValue - 1, from.dayOfMonth)
                .apply { setButton(DatePickerDialog.BUTTON_NEUTRAL, "No date") { _, _ -> choose(null) } }.show()
        }

        val lists = TodoRows.lists(Store.get(this).taskLists)
        val listView = findViewById<TextView>(R.id.task_list)
        fun chooseList(id: String?) {
            val (chosen, name) = lists.find { it.first == id } ?: lists.first()
            list = chosen
            listView.text = "List: $name"
        }
        chooseList(savedInstanceState?.getString("list") ?: intent.getStringExtra(EXTRA_LIST))
        listView.visibility = if (lists.size > 1) View.VISIBLE else View.GONE
        listView.setOnClickListener {
            AlertDialog.Builder(this).setSingleChoiceItems(lists.map { it.second }.toTypedArray(), lists.indexOfFirst { it.first == list }) { dialog, i ->
                chooseList(lists[i].first)
                dialog.dismiss()
            }.show()
        }

        fun save() {
            val text = title.text.toString().trim()
            if (text.isEmpty()) {
                title.error = "Enter a title"
                return
            }
            Store.get(this).addTask(text, date?.toString(), list.takeIf { it != TodoRows.MAIN })
            Widgets.renderAll(this)
            SyncJob.schedule(this)
            Toast.makeText(this, "$text added", Toast.LENGTH_SHORT).show()
            finish()
        }
        findViewById<View>(R.id.task_save).setOnClickListener { save() }
        title.setOnEditorActionListener { _, _, _ -> save(); true }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("date", date?.toString())
        outState.putString("list", list)
    }
}
