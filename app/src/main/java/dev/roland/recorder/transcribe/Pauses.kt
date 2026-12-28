package dev.roland.recorder.transcribe

/** Finds the stretches of speech from how likely each short moment is to be speech. */
object Pauses {
    const val WINDOW = 512

    private const val STARTS = 0.3f
    private const val ENDS = 0.15f
    private const val SHORTEST_PAUSE = SPEECH_RATE / 5 / WINDOW
    private const val SHORTEST_SPEECH = SPEECH_RATE / 10 / WINDOW
    /** The finder reacts a moment late, so speech starts a little earlier than it says. */
    private const val LEAD = 2
    private const val LONGEST = 20 * SPEECH_RATE / WINDOW

    /** [likely] has one value from 0 to 1 per [WINDOW] samples. */
    fun speech(likely: FloatArray): List<Span> {
        val spans = ArrayList<IntRange>()
        var start = -1
        var quiet = 0
        fun close(end: Int) {
            if (end - start >= SHORTEST_SPEECH) spans += maxOf(start - LEAD, spans.lastOrNull()?.let { it.last + 1 } ?: 0) until end
            start = -1
            quiet = 0
        }
        for ((i, p) in likely.withIndex()) {
            if (start < 0) {
                if (p >= STARTS) start = i
            } else if (p < ENDS) {
                if (++quiet > SHORTEST_PAUSE) close(i + 1 - quiet)
            } else {
                quiet = 0
            }
        }
        if (start >= 0) close(likely.size - quiet)
        return spans.flatMap { shorten(it, likely) }.map { Span(it.first.toLong() * WINDOW, (it.last + 1L) * WINDOW) }
    }

    /** Someone who talks on without a pause is cut at the moment that sounds least like speech. */
    private fun shorten(span: IntRange, likely: FloatArray): List<IntRange> {
        val parts = ArrayList<IntRange>()
        var rest = span
        while (rest.last - rest.first >= LONGEST) {
            val cut = (rest.first + LONGEST / 2..rest.first + LONGEST).minBy { i -> (i - 2..i + 2).sumOf { likely[it.coerceIn(rest)].toDouble() } }
            parts += rest.first until cut
            rest = cut..rest.last
        }
        parts += rest
        return parts
    }
}
