package com.mylifehelpers.widget

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import java.text.NumberFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Each morning: a notification for every bill past its due date, and for every statement
 * not added 3 days after its bill date. On the last grace day (6 pm by default): an alarm.
 */
object Reminders {
    const val ACTION_DAILY = "com.mylifehelpers.widget.DAILY"
    const val ACTION_ALARM = "com.mylifehelpers.widget.ALARM"
    const val ACTION_SNOOZED = "com.mylifehelpers.widget.SNOOZED"
    const val ACTION_STOP = "com.mylifehelpers.widget.STOP"
    private const val CHANNEL_BILLS = "bills"
    private const val CHANNEL_ALARM = "bill-alarm"
    private const val ALARM_ID = 2
    private const val IMMUTABLE = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    private val MORNING: LocalTime = LocalTime.of(9, 0)

    private fun bills(context: Context) = Store.get(context).run { Bills(config, bills) }
    private fun notifications(context: Context) = context.getSystemService(NotificationManager::class.java)
    private fun money(amount: Double) = NumberFormat.getCurrencyInstance(Locale.forLanguageTag("en-IN")).format(amount)
    private fun day(date: LocalDate) = date.format(DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH))

    /** Call whenever bills may have changed. Also gives today's reminders if they were missed. */
    @Synchronized
    fun update(context: Context) {
        val store = Store.get(context)
        val now = LocalDateTime.now()
        val today = now.toLocalDate()
        val bills = bills(context)

        if (store.signedIn && store.hasBillData && now.toLocalTime() >= MORNING && store.lastDailyCheck != today.toString()) {
            notifyToday(context, bills, today)
            store.lastDailyCheck = today.toString()
        } else {
            removeResolved(context, bills, today)
        }

        schedule(context, ACTION_DAILY, now.with(MORNING).let { if (it > now) it else it.plusDays(1) })
        val next = bills.unpaid.map { it.graceEnd.atTime(bills.alarmTime) }.filter { it > now }.minOrNull()
        if (next != null) schedule(context, ACTION_ALARM, next)
        else alarms(context).cancel(broadcast(context, ACTION_ALARM))
    }

    private fun alarms(context: Context) = context.getSystemService(AlarmManager::class.java)

    private fun broadcast(context: Context, action: String): PendingIntent =
        PendingIntent.getBroadcast(context, 0, Intent(context, ReminderReceiver::class.java).setAction(action), IMMUTABLE)

    private fun schedule(context: Context, action: String, at: LocalDateTime) {
        val millis = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val alarms = alarms(context)
        if (alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, broadcast(context, action))
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, broadcast(context, action))
    }

    fun openApp(context: Context, path: String): PendingIntent =
        PendingIntent.getActivity(context, path.hashCode(), MainActivity.intent(context, path), IMMUTABLE)

    // --- Morning notifications ---
    private fun notifyToday(context: Context, bills: Bills, today: LocalDate) {
        removeResolved(context, bills, today)
        for (bill in bills.unpaid.filter { it.due < today }) {
            val grace = when {
                bill.graceEnd > today -> "Grace period ends ${day(bill.graceEnd)}."
                bill.graceEnd == today -> "Today is the last grace day."
                else -> "Grace period ended ${day(bill.graceEnd)}."
            }
            post(context, "due:${bill.id}", "${bill.card} bill is not paid", "${money(bill.amount)} was due ${day(bill.due)}. $grace")
        }
        // One notification for all of them, as many cards can share a bill week.
        val missing = bills.missing(today)
        if (missing.isNotEmpty()) {
            val title = if (missing.size == 1) "Add your ${missing[0].card} bill" else "Add ${missing.size} card bills"
            post(context, "missing", title, missing.joinToString("\n") { "${it.card}: bill of ${day(it.billDate)}" })
        }
    }

    private fun post(context: Context, tag: String, title: String, text: String) {
        val manager = notifications(context)
        manager.createNotificationChannel(NotificationChannel(CHANNEL_BILLS, "Bill reminders", NotificationManager.IMPORTANCE_HIGH))
        manager.notify(tag, 1, Notification.Builder(context, CHANNEL_BILLS)
            .setSmallIcon(R.drawable.ic_bill).setContentTitle(title).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openApp(context, "/cards")).setAutoCancel(true).build())
    }

    private fun removeResolved(context: Context, bills: Bills, today: LocalDate) {
        val current = bills.unpaid.filter { it.due < today }.map { "due:${it.id}" } +
            if (bills.missing(today).isEmpty()) emptyList() else listOf("missing")
        val manager = notifications(context)
        manager.activeNotifications.filter { it.tag != null && it.tag !in current }.forEach { manager.cancel(it.tag, it.id) }
        if (bills.unpaid.none { it.graceEnd <= today }) stopAlarm(context)
    }

    // --- Alarm ---
    fun alarmBills(context: Context): List<UnpaidBill> {
        val today = LocalDate.now()
        return bills(context).unpaid.filter { it.graceEnd <= today }
    }

    fun describe(bills: List<UnpaidBill>) = bills.joinToString("\n") { "${it.card}: ${money(it.amount)}" }

    /** Rings for bills whose last grace day is today, or again after a snooze. */
    fun ring(context: Context, snoozed: Boolean) {
        val store = Store.get(context)
        val today = LocalDate.now()
        val bills = alarmBills(context)
        if (!store.signedIn || bills.isEmpty()) return
        if (!snoozed && (bills.none { it.graceEnd == today } || store.lastAlarm == today.toString())) return
        store.lastAlarm = today.toString()

        val manager = notifications(context)
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ALARM, "Bill alarm", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 800, 600)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        })
        val screen = PendingIntent.getActivity(context, 0, Intent(context, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), IMMUTABLE)
        val notification = Notification.Builder(context, CHANNEL_ALARM)
            .setSmallIcon(R.drawable.ic_bill).setContentTitle("Last day to pay").setContentText(describe(bills))
            .setStyle(Notification.BigTextStyle().bigText(describe(bills)))
            .setCategory(Notification.CATEGORY_ALARM).setOngoing(true)
            .setContentIntent(screen).setFullScreenIntent(screen, true)
            .setDeleteIntent(broadcast(context, ACTION_STOP))
            .addAction(Notification.Action.Builder(null, "Stop", broadcast(context, ACTION_STOP)).build())
            .setTimeoutAfter(10 * 60_000)
            .build()
        notification.flags = notification.flags or Notification.FLAG_INSISTENT // repeat the sound until stopped
        manager.notify(ALARM_ID, notification)
    }

    fun stopAlarm(context: Context) = notifications(context).cancel(ALARM_ID)

    fun snooze(context: Context) {
        stopAlarm(context)
        schedule(context, ACTION_SNOOZED, LocalDateTime.now().plusHours(1))
    }

    /** An alarm that should have rung earlier today while the phone was off. */
    fun ringIfMissed(context: Context) {
        val bills = bills(context)
        if (LocalTime.now() >= bills.alarmTime) ring(context, snoozed = false)
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action == Reminders.ACTION_STOP) return Reminders.stopAlarm(context)

        val pending = goAsync()
        thread {
            try {
                // A bill may have been paid on another device. Try briefly, then go by what is known.
                if (action == Reminders.ACTION_DAILY || action == Reminders.ACTION_ALARM || action == Reminders.ACTION_SNOOZED) {
                    thread { Sync.run(context) }.join(6_000)
                }
                when (action) {
                    Reminders.ACTION_ALARM -> Reminders.ring(context, snoozed = false)
                    Reminders.ACTION_SNOOZED -> Reminders.ring(context, snoozed = true)
                    Intent.ACTION_BOOT_COMPLETED -> Reminders.ringIfMissed(context)
                }
                Reminders.update(context)
                SyncJob.schedule(context)
            } finally {
                pending.finish()
            }
        }
    }
}
