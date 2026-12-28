package dev.roland.recorder.transcribe

/** A stretch of sound, in samples. */
data class Span(val start: Long, val end: Long) {
    val length get() = end - start
}

/** What the model gets in one go: the stretches of [speech] in it, and the [sound] around them that it hears. */
data class Piece(val speech: List<Span>, val sound: Span)

/**
 * Splits a recording into short pieces, cut only at pauses.
 *
 * Whole recordings must not go to the model in one go: when the language changes in a long stretch, it silently
 * leaves out sentences.
 */
object Pieces {
    private const val LONG_PAUSE = 2L * SPEECH_RATE
    private const val MARGIN = SPEECH_RATE / 2L

    fun split(speech: List<Span>, length: Long, longest: Long): List<Piece> {
        if (speech.isEmpty()) return emptyList()
        val whole = Piece(speech, Span(maxOf(0, speech.first().start - LONG_PAUSE), maxOf(speech.last().end, minOf(length, speech.last().end + LONG_PAUSE))))
        val done = ArrayList<Piece>()
        val open = ArrayDeque(listOf(whole))
        while (open.isNotEmpty()) {
            val piece = open.removeFirst()
            val halves = if (piece.speech.last().end - piece.speech.first().start > longest) halve(piece) else null
            if (halves == null) done += piece
            else { open.addFirst(halves.second); open.addFirst(halves.first) }
        }
        return done
    }

    /**
     * Cuts at the longest pause, which is the likeliest end of a sentence. Cutting at a short hesitation garbles the
     * words around it. Returns null if there's no pause.
     */
    fun halve(piece: Piece): Pair<Piece, Piece>? {
        val speech = piece.speech
        if (speech.size < 2) return null
        val cut = (1 until speech.size).maxBy { speech[it].start - speech[it - 1].end }
        val before = speech[cut - 1].end
        val after = speech[cut].start
        // Both sides meet in the middle of a short pause, so words that sounded like a pause still get heard.
        val margin = if (after - before < LONG_PAUSE) (after - before) / 2 else MARGIN
        return Piece(ArrayList(speech.subList(0, cut)), Span(piece.sound.start, before + margin)) to
            Piece(ArrayList(speech.subList(cut, speech.size)), Span(after - margin, piece.sound.end))
    }

    /** True if some stretch of speech got next to no text. [heard] holds the position of each bit of text. */
    fun skipsSpeech(piece: Piece, heard: List<Long>): Boolean = piece.speech.any { s ->
        s.length > SPEECH_RATE * 4 / 5 && heard.count { it in s.start - SLACK..s.end + SLACK } < s.length.toFloat() / SPEECH_RATE
    }

    /** The same for a model that doesn't say when it heard what: true if the text is much too short for the speech. */
    fun tooShort(piece: Piece, text: String): Boolean {
        val seconds = piece.speech.sumOf { it.length }.toFloat() / SPEECH_RATE
        return seconds > 1.5f && text.count { it.isLetterOrDigit() } < seconds * FEWEST_LETTERS
    }

    /** Joins the text of the pieces. A long pause starts a new paragraph. */
    fun join(texts: List<Pair<Piece, String>>): String = buildString {
        var previousEnd = 0L
        for ((piece, raw) in texts) {
            val text = raw.trim()
            if (text.isEmpty()) continue
            if (isNotEmpty()) append(if (piece.speech.first().start - previousEnd >= LONG_PAUSE) "\n\n" else " ")
            append(text)
            previousEnd = piece.speech.last().end
        }
    }

    private const val FEWEST_LETTERS = 5 // Per second. Even slow speech has about eight.
    private const val SLACK = SPEECH_RATE * 3 / 10
}
