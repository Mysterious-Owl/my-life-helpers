package com.mylifehelpers.widget

import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One notification. At most one of [paid] and [noAmount] is set, for its buttons. */
data class Reminder(
    val tag: String,
    val title: String,
    val text: String,
    val paid: UnpaidBill? = null,
    val noAmount: MissingBill? = null,
    /** Set before the due date. A bill gives sound only once with the same value. */
    val early: String? = null,
)

/** Decides which bills to remind about on a day. No Android code, so it can be tested. */
object BillReminders {
    const val DAYS_BEFORE = 2L
    const val MISSING = "missing"

    fun money(amount: Double): String = NumberFormat.getCurrencyInstance(Locale.forLanguageTag("en-IN")).format(amount)
    private fun day(date: LocalDate) = date.format(DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH))

    /** From 2 days before the due date until paid. A bill without an amount also earlier, to ask for it. */
    fun plan(unpaid: List<UnpaidBill>, missing: List<MissingBill>, today: LocalDate): List<Reminder> {
        fun soon(due: LocalDate) = today >= due.minusDays(DAYS_BEFORE)

        val bills = unpaid.filter { soon(it.due) }.map { bill ->
            val amount = if (bill.amount > 0) money(bill.amount).removeSuffix(".00") else "Amount not added"
            val tag = "due:${bill.id}"
            when {
                bill.due > today -> Reminder(tag, "${bill.card} is due on ${day(bill.due)}", "$amount, ${away(bill.due, today)}",
                    paid = bill, early = "$tag:${bill.due}")
                bill.due == today -> Reminder(tag, "${bill.card} is due today", amount, paid = bill)
                else -> Reminder(tag, "${bill.card} bill is not paid", "$amount was due ${day(bill.due)}. ${grace(bill.graceEnd, today)}", paid = bill)
            }
        }

        val (dueSoon, dueLater) = missing.partition { soon(it.due) }
        val noAmount = dueSoon.map { bill ->
            val tag = "missing:${bill.cardId}"
            val text = when {
                bill.due > today -> "Due on ${day(bill.due)}, ${away(bill.due, today)}"
                bill.due == today -> "Due today"
                else -> "It was due ${day(bill.due)}. ${grace(bill.graceEnd, today)}"
            }
            Reminder(tag, "${bill.card} bill has no amount yet", text, noAmount = bill,
                early = if (bill.due > today) "$tag:${bill.due}" else null)
        }

        // One notification for all that are not due soon, as many cards can share a bill week.
        val toAdd = dueLater.filter { BillDates.shouldBeAdded(it.billDate, today) }
        val add = when (toAdd.size) {
            0 -> null
            1 -> Reminder(MISSING, "${toAdd[0].card} bill has no amount yet", "Due on ${day(toAdd[0].due)}", noAmount = toAdd[0])
            else -> Reminder(MISSING, "Add ${toAdd.size} card bills", toAdd.joinToString("\n") { "${it.card}: due on ${day(it.due)}" })
        }
        return bills + noAmount + listOfNotNull(add)
    }

    private fun away(due: LocalDate, today: LocalDate) =
        if (due == today.plusDays(1)) "tomorrow" else "in ${today.until(due).days} days"

    private fun grace(end: LocalDate, today: LocalDate) = when {
        end > today -> "Grace period ends ${day(end)}."
        end == today -> "Today is the last grace day."
        else -> "Grace period ended ${day(end)}."
    }
}
