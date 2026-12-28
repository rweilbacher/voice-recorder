package dev.roland.recorder

import dev.roland.recorder.transcribe.Piece
import dev.roland.recorder.transcribe.Pieces
import dev.roland.recorder.transcribe.SPEECH_RATE
import dev.roland.recorder.transcribe.Span
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PiecesTest {
    private fun at(seconds: Double) = Math.round(seconds * SPEECH_RATE)
    private fun span(from: Double, to: Double) = Span(at(from), at(to))

    @Test fun cutsAtTheLongestPauses() {
        val speech = listOf(span(0.5, 5.0), span(5.8, 9.0), span(9.3, 13.0), span(13.3, 16.0))
        val pieces = Pieces.split(speech, at(17.0), at(12.0))
        assertEquals(listOf(speech.take(1), speech.drop(1)), pieces.map { it.speech })
        // They meet in the middle of the pause and reach the ends of the recording.
        assertEquals(listOf(span(0.0, 5.4), span(5.4, 17.0)), pieces.map { it.sound })
    }

    @Test fun leavesOutLongSilence() {
        val pieces = Pieces.split(listOf(span(10.0, 15.0), span(60.0, 65.0)), at(100.0), at(12.0))
        assertEquals(listOf(span(8.0, 15.5), span(59.5, 67.0)), pieces.map { it.sound })
    }

    @Test fun handlesVeryLongRecordings() {
        val speech = (0 until 5000).map { span(it * 3.0, it * 3.0 + 2 + it / 10_000.0) }
        val pieces = Pieces.split(speech, at(15_000.0), at(12.0))
        assertEquals(speech, pieces.flatMap { it.speech })
        assertTrue(pieces.all { it.speech.last().end - it.speech.first().start <= at(12.0) })
    }

    @Test fun copesWithNothingAndWithNoPauses() {
        assertEquals(emptyList<Piece>(), Pieces.split(emptyList(), at(5.0), at(12.0)))
        val endless = Pieces.split(listOf(span(0.0, 20.0)), at(20.0), at(12.0)).single()
        assertNull(Pieces.halve(endless))
    }

    @Test fun noticesSkippedSpeech() {
        val piece = Pieces.split(listOf(span(0.0, 4.0), span(4.5, 9.0), span(9.4, 9.7)), at(10.0), at(12.0)).single()
        val first = (0..20).map { at(it * 0.2) }
        val second = (0..20).map { at(4.5 + it * 0.2) }
        assertTrue(Pieces.skipsSpeech(piece, first))
        assertFalse(Pieces.skipsSpeech(piece, first + second)) // A cough or an "um" without text is fine.
    }

    @Test fun noticesTooLittleText() {
        val piece = Pieces.split(listOf(span(0.0, 3.0), span(3.5, 5.5)), at(6.0), at(12.0)).single()
        assertTrue(Pieces.tooShort(piece, "Ja, genau."))
        assertFalse(Pieces.tooShort(piece, "Dann habe ich noch mal angerufen."))
        val short = Pieces.split(listOf(span(0.0, 1.0)), at(1.0), at(12.0)).single()
        assertFalse(Pieces.tooShort(short, "")) // A cough.
    }

    @Test fun longPausesStartParagraphsAndEmptyPiecesLeaveNoTrace() {
        fun piece(from: Double, to: Double) = Piece(listOf(span(from, to)), span(from, to))
        val text = Pieces.join(listOf(piece(0.0, 5.0) to " Hallo.", piece(5.3, 9.0) to "And then", piece(9.4, 9.8) to "", piece(12.0, 14.0) to "weiter."))
        assertEquals("Hallo. And then\n\nweiter.", text)
    }
}
