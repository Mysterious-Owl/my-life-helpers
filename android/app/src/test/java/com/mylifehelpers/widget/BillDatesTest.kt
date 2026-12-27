package com.mylifehelpers.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class BillDatesTest {
    private fun d(text: String) = LocalDate.parse(text)

    @Test fun lastOn() {
        assertEquals(d("2026-12-05"), BillDates.lastOn(5, d("2026-12-05")))
        assertEquals(d("2026-11-05"), BillDates.lastOn(5, d("2026-12-04")))
        assertEquals(d("2027-02-28"), BillDates.lastOn(31, d("2027-03-01")))
        assertEquals(d("2028-02-29"), BillDates.lastOn(31, d("2028-02-29")))
    }

    @Test fun nextAfter() {
        assertEquals(d("2027-01-08"), BillDates.nextAfter(8, d("2026-12-20")))
        assertEquals(d("2027-01-05"), BillDates.nextAfter(5, d("2026-12-05")))
        assertEquals(d("2027-02-28"), BillDates.nextAfter(31, d("2027-01-31")))
    }

    @Test fun billMustBeAddedWithinThreeDays() {
        assertFalse(BillDates.shouldBeAdded(d("2026-12-05"), d("2026-12-07")))
        assertTrue(BillDates.shouldBeAdded(d("2026-12-05"), d("2026-12-08")))
    }
}
