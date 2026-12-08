package com.kai.assistant.standalone.evolution

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class QuietPathTest {

    @Test
    fun quietHoursDefaultMidnightToSix() {
        assertTrue(QuietPath.isQuietHour(0))
        assertTrue(QuietPath.isQuietHour(5))
        assertFalse(QuietPath.isQuietHour(6))
        assertFalse(QuietPath.isQuietHour(12))
        assertFalse(QuietPath.isQuietHour(23))
    }

    @Test
    fun wrappingQuietWindow() {
        assertTrue(QuietPath.isQuietHour(23, startHour = 22, endHour = 5))
        assertTrue(QuietPath.isQuietHour(3, startHour = 22, endHour = 5))
        assertFalse(QuietPath.isQuietHour(10, startHour = 22, endHour = 5))
    }

    @Test
    fun consolidatingForcesQuietEvenWhenDisabled() {
        assertTrue(
            QuietPath.shouldStayQuiet(
                quietEnabled = false,
                hourOfDay = 15,
                consolidating = true,
            ),
        )
        assertFalse(
            QuietPath.shouldStayQuiet(
                quietEnabled = false,
                hourOfDay = 15,
                consolidating = false,
            ),
        )
    }

    @Test
    fun replyOrQuietReturnsSentinel() {
        assertEquals(QuietPath.NO_REPLY, QuietPath.replyOrQuiet(quiet = true, normalReply = "hi"))
        assertEquals("hi", QuietPath.replyOrQuiet(quiet = false, normalReply = "hi"))
    }

    @Test
    fun sleepWorkerDelayIsPositiveUntilQuietStart() {
        val now = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 14)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val delay = SleepTimeConsolidationWorker.millisUntilNextQuietWindow(now, startHour = 0)
        assertTrue(delay > 0)
        // From 14:00 to next midnight is under 24h.
        assertTrue(delay < 24L * 60 * 60 * 1000)
    }
}
