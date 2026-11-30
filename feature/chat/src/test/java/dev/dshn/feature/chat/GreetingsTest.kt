package dev.dshn.feature.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import java.time.ZonedDateTime

class GreetingsTest {

    @Test
    fun hoursMapToPartsOfTheDay() {
        assertEquals(DayPart.LATE_NIGHT, dayPartOf(4))
        assertEquals(DayPart.EARLY_MORNING, dayPartOf(5))
        assertEquals(DayPart.EARLY_MORNING, dayPartOf(8))
        assertEquals(DayPart.MORNING, dayPartOf(9))
        assertEquals(DayPart.NOON, dayPartOf(11))
        assertEquals(DayPart.NOON, dayPartOf(12))
        assertEquals(DayPart.AFTERNOON, dayPartOf(13))
        assertEquals(DayPart.AFTERNOON, dayPartOf(17))
        assertEquals(DayPart.EVENING, dayPartOf(18))
        assertEquals(DayPart.EVENING, dayPartOf(22))
        assertEquals(DayPart.LATE_NIGHT, dayPartOf(23))
        assertEquals(DayPart.LATE_NIGHT, dayPartOf(0))
        assertNull(dayPartOf(null))
        assertNull(dayPartOf(24))
        assertNull(dayPartOf(-1))
    }

    @Test
    fun greetingFollowsTheTimeOfDay() {
        assertEquals("早上好", pickGreeting(7, 0, isZh = true).headline)
        assertEquals("下午好", pickGreeting(15, 0, isZh = true).headline)
        assertEquals("晚上好", pickGreeting(20, 0, isZh = true).headline)
        assertEquals("夜深了", pickGreeting(1, 0, isZh = true).headline)
        assertEquals("Good evening", pickGreeting(20, 0, isZh = false).headline)
    }

    @Test
    fun unknownTimeUsesTimeIndependentGreetings() {
        val g = pickGreeting(null, 0, isZh = true)
        assertEquals("你好", g.headline)
        assertEquals("今天想让我做点什么？", g.line)
        assertEquals("Hello", pickGreeting(null, 5, isZh = false).headline)
    }

    @Test
    fun seedPicksDifferentLinesAndHandlesNegativeSeeds() {
        val a = pickGreeting(15, 0, isZh = true).line
        val b = pickGreeting(15, 1, isZh = true).line
        assertNotEquals(a, b)
        assertEquals(a, pickGreeting(15, 3, isZh = true).line) // wraps around the 3 lines
        assertTrue(pickGreeting(15, -7, isZh = true).line.isNotBlank())
    }

    @Test
    fun clockThatIsUnsetOrThrowsCountsAsUnknown() {
        val ok = ZonedDateTime.of(2026, 11, 30, 21, 5, 0, 0, ZoneOffset.ofHours(8))
        assertEquals(21, currentHourOrNull { ok })
        assertNull(currentHourOrNull { ZonedDateTime.of(1970, 1, 1, 8, 0, 0, 0, ZoneOffset.UTC) })
        assertNull(currentHourOrNull { throw IllegalStateException("no clock") })
    }
}
