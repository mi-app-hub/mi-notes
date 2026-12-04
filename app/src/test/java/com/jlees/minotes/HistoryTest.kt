package com.jlees.minotes

import com.jlees.minotes.history.Version
import com.jlees.minotes.history.withVersion
import com.jlees.minotes.notes.RichText
import org.junit.Assert.assertEquals
import org.junit.Test

/** A note's Version History: newest first, no two the same in a row, at most 30. */
class HistoryTest {
    @Test fun versionsAreKeptNewestFirstWithoutRepeatsUpToTheLimit() {
        var list = emptyList<Version>()
        list = withVersion(list, Version(1, "A", RichText("one")))
        list = withVersion(list, Version(2, "A", RichText("two")))
        list = withVersion(list, Version(3, "A", RichText("two"))) // the same as the newest: not kept twice
        assertEquals(listOf(2L, 1L), list.map { it.at })
        repeat(40) { list = withVersion(list, Version(10L + it, "A", RichText("v$it"))) }
        assertEquals(30, list.size)
        assertEquals(49L, list.first().at)
    }
}
