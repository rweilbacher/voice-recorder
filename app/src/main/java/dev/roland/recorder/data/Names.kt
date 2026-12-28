package dev.roland.recorder.data

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** File naming rules. Names here never include the extension. */
object Names {
    // ':' is not allowed in Android file names, so the time is written 14-05.
    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm")
    private val datePrefix = Regex("""^\d{4}-\d{2}-\d{2}(?= |$)""")
    private val timeOnly = Regex("""^(\d{2})-(\d{2})( \(\d+\))?$""")

    fun forTime(time: LocalDateTime): String = stamp.format(time)

    /** Adds " (1)", " (2)" and so on until the name is free. */
    fun unique(name: String, taken: Collection<String>): String {
        val used = taken.mapTo(HashSet()) { it.lowercase() }
        if (name.lowercase() !in used) return name
        return generateSequence(1) { it + 1 }.map { "$name ($it)" }.first { it.lowercase() !in used }
    }

    fun date(name: String): String? = datePrefix.find(name)?.value

    /** Where the part after the ISO date starts. This part is preselected when renaming. */
    fun editableStart(name: String): Int {
        val date = date(name) ?: return 0
        return minOf(date.length + 1, name.length)
    }

    /** Short title for lists: the name without its date, with a plain time shown as 14:05. */
    fun title(name: String): String {
        val rest = name.substring(editableStart(name)).ifBlank { return name }
        return timeOnly.matchEntire(rest)?.let { "${it.groupValues[1]}:${it.groupValues[2]}${it.groupValues[3]}" } ?: rest
    }

    fun sanitize(input: String): String =
        input.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "-").trim().trimStart('.').trimEnd('.', ' ').take(120).trim()
}
