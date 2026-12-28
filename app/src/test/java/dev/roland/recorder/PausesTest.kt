package dev.roland.recorder

import dev.roland.recorder.transcribe.Pauses
import dev.roland.recorder.transcribe.Span
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PausesTest {
    private fun moments(vararg parts: Pair<Int, Float>) = parts.flatMap { (n, p) -> List(n) { p } }.toFloatArray()
    private fun span(from: Int, to: Int) = Span(from * 512L, to * 512L)

    @Test fun findsSpeechBetweenPauses() {
        val likely = moments(20 to 0f, 40 to .9f, 4 to 0f, 10 to .2f, 30 to 0f, 2 to .9f, 30 to 0f, 25 to .5f)
        // The short dip and the soft ending belong to the first stretch, and the click in between is ignored.
        assertEquals(listOf(span(18, 74), span(134, 161)), Pauses.speech(likely))
    }

    @Test fun staysSilentForSilence() = assertEquals(emptyList<Span>(), Pauses.speech(moments(500 to .1f)))

    @Test fun cutsEndlessSpeechAtItsWeakestMoment() {
        val likely = moments(400 to 1f, 5 to .4f, 1000 to 1f)
        val spans = Pauses.speech(likely)
        assertEquals(span(0, 402), spans[0])
        assertTrue(spans.all { it.length <= 21 * 16_000 })
        assertTrue(spans.zipWithNext().all { (a, b) -> a.end == b.start })
        assertEquals(1405 * 512L, spans.last().end)
    }
}
