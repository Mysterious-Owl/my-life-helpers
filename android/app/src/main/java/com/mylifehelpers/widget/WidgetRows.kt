package com.mylifehelpers.widget

import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Decides the colour. */
enum class Tone { LATE, GRACE, NORMAL }

/** One line of the bills widget or the to-do widget. */
sealed interface WidgetRow {
    /** [folded] is set only for a section that opens and closes with a tap. */
    data class Heading(val title: String, val note: String, val tone: Tone? = null, val folded: Boolean? = null, val path: String? = null) : WidgetRow
    /** [key] says what a tap on the circle changes: "bill:{id}", "missing:{cardId}" or "task:{id}". */
    data class Item(
        val key: String, val title: String, val details: String, val time: String = "",
        val tone: Tone = Tone.NORMAL, val star: Boolean = false, val done: Boolean = false,
        /** The page a tap on the text opens, if not the usual one. */
        val path: String? = null,
    ) : WidgetRow
    data class NewTask(val title: String) : WidgetRow
}

/** What a widget shows. */
data class WidgetContent(val title: String, val summary: String, val rows: List<WidgetRow>)

/** The bills widget. No Android code, so it can be tested. */
object BillRows {
    private const val WEEK = 7L // days in which a due date is urgent, as in public/bills.js

    fun build(config: JSONObject, transactions: JSONObject, today: LocalDate, showDone: Boolean): WidgetContent {
        val bills = Bills(config, transactions)
        val cards = config.optJSONObject("creditCards") ?: JSONObject()
        fun item(key: String, cardId: String, amount: Double, time: String = "", tone: Tone = Tone.NORMAL): WidgetRow.Item {
            val card = cards.optJSONObject(cardId) ?: JSONObject()
            val details = listOf(if (amount > 0) money(amount) else "", card.optString("bank").removeSuffix(" Bank"))
            return WidgetRow.Item(key, card.optString("name", "Credit card"), details.filter { it.isNotEmpty() }.joinToString(" · "), time, tone)
        }

        // By how soon they have to be paid
        val groups = listOf("Late" to Tone.LATE, "Grace period" to Tone.GRACE, "Due this week" to null, "Later" to null)
        val sorted = List(groups.size) { mutableListOf<Pair<LocalDate, WidgetRow.Item>>() }
        fun add(key: String, cardId: String, amount: Double, due: LocalDate, graceEnd: LocalDate) {
            val left = ChronoUnit.DAYS.between(today, due)
            val group = when {
                graceEnd < today -> 0
                due < today -> 1
                left <= WEEK -> 2
                else -> 3
            }
            val grace = ChronoUnit.DAYS.between(today, graceEnd)
            val time = when {
                group == 0 -> "${days(-left)} late"
                group == 1 -> if (grace == 0L) "Last day" else "${days(grace)} left"
                left == 0L -> "Today"
                left == 1L -> "Tomorrow"
                else -> "in ${days(left)}"
            }
            sorted[group] += due to item(key, cardId, amount, time, groups[group].second ?: Tone.NORMAL)
        }
        bills.unpaid.forEach { add("bill:${it.id}", it.cardId, it.amount, it.due, it.graceEnd) }
        val missing = bills.missing(today)
        missing.forEach { add("missing:${it.cardId}", it.cardId, 0.0, it.due, it.graceEnd) }

        val paid = objects(transactions).filter { (_, bill) -> bill.optBoolean("isPaid") && isOn(bill, "datePaid", today) }
            .sortedByDescending { (_, bill) -> bill.optString("datePaid") }
            .map { (id, bill) -> item("bill:$id", bill.optString("cardId"), bill.optDouble("amount", 0.0)).copy(done = true) }

        val rows = groups.zip(sorted).flatMap { (group, found) ->
            if (found.isEmpty()) emptyList()
            else listOf(WidgetRow.Heading(group.first, "${found.size}", group.second)) + found.sortedBy { it.first }.map { it.second }
        }
        val total = bills.unpaid.sumOf { it.amount }
        val open = bills.unpaid.size + missing.size
        val noAmount = missing.size + bills.unpaid.count { it.amount <= 0 }
        // The same words as on Home
        return WidgetContent(
            if (open == 0) "Nothing to pay" else if (total > 0) "${money(total)} to pay" else "$open ${if (open == 1) "bill" else "bills"} to pay",
            if (open == 0) "" else if (noAmount == 0) "$open ${if (open == 1) "bill" else "bills"}" else if (total > 0) "plus $noAmount without amount" else "no amount yet",
            rows + doneSection("Paid today", paid, showDone))
    }

    private fun money(amount: Double) = BillReminders.money(amount).removeSuffix(".00")
    private fun days(n: Long) = if (n == 1L) "1 day" else "$n days"
}

/** The to-do widget, in the order of public/tasks.js. */
object TodoRows {
    /** The list that is always there. Tasks without a list are on it, and so are those of a deleted list. */
    const val MAIN = "main"

    /** Id and name of every list: the main one, then the others as they were made. */
    fun lists(lists: JSONObject): List<Pair<String, String>> {
        val (main, others) = objects(lists).filter { (_, list) -> text(list, "name").isNotEmpty() }.partition { it.first == MAIN }
        return listOf(MAIN to (main.firstOrNull()?.let { text(it.second, "name") } ?: "To-do")) +
            others.sortedBy { (_, list) -> text(list, "at") }.map { (id, list) -> id to text(list, "name") }
    }

    /** [chosen] is the list to show, null for all of them. */
    fun build(tasks: JSONObject, lists: JSONObject, chosen: String?, today: LocalDate, showDone: Boolean): WidgetContent {
        val names = lists(lists)
        fun listOf(task: JSONObject) = text(task, "list").takeIf { id -> names.any { it.first == id } } ?: MAIN
        val only = names.find { it.first == chosen } ?: names.singleOrNull()
        // One without a title is what is left if a task was deleted while another device changed it.
        val all = objects(tasks).filter { (_, task) -> text(task, "title").isNotEmpty() && (only == null || listOf(task) == only.first) }
        val open = all.filter { (_, task) -> !task.optBoolean("done") }.sortedWith(
            compareByDescending<Pair<String, JSONObject>> { (_, task) -> task.optBoolean("star") }
                .thenBy { (_, task) -> text(task, "date").ifEmpty { "9999" } }
                .thenByDescending { (_, task) -> text(task, "at") })
        fun path(list: String) = "/tasks?list=$list"
        val items = open.map { (id, task) ->
            val date = runCatching { LocalDate.parse(text(task, "date")) }.getOrNull()
            WidgetRow.Item("task:$id", text(task, "title"), text(task, "notes").lineSequence().first(), date?.let { label(it, today) }.orEmpty(),
                if (date != null && date <= today) Tone.LATE else Tone.NORMAL, star = task.optBoolean("star"), path = path(listOf(task)))
        }
        val done = all.filter { (_, task) -> task.optBoolean("done") && isOn(task, "doneAt", today) }
            .sortedByDescending { (_, task) -> task.optString("doneAt") }
            .map { (id, task) -> WidgetRow.Item("task:$id", text(task, "title"), "", done = true, path = path(listOf(task))) }
        val now = items.count { it.tone == Tone.LATE }
        val rows = if (only != null) items else names.flatMap { (id, name) ->
            val own = items.filter { it.path == path(id) }
            if (own.isEmpty()) emptyList() else listOf(WidgetRow.Heading(name, "${own.size}", path = path(id))) + own
        }
        return WidgetContent(only?.second ?: "All to-dos",
            if (open.isEmpty()) "All done" else "${open.size} open" + if (now > 0) ", $now for today" else "",
            rows.ifEmpty { listOf(WidgetRow.NewTask("Add a to-do")) } + doneSection("Done today", done, showDone))
    }

    fun label(date: LocalDate, today: LocalDate): String = when (ChronoUnit.DAYS.between(today, date)) {
        0L -> "Today"
        1L -> "Tomorrow"
        -1L -> "Yesterday"
        else -> date.format(DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH))
    }
}

/** Stays until midnight, so a tap by mistake can be taken back. */
private fun doneSection(title: String, items: List<WidgetRow>, show: Boolean) =
    if (items.isEmpty()) emptyList() else listOf(WidgetRow.Heading(title, "${items.size}", folded = !show)) + if (show) items else emptyList()

private fun objects(json: JSONObject) =
    json.keys().asSequence().toList().mapNotNull { id -> json.optJSONObject(id)?.let { id to it } }

// Android's optString gives "null" for null.
private fun text(json: JSONObject, key: String) = if (json.isNull(key)) "" else json.optString(key)

private fun isOn(json: JSONObject, key: String, day: LocalDate) =
    runCatching { Instant.parse(json.getString(key)).atZone(ZoneId.systemDefault()).toLocalDate() }.getOrNull() == day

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
