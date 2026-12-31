package com.mylifehelpers.widget

import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** One line of the bills and to-do widget. */
sealed interface TodoRow {
    data class Heading(val title: String) : TodoRow
    /** [key] says what a tap on the circle changes: "bill:{id}", "missing:{cardId}" or "task:{id}". */
    data class Item(
        val key: String, val title: String, val amount: String, val date: String,
        val urgent: Boolean = false, val star: Boolean = false, val done: Boolean = false,
    ) : TodoRow
}

/** What the widget lists, by the rules of public/app.js and public/tasks.js. No Android code, so it can be tested. */
object TodoRows {
    private const val URGENT_DAYS = 7L // as in public/bills.js

    fun build(config: JSONObject, transactions: JSONObject, tasks: JSONObject, today: LocalDate): List<TodoRow> {
        val bills = Bills(config, transactions)
        val cards = config.optJSONObject("creditCards") ?: JSONObject()
        val names = cards.keys().asSequence().toList().mapNotNull { cards.optJSONObject(it)?.optString("name") }
        // The bank only where the name alone could mean two cards
        fun name(cardId: String): String {
            val card = cards.optJSONObject(cardId) ?: return "Credit card"
            val name = card.optString("name")
            return if (names.count { it == name } > 1) cardLabel(card) else name
        }
        fun money(amount: Double) = if (amount > 0) BillReminders.money(amount).removeSuffix(".00") else ""

        val due = bills.unpaid.map {
            it.due to TodoRow.Item("bill:${it.id}", name(it.cardId), money(it.amount), dueLabel(it.due, today), urgent(it.due, today))
        } + bills.missing(today).map {
            it.due to TodoRow.Item("missing:${it.cardId}", name(it.cardId), "", dueLabel(it.due, today), urgent(it.due, today))
        }
        val paid = objects(transactions).filter { (_, bill) -> bill.optBoolean("isPaid") && isOn(bill, "datePaid", today) }
            .map { (id, bill) -> bill.optString("datePaid") to TodoRow.Item("bill:$id", name(bill.optString("cardId")), money(bill.optDouble("amount", 0.0)), "", done = true) }

        // One without a title is what is left if a task was deleted while another device changed it.
        val all = objects(tasks).filter { (_, task) -> text(task, "title").isNotEmpty() }
        val open = all.filter { (_, task) -> !task.optBoolean("done") }.sortedWith(
            compareByDescending<Pair<String, JSONObject>> { (_, task) -> task.optBoolean("star") }
                .thenBy { (_, task) -> text(task, "date").ifEmpty { "9999" } }
                .thenByDescending { (_, task) -> text(task, "at") })
        val finished = all.filter { (_, task) -> task.optBoolean("done") && isOn(task, "doneAt", today) }
            .map { (id, task) -> task.optString("doneAt") to TodoRow.Item("task:$id", text(task, "title"), "", "", done = true) }

        return section("Card bills", due.sortedBy { it.first }.map { it.second }) +
            section("To-do", open.map { (id, task) ->
                val date = runCatching { LocalDate.parse(text(task, "date")) }.getOrNull()
                TodoRow.Item("task:$id", text(task, "title"), "", date?.let { label(it, today) }.orEmpty(),
                    urgent = date != null && date <= today, star = task.optBoolean("star"))
            }) +
            // Stays until midnight, so a tap by mistake can be taken back.
            section("Done today", (paid + finished).sortedByDescending { it.first }.map { it.second })
    }

    private fun section(title: String, items: List<TodoRow>) =
        if (items.isEmpty()) emptyList() else listOf(TodoRow.Heading(title)) + items

    private fun objects(json: JSONObject) =
        json.keys().asSequence().toList().mapNotNull { id -> json.optJSONObject(id)?.let { id to it } }

    // Android's optString gives "null" for null.
    private fun text(json: JSONObject, key: String) = if (json.isNull(key)) "" else json.optString(key)

    private fun isOn(json: JSONObject, key: String, day: LocalDate) =
        runCatching { Instant.parse(json.getString(key)).atZone(ZoneId.systemDefault()).toLocalDate() }.getOrNull() == day

    private fun urgent(due: LocalDate, today: LocalDate) = ChronoUnit.DAYS.between(today, due) <= URGENT_DAYS

    private fun dueLabel(due: LocalDate, today: LocalDate) = if (due < today) "Was ${short(due)}" else label(due, today)

    fun label(date: LocalDate, today: LocalDate) = when (ChronoUnit.DAYS.between(today, date)) {
        0L -> "Today"
        1L -> "Tomorrow"
        -1L -> "Yesterday"
        else -> short(date)
    }

    private fun short(date: LocalDate) = date.format(DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH))
}

/** Changes made on the phone and not yet sent, shown on top of what the server last said. */
object Actions {
    //   bill:{id}      { paid, day, at }   day is the calendar day it is logged on. With `bill`
    //                  { cardId, billDate, dueDate } for one paid before it was added
    //   card:{cardId}  { skippedBill }     the statement date, or null to undo
    //   task:{id}      { done, at }
    fun apply(config: JSONObject, bills: JSONObject, tasks: JSONObject, actions: Map<String, JSONObject>) {
        for ((key, action) in actions) {
            val id = key.substringAfter(':')
            when (key.substringBefore(':')) {
                "bill" -> applyBill(bills, id, action)
                "task" -> tasks.optJSONObject(id)?.put("done", action.optBoolean("done"))
                    ?.put("doneAt", if (action.optBoolean("done")) action.optString("at") else JSONObject.NULL)
                else -> config.optJSONObject("creditCards")?.optJSONObject(id)?.put("skippedBill", action.opt("skippedBill"))
            }
        }
    }

    private fun applyBill(bills: JSONObject, id: String, action: JSONObject) {
        val paid = action.optBoolean("paid")
        if (paid && !bills.has(id)) action.optJSONObject("bill")?.let { bills.put(id, newBill(it, action.optString("at"))) }
        val bill = bills.optJSONObject(id) ?: return
        // Without an amount there was no bill before it was paid, so remove it again.
        if (!paid && isEmpty(bill)) bills.remove(id)
        else bill.put("isPaid", paid).put("datePaid", if (paid) action.optString("at") else JSONObject.NULL)
    }

    fun isEmpty(bill: JSONObject) = bill.optDouble("amount", 0.0) == 0.0

    /** A bill paid before its amount is known; the amount is then 0. */
    fun newBill(from: JSONObject, at: String): JSONObject = JSONObject(from.toString())
        .put("amount", 0).put("dateAdded", at).put("isPaid", true).put("datePaid", at)

    /** The bill of the same statement, if another device added it meanwhile. */
    fun sameStatement(bills: JSONObject, bill: JSONObject): String? = bills.keys().asSequence().toList().find {
        val other = bills.optJSONObject(it)
        other != null && other.optString("cardId") == bill.optString("cardId") && other.optString("billDate") == bill.optString("billDate")
    }
}
