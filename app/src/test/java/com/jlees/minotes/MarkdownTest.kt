package com.jlees.minotes

import com.jlees.minotes.notes.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTest {
    @Test fun exportsInlineStylesAndLists() {
        val text = "Big\nbold and italic\ntodo\ndone\nitem"
        val p = paragraphs(text)
        val rt = RichText(text, listOf(
            Span(p[0].first, p[0].second, SpanType.SIZE, "1.75"), Span(p[0].first, p[0].second, SpanType.WEIGHT, "800"), // the Title style
            Span(p[1].first, p[1].first + 4, SpanType.WEIGHT, "700"),
            Span(p[1].first + 9, p[1].second, SpanType.ITALIC),
            Span(p[2].first, p[2].second, SpanType.PARA, "check"),
            Span(p[3].first, p[3].second, SpanType.PARA, "check", checked = true),
            Span(p[4].first, p[4].second, SpanType.PARA, "bullet", 1),
        ))
        assertEquals("# Big\n**bold** and *italic*\n- [ ] todo\n- [x] done\n  - item", toMarkdown(rt))
    }

    @Test fun escapesMarkdownCharacters() {
        assertEquals("2 \\* 3  \n\\- not a list", toMarkdown(RichText("2 * 3\n- not a list")))
    }

    @Test fun underlineColourAndHighlightUseHtml() {
        val rt = RichText("abc", listOf(Span(0, 1, SpanType.UNDERLINE), Span(1, 2, SpanType.HIGHLIGHT, "#FFD43B"), Span(2, 3, SpanType.COLOR, "#E5484D")))
        assertEquals("<u>a</u><mark>b</mark><span style=\"color:#E5484D\">c</span>", toMarkdown(rt))
    }

    @Test fun importsListsHeadingsAndStyles() {
        val rt = fromMarkdown("## Plan\n- [x] **done** thing\n  - sub\n1. first\nsome ~~old~~ `code` <u>u</u>")
        assertEquals("Plan\ndone thing\nsub\nfirst\nsome old code u", rt.text)
        fun has(type: SpanType, covered: String, value: String? = null) = assertTrue("$type over '$covered'", rt.spans.any { s ->
            s.type == type && rt.text.substring(s.start, s.end) == covered && (value == null || s.value == value)
        })
        has(SpanType.SIZE, "Plan", "1.4"); has(SpanType.WEIGHT, "Plan", "700") // "## ": the Heading style
        has(SpanType.WEIGHT, "done", "700")
        has(SpanType.STRIKE, "old"); has(SpanType.FONT, "code", "mono"); has(SpanType.UNDERLINE, "u")
        val paras = rt.spans.filter { it.type == SpanType.PARA }
        assertEquals(listOf("check" to 0, "bullet" to 1, "number" to 0), paras.map { it.value to it.level })
        assertTrue(paras[0].checked)
    }

    @Test fun theTextStylesAreHeadingsAndOtherSizesStaySizes() {
        val text = "Title\nHeading\nSub\nbig word"
        val p = paragraphs(text)
        val rt = RichText(text, listOf(
            Span(p[0].first, p[0].second, SpanType.SIZE, "1.75"), Span(p[0].first, p[0].second, SpanType.WEIGHT, "800"),
            Span(p[1].first, p[1].second, SpanType.SIZE, "1.4"), Span(p[1].first, p[1].second, SpanType.WEIGHT, "700"),
            Span(p[2].first, p[2].second, SpanType.SIZE, "1.15"), Span(p[2].first, p[2].second, SpanType.WEIGHT, "600"),
            Span(p[3].first + 4, p[3].second, SpanType.SIZE, "1.3"),
        ))
        val md = toMarkdown(rt)
        assertEquals("# Title\n## Heading\n### Sub\nbig <span style=\"font-size:1.3em\">word</span>", md)
        assertEquals(rt.spans.sortedBy { it.start }.map { Triple(it.type, it.value, rt.text.substring(it.start, it.end)) },
            fromMarkdown(md).let { b -> b.spans.sortedBy { it.start }.map { Triple(it.type, it.value, b.text.substring(it.start, it.end)) } })
    }

    @Test fun highlightColoursAColourAndASizeTogetherAndAlignmentComeBack() {
        val text = "Middle\nRight heading\nmarked coloured"
        val p = paragraphs(text)
        val rt = RichText(text, listOf(
            Span(p[0].first, p[0].second, SpanType.ALIGN, "center"),
            Span(p[1].first, p[1].second, SpanType.ALIGN, "end"),
            Span(p[1].first, p[1].second, SpanType.SIZE, "1.4"), Span(p[1].first, p[1].second, SpanType.WEIGHT, "700"),
            Span(p[2].first, p[2].first + 6, SpanType.HIGHLIGHT, "#69DB7C"),
            Span(p[2].first + 7, p[2].second, SpanType.COLOR, "#0090FF"), Span(p[2].first + 7, p[2].second, SpanType.SIZE, "1.5"),
        ))
        val md = toMarkdown(rt)
        assertEquals("<p align=\"center\">Middle</p>\n<h2 align=\"right\">Right heading</h2>\n" +
            "<mark style=\"background:#69DB7C\">marked</mark> <span style=\"color:#0090FF;font-size:1.5em\">coloured</span>", md)
        val back = fromMarkdown(md)
        assertEquals(text, back.text)
        assertEquals(rt.spans.map { Triple(it.type, it.value, rt.text.substring(it.start, it.end)) }.toSet(),
            back.spans.map { Triple(it.type, it.value, back.text.substring(it.start, it.end)) }.toSet())
    }

    @Test fun roundTripsANote() {
        val n = markdownToNote("# Trip\n\n- [ ] passport\n- [x] **tickets**\n\nNotes here", "file", "id", 1)
        assertEquals("Trip", n.title)
        val back = markdownToNote(noteToMarkdown(n), "file", "id", 1)
        assertEquals(n.title, back.title)
        assertEquals(n.body.text, back.body.text)
        assertEquals(n.body.spans.sortedBy { it.start }, back.body.spans.sortedBy { it.start })
    }

    @Test fun untitledFileUsesItsName() = assertEquals("groceries", markdownToNote("milk", "groceries", "id", 1).title)

    // a note without a title that opens with a big line keeps that line in its text after an export and import
    @Test fun untitledNoteOpeningWithABigLineStaysUntitled() {
        val body = RichText("Big\nsmall", listOf(Span(0, 3, SpanType.SIZE, "2.0")))
        val back = markdownToNote(noteToMarkdown(Note("a", "", body)), "Untitled", "id", 1)
        assertEquals("", back.title)
        assertEquals("Big\nsmall", back.body.text)
        assertEquals("plain notes stay plain", "milk", noteToMarkdown(Note("b", "", RichText("milk"))))
    }

    // a note without a title, exported as "Untitled 2.md", comes back without one (not titled after its file)
    @Test fun exportedUntitledComesBackUntitled() {
        assertEquals("", markdownToNote("milk", "Untitled 2", "id", 1).title)
        assertEquals("", markdownToNote("milk", "Untitled", "id", 1).title)
        assertEquals("Untitled ideas", markdownToNote("milk", "Untitled ideas", "id", 1).title)
    }

    @Test fun escapedMarkersStayText() = assertEquals("a*b*c", fromMarkdown("a\\*b\\*c").text)

    @Test fun aQuoteGoesOutMarkedAndComesBack() {
        val rt = RichText("a\nq1\nq2\nb", listOf(Span(2, 4, SpanType.BLOCK, BlockKinds.QUOTE), Span(5, 7, SpanType.BLOCK, BlockKinds.QUOTE)))
        assertEquals("a\n> q1  \n> q2\n\nb", toMarkdown(rt)) // the blank line ends the quote, so "b" isn't read into it
        assertEquals(rt, fromMarkdown(toMarkdown(rt)))
    }

    @Test fun aCalloutGoesOutAsAGitHubNoteAndComesBack() {
        val rt = RichText("n1\nn2", listOf(Span(0, 2, SpanType.BLOCK, BlockKinds.CALLOUT), Span(3, 5, SpanType.BLOCK, BlockKinds.CALLOUT)))
        assertEquals("> [!NOTE]\n> n1  \n> n2", toMarkdown(rt))
        assertEquals(rt, fromMarkdown(toMarkdown(rt)))
        assertEquals(BlockKinds.CALLOUT, fromMarkdown("> [!WARNING]\n> careful").spans.single { it.type == SpanType.BLOCK }.value)
    }

    @Test fun codeGoesOutFencedAndAsTyped() {
        val rt = RichText("a\nval x = *1*\nb", listOf(Span(2, 13, SpanType.BLOCK, BlockKinds.CODE)))
        assertEquals("a\n```\nval x = *1*\n```\nb", toMarkdown(rt))
        assertEquals(rt, fromMarkdown(toMarkdown(rt)))
    }

    @Test fun textThatLooksLikeAQuoteOrFenceStaysText() {
        for (t in listOf("> not a quote", "```")) assertEquals(RichText(t), fromMarkdown(toMarkdown(RichText(t))))
    }

    @Test fun aDividerGoesOutAsARuleAndComesBack() {
        val rt = RichText("a\n\uFFFC\nb", listOf(Span(2, 3, SpanType.DIVIDER)))
        assertEquals("a  \n\n---\n\nb", toMarkdown(rt))
        assertEquals(rt, fromMarkdown(toMarkdown(rt)))
    }

    @Test fun aLineOfDashesTypedAsTextStaysText() {
        val rt = RichText("---")
        assertEquals(rt, fromMarkdown(toMarkdown(rt)))
    }

    @Test fun aSizeFromAFileStaysInsideTheSizeBox() {
        // 11em (an 11 pt size pasted on the web, before it was caught) would be eleven times the page's text
        val rt = markdownToNote("# T\n\n<span style=\"font-size:11em\">huge</span>", "", "id", 0).body
        assertEquals("4.0", rt.spans.single { it.type == SpanType.SIZE }.value)
    }

    @Test fun aLineStartingWithATagIsWrittenAsItIsSoOtherAppsSeeTheTag() {
        assertEquals("#home buy milk", toMarkdown(RichText("#home buy milk")))
        assertEquals("\\# not a heading", toMarkdown(RichText("# not a heading"))) // a real heading's start is still escaped
        assertEquals("#home buy milk", markdownToNote("# T\n\n#home buy milk", "", "id", 0).body.text)
    }
}
