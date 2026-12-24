package com.mylifehelpers.widget

import android.app.Activity
import android.app.TimePickerDialog
import android.os.Bundle
import android.text.format.DateFormat
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Asks how much and/or what time, then logs it. Works offline like the widgets. */
class EntryActivity : Activity() {
    private var time: LocalTime? = null // null means now

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = Store.get(this)
        val series = store.series().find { it.id == intent.getStringExtra(Widgets.EXTRA_SERIES) } ?: return finish()
        val given = intent.getDoubleExtra(Widgets.EXTRA_AMOUNT, 0.0) // already chosen on the widget

        setContentView(R.layout.activity_entry)
        findViewById<TextView>(R.id.entry_title).text = if (given > 0) "${series.title}, ${series.format(given)}" else series.title

        val amount = findViewById<EditText>(R.id.entry_amount)
        val asksAmount = series.askAmount && given <= 0
        amount.visibility = if (asksAmount) View.VISIBLE else View.GONE
        amount.hint = if (series.unit.isEmpty()) "How many" else "Amount in ${series.unit}"
        if (asksAmount) amount.requestFocus()

        val timeView = findViewById<TextView>(R.id.entry_time)
        timeView.visibility = if (series.askTime) View.VISIBLE else View.GONE
        val clock24 = DateFormat.is24HourFormat(this)
        fun showTime() {
            val pattern = DateTimeFormatter.ofPattern(if (clock24) "HH:mm" else "h:mm a", Locale.ENGLISH)
            timeView.text = "At ${(time ?: LocalTime.now()).format(pattern)} (tap to change)"
        }
        showTime()
        timeView.setOnClickListener {
            val from = time ?: LocalTime.now()
            TimePickerDialog(this, { _, hour, minute -> time = LocalTime.of(hour, minute); showTime() }, from.hour, from.minute, clock24).show()
        }

        fun save() {
            val value = when {
                given > 0 -> given
                asksAmount -> amount.text.toString().replace(',', '.').toDoubleOrNull() ?: 0.0
                else -> series.amounts.first()
            }
            if (value <= 0) {
                amount.error = "Enter an amount"
                return
            }
            store.log(series.id, value, time)
            Widgets.renderAll(this)
            SyncJob.schedule(this)
            Toast.makeText(this, "${series.title}: ${series.format(value)} logged", Toast.LENGTH_SHORT).show()
            finish()
        }
        findViewById<View>(R.id.entry_save).setOnClickListener { save() }
        amount.setOnEditorActionListener { _, _, _ -> save(); true }
    }
}
