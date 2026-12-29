package org.scrib.transcriber

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceRecorderTimerTest {

    @Test
    fun tracksElapsedWhileRunning() {
        var now = 1_000L
        val timer = RecordingTimer { now }

        timer.start()
        assertFalse(timer.isPaused)
        assertEquals(0L, timer.elapsedMs())

        now = 2_500L
        assertEquals(1_500L, timer.elapsedMs())

        now = 5_000L
        assertEquals(4_000L, timer.elapsedMs())
    }

    @Test
    fun freezesElapsedAcrossPauseInterval() {
        var now = 0L
        val timer = RecordingTimer { now }

        timer.start()
        now = 3_000L
        timer.pause()
        assertTrue(timer.isPaused)
        assertEquals(3_000L, timer.elapsedMs())

        now = 10_000L
        assertEquals(3_000L, timer.elapsedMs())
    }

    @Test
    fun resumesAcrossMultiplePauseResumeCycles() {
        var now = 100L
        val timer = RecordingTimer { now }

        timer.start()
        now = 1_100L
        timer.pause()
        assertEquals(1_000L, timer.elapsedMs())

        now = 6_100L
        timer.resume()
        assertFalse(timer.isPaused)
        now = 8_600L
        assertEquals(3_500L, timer.elapsedMs())

        timer.pause()
        now = 20_000L
        assertEquals(3_500L, timer.elapsedMs())

        timer.resume()
        now = 20_500L
        assertEquals(4_000L, timer.elapsedMs())
    }

    @Test
    fun doublePauseAndDoubleResumeAreIdempotent() {
        var now = 500L
        val timer = RecordingTimer { now }

        timer.start()
        now = 2_500L
        timer.pause()
        now = 5_000L
        timer.pause()
        assertEquals(2_000L, timer.elapsedMs())

        timer.resume()
        now = 6_000L
        timer.resume()
        now = 7_500L
        assertEquals(4_500L, timer.elapsedMs())
    }

    @Test
    fun resetClearsAccumulatedTimeAndPauses() {
        var now = 0L
        val timer = RecordingTimer { now }

        timer.start()
        now = 4_200L
        timer.reset()

        assertTrue(timer.isPaused)
        assertEquals(0L, timer.elapsedMs())
    }
}
