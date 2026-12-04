package com.jlees.minotes

import com.jlees.minotes.notes.markdownToNote
import com.jlees.minotes.notes.noteToMarkdown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The web app's sample notes (web/test/fixtures) through the app's Markdown and back: every one comes back exactly. The
 * web editor checks the same samples (web/test/mimd.test.mjs), so a note edited on the web returns to the phone as it was.
 */
class MarkdownFixturesTest {
    @Test fun everySampleComesBackExactly() {
        val dir = File("../web/test/fixtures")
        val files = dir.listFiles { f -> f.extension == "md" }.orEmpty().sortedBy { it.name }
        assertTrue("samples in ${dir.absolutePath}", files.isNotEmpty())
        for (f in files) {
            val md = f.readText()
            assertEquals(f.name, md, noteToMarkdown(markdownToNote(md, "Untitled", "id", 0)))
        }
    }
}
