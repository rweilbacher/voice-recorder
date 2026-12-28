package dev.roland.recorder

import dev.roland.recorder.data.Names
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime

class NamesTest {
    @Test fun `name has ISO date and minutes`() =
        assertEquals("2026-01-05 09-07", Names.forTime(LocalDateTime.of(2026, 1, 5, 9, 7, 59)))

    @Test fun `conflicts are numbered`() {
        assertEquals("a", Names.unique("a", listOf("b")))
        assertEquals("a (1)", Names.unique("a", listOf("A")))
        assertEquals("a (2)", Names.unique("a", listOf("a", "a (1)")))
    }

    @Test fun `renaming preselects everything after the date`() {
        for (rest in listOf("09-07", "09-07 (1)", "Band rehearsal")) {
            val name = "2026-01-05 $rest"
            assertEquals(rest, name.substring(Names.editableStart(name)))
        }
        assertEquals(0, Names.editableStart("No date"))
        assertEquals(10, Names.editableStart("2026-01-05"))
    }

    @Test fun `titles`() {
        assertEquals("09:07 (1)", Names.title("2026-01-05 09-07 (1)"))
        assertEquals("Band", Names.title("2026-01-05 Band"))
        assertEquals("2026-01-05", Names.title("2026-01-05"))
    }

    @Test fun `unsafe characters are replaced`() {
        assertEquals("a-b- c", Names.sanitize(" a/b: c. "))
        assertEquals("", Names.sanitize("  .. "))
    }
}
