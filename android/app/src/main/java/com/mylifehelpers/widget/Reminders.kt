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
import android.net.Uri
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.concurrent.thread

/**
 * Each morning: a notification for every bill that is due within 2 days, today or late, with
 * or without an amount, and one for statements not added 3 days after their bill date (see
 * BillReminders). On the last grace day (6 pm by default): an alarm.
 */
object Reminders {
    const val ACTION_DAILY = "com.mylifehelpers.widget.DAILY"
    const val ACTION_ALARM = "com.mylifehelpers.widget.ALARM"
    const val ACTION_SNOOZED = "com.mylifehelpers.widget.SNOOZED"
    const val ACTION_STOP = "com.mylifehelpers.widget.STOP"
    const val ACTION_PAID = "com.mylifehelpers.widget.PAID"
    const val ACTION_NO_BILL = "com.mylifehelpers.widget.NO_BILL"
    private const val EXTRA_CARD = "card"
    private const val EXTRA_DAY = "day"
    private const val UNDO = "undo"
    private const val EXTRA_BILL_DATE = "billDate"
    private const val SUMMARY = "summary"
    private const val DONE = "done:" // notifications that confirm "Paid" or "No bill"
    private const val CHANNEL_BILLS = "bills"
    private const val CHANNEL_ALARM = "bill-alarm"
    private const val ALARM_ID = 2
    private const val IMMUTABLE = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    private val MORNING: LocalTime = LocalTime.of(9, 0)

    private fun bills(context: Context) = Store.get(context).run { Bills(config, bills) }
    private fun notifications(context: Context) = context.getSystemService(NotificationManager::class.java)
    private fun money(amount: Double) = BillReminders.money(amount)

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
            // Until the morning, what is shown is still about the day before.
            val shownDay = runCatching { LocalDate.parse(store.lastDailyCheck) }.getOrDefault(today)
            refreshShown(context, BillReminders.plan(bills.unpaid, bills.missing(shownDay), shownDay))
        }
        if (bills.unpaid.none { it.graceEnd <= today }) stopAlarm(context)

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
        val store = Store.get(context)
        val plan = BillReminders.plan(bills.unpaid, bills.missing(today), today)
        refreshShown(context, plan)
        val new = plan.filter { it.early == null || it.early !in store.earlyReminders }
        store.earlyReminders = plan.mapNotNull { it.early }.toSet()
        new.forEach { post(context, it, grouped = new.size > 1, alert = true) }
        // Several together: one sound for all of them, and Android folds them into one.
        if (new.size > 1) notifications(context).notify(SUMMARY, 1, builder(context, "${new.size} bill reminders", new.joinToString("\n") { it.title })
            .setGroup(CHANNEL_BILLS).setGroupSummary(true).setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
            .setContentIntent(openApp(context, "/cards")).build())
    }

    private fun builder(context: Context, title: String, text: String): Notification.Builder {
        notifications(context).createNotificationChannel(NotificationChannel(CHANNEL_BILLS, "Bill reminders", NotificationManager.IMPORTANCE_HIGH))
        return Notification.Builder(context, CHANNEL_BILLS)
            .setSmallIcon(R.drawable.ic_bill).setContentTitle(title).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text)).setAutoCancel(true)
    }

    private fun post(context: Context, reminder: Reminder, grouped: Boolean, alert: Boolean) {
        val cards = openApp(context, "/cards")
        val builder = builder(context, reminder.title, reminder.text).setContentIntent(cards)
        // Only a group's summary gives sound, so a reminder alone in its own group stays silent.
        if (grouped || !alert) builder.setGroup(if (grouped) CHANNEL_BILLS else reminder.tag).setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
        reminder.paid?.let { bill ->
            builder.addAction(change("Paid", action(context, ACTION_PAID, bill.id, bill.card), context))
            val bankApp = bill.app?.let(context.packageManager::getLaunchIntentForPackage)
            if (bankApp != null) builder.addAction(button("Open bank app",
                PendingIntent.getActivity(context, bill.app.hashCode(), bankApp.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), IMMUTABLE)))
        }
        reminder.noAmount?.let { bill ->
            builder.addAction(button("Add amount", cards))
            builder.addAction(change("No bill", action(context, ACTION_NO_BILL, bill.cardId, bill.card)
                .putExtra(EXTRA_BILL_DATE, bill.billDate.toString()), context))
        }
        notifications(context).notify(reminder.tag, 1, builder.build())
    }

    private fun button(label: String, intent: PendingIntent) = Notification.Action.Builder(null, label, intent)

    /** A button that changes a bill. Only on an unlocked phone, so a pocket cannot press it. */
    private fun change(label: String, intent: Intent, context: Context) =
        button(label, PendingIntent.getBroadcast(context, 0, intent, IMMUTABLE)).setAuthenticationRequired(true)

    private fun Notification.Builder.addAction(action: Notification.Action.Builder) = addAction(action.build())

    // The address keeps the buttons of different bills apart.
    private fun action(context: Context, action: String, id: String, card: String) =
        Intent(context, ReminderReceiver::class.java).setAction(action).setData(Uri.fromParts("bill", id, null)).putExtra(EXTRA_CARD, card)

    /** Removes notifications that no longer apply, and corrects the text of the rest without a sound. */
    private fun refreshShown(context: Context, plan: List<Reminder>) {
        val manager = notifications(context)
        val shown = manager.activeNotifications.filter { it.tag != null && it.tag != SUMMARY && !it.tag.startsWith(DONE) }
        val current = plan.associateBy { it.tag }
        for (old in shown) {
            val reminder = current[old.tag]
            val extras = old.notification.extras
            if (reminder == null) manager.cancel(old.tag, old.id)
            else if (extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() != reminder.title ||
                extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() != reminder.text
            ) post(context, reminder, grouped = old.notification.group == CHANNEL_BILLS, alert = false)
        }
        if (shown.none { it.tag in current }) manager.cancel(SUMMARY, 1)
    }

    /** "Paid" or "No bill" was tapped, or its Undo. Saved on the phone first, so it also works offline. */
    fun changeBill(context: Context, intent: Intent) {
        val store = Store.get(context)
        val id = intent.data?.schemeSpecificPart ?: return
        val card = intent.getStringExtra(EXTRA_CARD).orEmpty()
        val undo = intent.data?.scheme == UNDO
        val manager = notifications(context)
        if (!store.signedIn) return
        val reverse = Intent(intent).setData(Uri.fromParts(UNDO, id, null))
        val message: String
        if (intent.action == ACTION_PAID) {
            val day = intent.getStringExtra(EXTRA_DAY) ?: Store.today()
            store.setPaid(id, day, paid = !undo)
            reverse.putExtra(EXTRA_DAY, day)
            message = "Marked as paid"
        } else {
            store.setSkippedBill(id, if (undo) null else intent.getStringExtra(EXTRA_BILL_DATE))
            message = "No bill this time"
        }
        if (undo) {
            manager.cancel("$DONE$id", 1)
            // Show the reminder again, quietly.
            val today = LocalDate.now()
            val bills = bills(context)
            BillReminders.plan(bills.unpaid, bills.missing(today), today)
                .find { it.paid?.id == id || it.noAmount?.cardId == id }
                ?.let { post(context, it, grouped = false, alert = false) }
        } else {
            manager.notify("$DONE$id", 1, builder(context, card, message)
                .setGroup("$DONE$id").setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY) // no sound
                .setContentIntent(openApp(context, "/cards")).setTimeoutAfter(10 * 60_000)
                .addAction(change("Undo", reverse, context)).build())
        }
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

        val changesBill = action == Reminders.ACTION_PAID || action == Reminders.ACTION_NO_BILL
        val pending = goAsync()
        thread {
            try {
                if (changesBill) {
                    Reminders.changeBill(context, intent)
                    Reminders.update(context) // the reminder goes away at once
                }
                // A bill may have been paid on another device. Try briefly, then go by what is known.
                if (action == Reminders.ACTION_DAILY || action == Reminders.ACTION_ALARM || action == Reminders.ACTION_SNOOZED || changesBill) {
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
