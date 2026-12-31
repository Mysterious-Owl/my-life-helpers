package com.mylifehelpers.widget

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class WidgetRowsTest {
    private val today = LocalDate.parse("2026-12-31")
    private val config get() = JSONObject("""{"creditCards":{
        "a":{"name":"Airtel","bank":"Axis Bank","billDay":22,"dueDay":12},
        "b":{"name":"Coral","bank":"ICICI","billDay":2,"dueDay":20,"skippedBill":"2026-12-02"},
        "c":{"name":"Zen","bank":"Kotak","billDay":5,"dueDay":2}}}""")
    private val bills get() = JSONObject("""{
        "x":{"cardId":"c","amount":5000,"billDate":"2026-12-05","dueDate":"2027-01-02","isPaid":false}}""")

    private fun bills(bills: JSONObject = this.bills, showDone: Boolean = true) = BillRows.build(config, bills, today, showDone)
    private fun todos(tasks: String, showDone: Boolean = true) = TodoRows.build(JSONObject(tasks), JSONObject(), null, today, showDone)
    private fun WidgetContent.lines() = rows.map {
        when (it) {
            is WidgetRow.Item -> it.key
            is WidgetRow.Heading -> "# ${it.title} ${it.note}"
            is WidgetRow.NewTask -> it.title
        }
    }

    @Test fun billsWithAndWithoutAmount() {
        val content = bills()
        assertEquals(listOf("# Due this week 1", "bill:x", "# Later 1", "missing:a"), content.lines())
        assertTrue(content.title, content.title.endsWith("5,000 to pay"))
        assertEquals("plus 1 without amount", content.summary)
        val (zen, airtel) = content.rows.filterIsInstance<WidgetRow.Item>()
        assertTrue(zen.details, zen.details.endsWith("5,000 · Kotak"))
        assertEquals("in 2 days", zen.time)
        assertEquals("Axis", airtel.details)
        assertEquals("in 12 days", airtel.time)
    }

    @Test fun billsByHowSoonTheyHaveToBePaid() {
        fun lineFor(due: String) = BillRows.build(JSONObject("""{"reminders":{"graceDays":3}}"""),
            JSONObject("""{"x":{"cardId":"z","amount":5,"dueDate":"$due"}}"""), today, false).rows
            .let { (it[0] as WidgetRow.Heading).title + ", " + (it[1] as WidgetRow.Item).time }
        assertEquals("Late, 4 days late", lineFor("2026-12-27"))
        assertEquals("Grace period, Last day", lineFor("2026-12-28"))
        assertEquals("Grace period, 1 day left", lineFor("2026-12-29"))
        assertEquals("Grace period, 2 days left", lineFor("2026-12-30"))
        assertEquals("Due this week, Today", lineFor("2026-12-31"))
        assertEquals("Due this week, Tomorrow", lineFor("2027-01-01"))
        assertEquals("Due this week, in 7 days", lineFor("2027-01-07"))
        assertEquals("Later, in 8 days", lineFor("2027-01-08"))
    }

    @Test fun nothingToPay() {
        assertEquals(WidgetContent("Nothing to pay", "", emptyList()), BillRows.build(JSONObject(), JSONObject(), today, true))
    }

    @Test fun tasksInTheOrderOfTheWebsite() {
        val tasks = """{
            "old":{"title":"Old","at":"2026-12-01"}, "new":{"title":"New","at":"2026-12-20"},
            "late":{"title":"Late","date":"2026-12-30"}, "soon":{"title":"Soon","date":"2027-01-02"},
            "star":{"title":"Star","star":true}, "left":{"done":true},
            "just":{"title":"Just","done":true,"doneAt":"2026-12-31T06:00:00.000Z"},
            "did":{"title":"Did","done":true,"doneAt":"2026-12-02T06:00:00.000Z"}}"""
        val open = listOf("task:star", "task:late", "task:soon", "task:new", "task:old", "# Done today 1")
        assertEquals(open + "task:just", todos(tasks).lines())
        assertEquals(open, todos(tasks, showDone = false).lines())
        assertEquals("5 open, 1 for today", todos(tasks).summary)
        assertEquals(listOf("Add a to-do"), todos("{}").lines())
    }

    @Test fun tasksOfSeveralLists() {
        val lists = JSONObject("""{"b":{"name":"Shop","at":"2"},"a":{"name":"Work","at":"1"},"junk":{"at":"0"}}""")
        val tasks = JSONObject("""{"x":{"title":"X"},"y":{"title":"Y","list":"b"},"z":{"title":"Z","list":"gone","at":"1"}}""")
        fun show(chosen: String?) = TodoRows.build(tasks, lists, chosen, today, false)
        assertEquals(listOf("main" to "To-do", "a" to "Work", "b" to "Shop"), TodoRows.lists(lists))
        assertEquals("Mine", TodoRows.lists(JSONObject("""{"main":{"name":"Mine"}}""")).single().second)
        assertEquals(listOf("# To-do 2", "task:z", "task:x", "# Shop 1", "task:y"), show(null).lines())
        assertEquals("All to-dos", show(null).title)
        assertEquals(listOf("task:y"), show("b").lines())
        assertEquals("Shop, 1 open", show("b").run { "$title, $summary" })
        assertEquals(listOf("Add a to-do"), show("a").lines())
        assertEquals(show(null), show("gone"))
        assertEquals("/tasks?list=b", (show("b").rows[0] as WidgetRow.Item).path)
    }

    @Test fun payingABillWithoutAmountAndTakingItBack() {
        val action = JSONObject("""{"paid":true,"day":"2026-12-31","at":"2026-12-31T06:00:00.000Z",
            "bill":{"cardId":"a","billDate":"2026-12-22","dueDate":"2027-01-12"}}""")
        val after = bills.also { Actions.apply(JSONObject(), it, JSONObject(), mapOf("bill:n" to action)) }
        assertEquals(listOf("# Due this week 1", "bill:x", "# Paid today 1", "bill:n"), bills(after).lines())
        assertEquals("n", Actions.sameStatement(after, action.getJSONObject("bill")))
        assertNull(Actions.sameStatement(bills, action.getJSONObject("bill")))
        Actions.apply(JSONObject(), after, JSONObject(), mapOf("bill:n" to action.put("paid", false)))
        assertEquals(bills(), bills(after))
    }

    @Test fun payingABillWithAmountAndTakingItBack() {
        val action = JSONObject("""{"paid":true,"day":"2026-12-31","at":"2026-12-31T06:00:00.000Z"}""")
        val after = bills.also { Actions.apply(JSONObject(), it, JSONObject(), mapOf("bill:x" to action)) }
        assertEquals(listOf("# Later 1", "missing:a", "# Paid today 1", "bill:x"), bills(after).lines())
        Actions.apply(JSONObject(), after, JSONObject(), mapOf("bill:x" to action.put("paid", false)))
        assertEquals(bills(), bills(after))
    }

    @Test fun tickingATask() {
        val tasks = JSONObject("""{"t":{"title":"Milk"}}""")
        val action = JSONObject("""{"done":true,"at":"2026-12-31T06:00:00.000Z"}""")
        Actions.apply(JSONObject(), JSONObject(), tasks, mapOf("task:t" to action, "task:gone" to action))
        assertEquals(1, tasks.length())
        assertEquals(listOf("Add a to-do", "# Done today 1", "task:t"), todos(tasks.toString()).lines())
    }
}
