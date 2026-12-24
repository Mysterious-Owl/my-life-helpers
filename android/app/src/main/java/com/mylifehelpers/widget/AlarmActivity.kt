package com.mylifehelpers.widget

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.widget.TextView

/** Shown over the lock screen while the bill alarm rings. */
class AlarmActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_alarm)
        findViewById<TextView>(R.id.alarm_text).text =
            "The grace period ends today and these are not marked as paid:\n\n${Reminders.describe(Reminders.alarmBills(this))}"
        findViewById<View>(R.id.alarm_open).setOnClickListener {
            Reminders.stopAlarm(this)
            startActivity(MainActivity.intent(this, "/cards"))
            finish()
        }
        findViewById<View>(R.id.alarm_snooze).setOnClickListener {
            Reminders.snooze(this)
            finish()
        }
        findViewById<View>(R.id.alarm_stop).setOnClickListener {
            Reminders.stopAlarm(this)
            finish()
        }
    }
}
