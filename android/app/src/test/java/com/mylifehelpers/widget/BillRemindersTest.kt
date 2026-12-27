package com.mylifehelpers.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class BillRemindersTest {
    private fun d(text: String) = LocalDate.parse(text)
    private fun bill(due: String, amount: Double = 12480.0, id: String = "b1") =
        UnpaidBill(id, "Amazon Pay (ICICI)", amount, d(due), d(due).plusDays(3))
    private fun missing(billDate: String, due: String, id: String = "c1") =
        MissingBill(id, "Cashback (SBI)", d(billDate), d(due), d(due).plusDays(3))
    private fun unpaidOn(today: String, bill: UnpaidBill) = BillReminders.plan(listOf(bill), emptyList(), d(today)).singleOrNull()
    private fun missingOn(today: String, vararg bills: MissingBill) = BillReminders.plan(emptyList(), bills.toList(), d(today))

    @Test fun startsTwoDaysBefore() {
        assertNull(unpaidOn("2026-12-23", bill("2026-12-26")))
        val reminder = unpaidOn("2026-12-24", bill("2026-12-26"))!!
        assertEquals("Amazon Pay (ICICI) is due on 26 Dec", reminder.title)
        assertTrue(reminder.text, reminder.text.endsWith("12,480, in 2 days"))
        assertNotNull(reminder.paid)
    }

    @Test fun beforeTheDueDateIsHeardOnce() {
        val first = unpaidOn("2026-12-24", bill("2026-12-26"))!!
        val second = unpaidOn("2026-12-25", bill("2026-12-26"))!!
        assertEquals(first.early, second.early)
        assertTrue(second.text.endsWith("tomorrow"))
        // A new due date counts as new
        assertTrue(first.early != unpaidOn("2026-12-25", bill("2026-12-27"))!!.early)
        assertNull(unpaidOn("2026-12-26", bill("2026-12-26"))!!.early)
    }

    @Test fun onTheDayAndLate() {
        assertEquals("Amazon Pay (ICICI) is due today", unpaidOn("2026-12-26", bill("2026-12-26"))!!.title)
        val late = unpaidOn("2026-12-27", bill("2026-12-26"))!!
        assertEquals("Amazon Pay (ICICI) bill is not paid", late.title)
        assertTrue(late.text.endsWith("was due 26 Dec. Grace period ends 29 Dec."))
        assertTrue(unpaidOn("2026-12-29", bill("2026-12-26"))!!.text.endsWith("Today is the last grace day."))
        assertTrue(unpaidOn("2027-01-05", bill("2026-12-26"))!!.text.endsWith("Grace period ended 29 Dec."))
    }

    @Test fun overMonthAndYearEnds() {
        assertTrue(unpaidOn("2026-12-31", bill("2027-01-02"))!!.text.endsWith("in 2 days"))
        assertTrue(unpaidOn("2027-02-27", bill("2027-03-01"))!!.text.endsWith("in 2 days"))
        assertTrue(unpaidOn("2028-02-28", bill("2028-03-01"))!!.text.endsWith("in 2 days"))
        assertNull(unpaidOn("2028-02-27", bill("2028-03-01")))
    }

    @Test fun addedWithoutAnAmount() {
        assertEquals("Amount not added, in 2 days", unpaidOn("2026-12-24", bill("2026-12-26", 0.0))!!.text)
    }

    @Test fun noAmountIsAskedForThenRemindedLikeAnyBill() {
        val bill = missing("2026-12-16", "2027-01-05")
        assertTrue(missingOn("2026-12-18", bill).isEmpty())
        val asked = missingOn("2026-12-19", bill).single()
        assertEquals("Cashback (SBI) bill has no amount yet", asked.title)
        assertEquals("Due on 5 Jan", asked.text)
        assertEquals(bill, asked.noAmount)

        val early = missingOn("2027-01-03", bill).single()
        assertEquals("missing:c1", early.tag)
        assertEquals("Due on 5 Jan, in 2 days", early.text)
        assertNotNull(early.early)
        assertEquals("Due today", missingOn("2027-01-05", bill).single().text)
        assertEquals("It was due 5 Jan. Grace period ends 8 Jan.", missingOn("2027-01-06", bill).single().text)
    }

    @Test fun dueSoonAfterTheBillDate() {
        // Due 2 days after the statement: no need to wait 3 days to ask for it.
        assertEquals("Due on 7 Dec, in 2 days", missingOn("2026-12-05", missing("2026-12-05", "2026-12-07")).single().text)
    }

    @Test fun severalWithoutAmountShareOne() {
        val plan = missingOn("2026-12-24", missing("2026-12-16", "2027-01-05"), missing("2026-12-17", "2027-01-06", "c2"),
            missing("2026-12-05", "2026-12-25", "c3"))
        assertEquals(listOf("missing:c3", BillReminders.MISSING), plan.map { it.tag })
        assertEquals("Add 2 card bills", plan[1].title)
        assertEquals("Cashback (SBI): due on 5 Jan\nCashback (SBI): due on 6 Jan", plan[1].text)
    }
}
