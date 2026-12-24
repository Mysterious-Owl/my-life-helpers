package com.mylifehelpers.widget

import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId

/** The same bill date rules as public/bills.js. Keep the two in step. */
object BillDates {
    /** Only for the reminder to add a bill. The website lists it from its bill date. */
    const val ADD_BILL_WITHIN_DAYS = 3L

    // The 31st becomes the 30th or 28th where needed.
    private fun inMonth(month: YearMonth, day: Int): LocalDate = month.atDay(minOf(day, month.lengthOfMonth()))

    /** Latest date falling on [day] that is not after [date]. */
    fun lastOn(day: Int, date: LocalDate): LocalDate {
        val here = inMonth(YearMonth.from(date), day)
        return if (here <= date) here else inMonth(YearMonth.from(date).minusMonths(1), day)
    }

    /** First date falling on [day] that is after [date]. */
    fun nextAfter(day: Int, date: LocalDate): LocalDate {
        val here = inMonth(YearMonth.from(date), day)
        return if (here > date) here else inMonth(YearMonth.from(date).plusMonths(1), day)
    }

    /** The latest statement date, if its bill should have been added by [today]. */
    fun statementToAdd(billDay: Int, today: LocalDate): LocalDate? =
        lastOn(billDay, today).takeIf { today >= it.plusDays(ADD_BILL_WITHIN_DAYS) }
}

data class UnpaidBill(val id: String, val card: String, val amount: Double, val due: LocalDate, val graceEnd: LocalDate)
data class MissingBill(val cardId: String, val card: String, val billDate: LocalDate)

/** What the last sync knows about bills. */
class Bills(config: JSONObject, transactions: JSONObject) {
    val alarmTime: LocalTime
    val unpaid: List<UnpaidBill>
    private val cards = config.optJSONObject("creditCards") ?: JSONObject()
    private val billDates = mutableSetOf<Pair<String, LocalDate>>() // card id and statement date of every bill

    init {
        val reminders = config.optJSONObject("reminders") ?: JSONObject()
        val graceDays = reminders.optLong("graceDays", 3)
        alarmTime = runCatching { LocalTime.parse(reminders.optString("alarmTime", "18:00")) }.getOrDefault(LocalTime.of(18, 0))

        unpaid = transactions.keys().asSequence().toList().mapNotNull { id ->
            val bill = transactions.optJSONObject(id) ?: return@mapNotNull null
            val cardId = bill.optString("cardId")
            val card = cards.optJSONObject(cardId) ?: JSONObject()
            val due = date(bill, "dueDate") ?: runCatching {
                val added = Instant.parse(bill.getString("dateAdded")).atZone(ZoneId.systemDefault()).toLocalDate()
                BillDates.nextAfter(card.optInt("dueDay", 31), added.minusDays(1))
            }.getOrNull() ?: return@mapNotNull null

            val billDay = card.optInt("billDay")
            val billDate = date(bill, "billDate") ?: if (billDay > 0) BillDates.lastOn(billDay, due.minusDays(1)) else null
            if (billDate != null) billDates += cardId to billDate

            if (bill.optBoolean("isPaid")) null
            else UnpaidBill(id, label(card), bill.optDouble("amount", 0.0), due, due.plusDays(graceDays))
        }.sortedBy { it.due }
    }

    // With the bank, since "Airtel bill" alone could be the phone bill.
    private fun label(card: JSONObject) =
        if (card.has("name")) "${card.optString("name")} (${card.optString("bank")})" else "Credit card"

    private fun date(json: JSONObject, key: String) = runCatching { LocalDate.parse(json.getString(key)) }.getOrNull()

    fun missing(today: LocalDate): List<MissingBill> = cards.keys().asSequence().toList().mapNotNull { id ->
        val card = cards.optJSONObject(id) ?: return@mapNotNull null
        val billDay = card.optInt("billDay")
        if (billDay < 1) return@mapNotNull null
        val statement = BillDates.statementToAdd(billDay, today) ?: return@mapNotNull null
        if ((id to statement) in billDates || card.optString("skippedBill") == statement.toString()) null
        else MissingBill(id, label(card), statement)
    }
}
