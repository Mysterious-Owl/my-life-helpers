package com.mylifehelpers.widget

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class TodoRowsTest {
    private val today = LocalDate.parse("2026-12-31")
    private val config get() = JSONObject("""{"creditCards":{
        "a":{"name":"Airtel","bank":"Axis","billDay":22,"dueDay":12},
        "b":{"name":"Coral","bank":"ICICI","billDay":2,"dueDay":20,"skippedBill":"2026-12-02"},
        "c":{"name":"Zen","bank":"Kotak","billDay":5,"dueDay":2}}}""")
    private val bills get() = JSONObject("""{
        "x":{"cardId":"c","amount":5000,"billDate":"2026-12-05","dueDate":"2027-01-02","isPaid":false}}""")

    private fun rows(bills: JSONObject = this.bills, tasks: String = "{}", config: JSONObject = this.config) =
        TodoRows.build(config, bills, JSONObject(tasks), today)
    private fun List<TodoRow>.keys() = map { if (it is TodoRow.Item) it.key else (it as TodoRow.Heading).title }

    @Test fun billsWithAndWithoutAmount() {
        val rows = rows()
        assertEquals(listOf("Card bills", "bill:x", "missing:a"), rows.keys())
        val zen = rows[1] as TodoRow.Item
        assertEquals("Zen", zen.title)
        assertTrue(zen.amount, zen.amount.endsWith("5,000"))
        assertEquals("2 Jan", zen.date)
        assertTrue(zen.urgent)
        assertFalse((rows[2] as TodoRow.Item).urgent)
    }

    @Test fun tasksInTheOrderOfTheWebsite() {
        val rows = rows(JSONObject(), """{
            "old":{"title":"Old","at":"2026-12-01"}, "new":{"title":"New","at":"2026-12-20"},
            "late":{"title":"Late","date":"2026-12-30"}, "soon":{"title":"Soon","date":"2027-01-02"},
            "star":{"title":"Star","star":true}, "left":{"done":true},
            "just":{"title":"Just","done":true,"doneAt":"2026-12-31T06:00:00.000Z"},
            "did":{"title":"Did","done":true,"doneAt":"2026-12-02T06:00:00.000Z"}}""", JSONObject())
        assertEquals(listOf("To-do", "task:star", "task:late", "task:soon", "task:new", "task:old", "Done today", "task:just"), rows.keys())
        assertEquals("Yesterday", (rows[2] as TodoRow.Item).date)
    }

    @Test fun payingABillWithoutAmountAndTakingItBack() {
        val action = JSONObject("""{"paid":true,"day":"2026-12-31","at":"2026-12-31T06:00:00.000Z",
            "bill":{"cardId":"a","billDate":"2026-12-22","dueDate":"2027-01-12"}}""")
        val after = bills.also { Actions.apply(JSONObject(), it, JSONObject(), mapOf("bill:n" to action)) }
        assertEquals(listOf("Card bills", "bill:x", "Done today", "bill:n"), rows(after).keys())
        assertEquals("n", Actions.sameStatement(after, action.getJSONObject("bill")))
        assertNull(Actions.sameStatement(bills, action.getJSONObject("bill")))
        Actions.apply(JSONObject(), after, JSONObject(), mapOf("bill:n" to action.put("paid", false)))
        assertEquals(rows().keys(), rows(after).keys())
    }

    @Test fun payingABillWithAmountAndTakingItBack() {
        val action = JSONObject("""{"paid":true,"day":"2026-12-31","at":"2026-12-31T06:00:00.000Z"}""")
        val after = bills.also { Actions.apply(JSONObject(), it, JSONObject(), mapOf("bill:x" to action)) }
        assertEquals(listOf("Card bills", "missing:a", "Done today", "bill:x"), rows(after).keys())
        Actions.apply(JSONObject(), after, JSONObject(), mapOf("bill:x" to action.put("paid", false)))
        assertEquals(rows().keys(), rows(after).keys())
    }

    @Test fun tickingATask() {
        val tasks = JSONObject("""{"t":{"title":"Milk"}}""")
        val action = JSONObject("""{"done":true,"at":"2026-12-31T06:00:00.000Z"}""")
        Actions.apply(JSONObject(), JSONObject(), tasks, mapOf("task:t" to action, "task:gone" to action))
        assertEquals(1, tasks.length())
        assertEquals(listOf("Done today", "task:t"), rows(JSONObject(), tasks.toString(), JSONObject()).keys())
    }
}
