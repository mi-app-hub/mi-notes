// Notes to and from Markdown, so a note can leave mi. (share, export), sync with Google Drive and its web app, and come
// back in (import) in a format every notes app and text editor reads. mi.'s Markdown carries everything the editor can do,
// so a note edited elsewhere comes back as it was: the text styles as headings (Title "# ", Heading "## ", Subheading
// "### "), and what Markdown has no syntax for as the small HTML it allows: <u>, a highlight's colour in <mark style>,
// a colour and a size in one <span style>, and an alignment in <p align> / <hN align>. The web app (web/src/mimd.js)
// writes and reads exactly the same. Pure Kotlin, tested in MarkdownTest.
package com.jlees.minotes.notes

private data class Look(val bold: Boolean, val italic: Boolean, val strike: Boolean, val underline: Boolean, val mark: String?, val code: Boolean, val color: String?, val size: Float?)

/**
 * The editor's text styles (editor/Formatting.kt TextStyle: keep in step) as Markdown headings: a paragraph wholly in one
 * of these sizes and weights is "# ", "## " or "### ". Any other size stays a size (<span style="font-size">).
 */
private val HEADINGS = listOf(Triple("# ", 1.75f, 800), Triple("## ", 1.4f, 700), Triple("### ", 1.15f, 600))
/** A highlight with no colour given (<mark>, ==text==) is the editor's first highlight, yellow. */
private const val DEFAULT_MARK = "#FFD43B"

/**
 * A note as Markdown: its title as a heading (when it has one), then its body. A picture or PDF in it is a line of its
 * own where it sits, blank lines around it: `![name](attachments/<file>)` for a picture, `[name](attachments/<file>)`
 * for a PDF. (mi. Notes on the Web writes them the same way, web/src/mimd.js.)
 */
fun noteToMarkdown(n: Note): String {
    val body = toMarkdown(n.body)
    // no title, but text that opens with a big heading: an empty heading first, so importing it back doesn't take that
    // line for the title
    return if (n.title.isNotBlank()) "# ${n.title.trim()}\n\n$body" else if (body.startsWith("# ")) "# \n\n$body" else body
}

/** An attachment's line in a note's Markdown (see [noteToMarkdown]). */
private val ATTACHMENT_LINE = Regex("!?\\[([^\\]]*)]\\(attachments/([A-Za-z0-9_-]{1,64}\\.(?:jpg|jpeg|png|webp|gif|pdf))\\)", RegexOption.IGNORE_CASE)

/** [rt] as Markdown. */
fun toMarkdown(rt: RichText): String {
    val text = rt.text
    val out = StringBuilder()
    val numbers = IntArray(8)
    val paras = paragraphs(text)
    paras.forEachIndexed { pi, (s, e) ->
        if (pi > 0) out.append('\n')
        // a divider or an attachment stands alone, with blank lines around it (Markdown needs them: a "---" right under a
        // line of text would turn it into a heading, and a picture would run into the line above)
        val block = objectAt(rt, s, e)
        if (block != null) {
            if (pi > 0 && paras[pi - 1].let { (ps, pe) -> pe > ps }) out.append('\n')
            out.append(block)
            // (one blank line between two in a row: the next one puts it before itself)
            if (pi < paras.lastIndex && paras[pi + 1].let { (ns, ne) -> ne > ns && objectAt(rt, ns, ne) == null }) out.append('\n')
            numbers.fill(0)
            return@forEachIndexed
        }
        // a code block: its lines as typed, between fences
        val kindHere = blockKind(rt, s)
        val prevKind = if (pi > 0) blockKind(rt, paras[pi - 1].first) else null
        val nextKind = if (pi < paras.lastIndex) blockKind(rt, paras[pi + 1].first) else null
        if (kindHere == BlockKinds.CODE) {
            if (prevKind != BlockKinds.CODE) out.append("```\n")
            out.append(text, s, e)
            if (nextKind != BlockKinds.CODE) out.append("\n```")
            numbers.fill(0)
            return@forEachIndexed
        }
        // a quote or callout: each line marked, a callout's first with its "[!NOTE]" line
        when (kindHere) {
            BlockKinds.QUOTE -> out.append("> ")
            BlockKinds.CALLOUT -> out.append(if (prevKind == BlockKinds.CALLOUT) "> " else "> [!NOTE]\n> ")
        }
        val para = rt.spans.firstOrNull { it.type == SpanType.PARA && it.start <= s && it.end >= s }
        val kind = ListKind.of(para?.value)
        val level = (para?.level ?: 0).coerceIn(0, 7)
        if (kind == ListKind.NUMBER) { numbers[level]++; for (l in level + 1 until 8) numbers[l] = 0 } else numbers.fill(0)
        // a paragraph all in one large size reads as a heading
        // a paragraph all in one of the text styles (Title, Heading, Subheading) reads as a heading
        val size = rt.spans.filter { it.type == SpanType.SIZE && it.start <= s && it.end >= e && e > s }.maxOfOrNull { it.value.toFloatOrNull() ?: 1f } ?: 1f
        val weight = rt.spans.filter { it.type == SpanType.WEIGHT && it.start <= s && it.end >= e && e > s }.maxOfOrNull { it.value.toIntOrNull() ?: 400 } ?: 400
        val heading = if (kind != ListKind.NONE) "" else HEADINGS.firstOrNull { (_, sz, w) -> kotlin.math.abs(size - sz) < 0.01f && weight == w }?.first ?: ""
        // its alignment, when it's centred or to the end (not for list items, which Markdown can't align)
        val align = if (kind != ListKind.NONE) null else rt.spans.firstOrNull { it.type == SpanType.ALIGN && it.start <= s && it.end >= s }?.value?.let { if (it == "center") "center" else "right" }
        val inline = inlineMarkdown(rt, s, e, escapeStart = kind == ListKind.NONE && heading.isEmpty() && align == null, inHeading = heading.isNotEmpty())
        if (align != null) {
            // <p align="center">…</p>, or for a heading <h2 align="center">…</h2>
            val tag = if (heading.isEmpty()) "p" else "h${heading.trim().length}"
            out.append("<$tag align=\"$align\">").append(inline).append("</$tag>")
        } else {
            out.append(when (kind) {
                ListKind.NONE -> heading
                ListKind.BULLET -> "  ".repeat(level) + "- "
                ListKind.NUMBER -> "   ".repeat(level) + "${numbers[level]}. "
                ListKind.CHECK -> "  ".repeat(level) + if (para?.checked == true) "- [x] " else "- [ ] "
            })
            out.append(inline)
        }
        // Markdown runs lines of one paragraph together: end plain lines with a hard break, unless a blank line follows
        // (not after a heading, nor before a list item, which start lines of their own)
        if (kind == ListKind.NONE && heading.isEmpty() && align == null && e < text.length && nextKind == kindHere) {
            val ns = e + 1; val ne = text.indexOf('\n', ns).let { if (it < 0) text.length else it }
            val nextIsList = rt.spans.any { it.type == SpanType.PARA && it.start <= ns && it.end >= ns && !it.value.equals("none", true) }
            if (ne > ns && !nextIsList) out.append("  ")
        }
        // a quote or callout ends at a blank line (without one, the next line would be read as part of it)
        if (kindHere != null && nextKind != kindHere && pi < paras.lastIndex) out.append('\n')
    }
    return out.toString()
}

/** The paragraph [s]..[e] as Markdown's divider or an attachment's line, when it's one (a placeholder of its own); else null. */
private fun objectAt(rt: RichText, s: Int, e: Int): String? {
    if (e != s + 1 || rt.text[s] != OBJECT_CHAR) return null
    val sp = rt.spans.firstOrNull { it.start == s && (it.type == SpanType.DIVIDER || it.type == SpanType.ATTACHMENT) } ?: return null
    return if (sp.type == SpanType.DIVIDER) "---" else (if (sp.value.endsWith(".pdf", true)) "" else "!") + "[${sp.name}](attachments/${sp.value})"
}

/** The block (quote, code, callout) the paragraph starting at [s] is, or null. */
private fun blockKind(rt: RichText, s: Int): String? = rt.spans.firstOrNull { it.type == SpanType.BLOCK && it.start == s }?.value

private fun inlineMarkdown(rt: RichText, s: Int, e: Int, escapeStart: Boolean, inHeading: Boolean): String {
    fun lookAt(i: Int): Look {
        fun has(t: SpanType) = rt.spans.any { it.type == t && it.start <= i && it.end > i }
        val weight = rt.spans.filter { it.type == SpanType.WEIGHT && it.start <= i && it.end > i }.maxOfOrNull { it.value.toIntOrNull() ?: 400 } ?: 400
        return Look(
            bold = weight >= 600 && !inHeading, italic = has(SpanType.ITALIC), strike = has(SpanType.STRIKE), underline = has(SpanType.UNDERLINE),
            mark = rt.spans.lastOrNull { it.type == SpanType.HIGHLIGHT && it.start <= i && it.end > i }?.value?.uppercase(),
            code = rt.spans.any { it.type == SpanType.FONT && it.value == "mono" && it.start <= i && it.end > i },
            color = rt.spans.lastOrNull { it.type == SpanType.COLOR && it.start <= i && it.end > i }?.value?.uppercase(),
            // a heading's own size is its "#": only a size of its own (a word made bigger) is written out
            size = if (inHeading) null else rt.spans.lastOrNull { it.type == SpanType.SIZE && it.start <= i && it.end > i }?.value?.toFloatOrNull()?.takeIf { kotlin.math.abs(it - 1f) > 0.001f },
        )
    }
    val sb = StringBuilder()
    var i = s
    while (i < e) {
        if (rt.text[i] == OBJECT_CHAR) { i++; continue }
        val look = lookAt(i)
        var j = i + 1
        while (j < e && rt.text[j] != OBJECT_CHAR && lookAt(j) == look) j++
        val raw = rt.text.substring(i, j)
        var run = if (look.code) raw.replace("`", "'") else escape(raw, atLineStart = escapeStart && i == s)
        // markers hug the words: spaces at a run's ends stay outside them
        val lead = run.takeWhile { it == ' ' }; val trail = run.takeLastWhile { it == ' ' }
        run = run.trim(' ')
        if (run.isNotEmpty()) {
            if (look.code) run = "`$run`"
            if (look.italic) run = "*$run*"
            if (look.bold) run = "**$run**"
            if (look.strike) run = "~~$run~~"
            if (look.underline) run = "<u>$run</u>"
            if (look.mark != null) run = if (look.mark == DEFAULT_MARK) "<mark>$run</mark>" else "<mark style=\"background:${look.mark}\">$run</mark>"
            // a colour and a size share one <span>, so the tags never nest (and read back simply)
            val style = listOfNotNull(look.color?.let { "color:$it" }, look.size?.let { "font-size:${trimFloat(it)}em" }).joinToString(";")
            if (style.isNotEmpty()) run = "<span style=\"$style\">$run</span>"
        }
        sb.append(lead).append(run).append(if (run.isEmpty()) "" else trail)
        i = j
    }
    return sb.toString()
}

/** A size as Markdown writes it: "1.3", "2" (no trailing zeros). */
private fun trimFloat(f: Float): String = (Math.round(f * 1000) / 1000.0).toString().removeSuffix(".0")

private fun escape(s: String, atLineStart: Boolean): String {
    val b = StringBuilder()
    for (c in s) { if (c in "\\*_~`<[") b.append('\\'); b.append(c) }
    // a line starting "# ", "- ", "+ " or "1. " would turn into a heading or list ("#tag" stays as it is: it's a tag)
    // (or, a line of "---", a divider; one starting ">" or "```", a quote or code)
    if (atLineStart && MARKDOWN_START.containsMatchIn(b)) b.insert(0, '\\')
    return b.toString()
}

// ---------------------------------------------------------------- import

private val UNTITLED_NAME = Regex("Untitled( \\d+)?")

/**
 * A Markdown file as a note: a leading "# " heading becomes its title, else [fallbackTitle] (the file's name), except the
 * "Untitled" ("Untitled 2"…) that mi's own export names a note without a title: that one comes back without a title.
 */
fun markdownToNote(md: String, fallbackTitle: String, id: String, now: Long): Note {
    val lines = md.replace("\r\n", "\n").trimStart('\n').lines()
    val first = lines.firstOrNull().orEmpty()
    val (title, rest) = if (first.startsWith("# ")) first.removePrefix("# ").trim() to lines.drop(1).dropWhile { it.isBlank() }
        else (if (UNTITLED_NAME.matches(fallbackTitle.trim())) "" else fallbackTitle) to lines
    return Note(id, title, fromMarkdown(rest.joinToString("\n")), created = now, edited = now)
}

/** Markdown read back into a note body: headings, lists, checklists, quotes, callouts, code blocks, dividers, bold, italic, strikethrough, code and mi's own tags. */
fun fromMarkdown(md: String): RichText {
    val text = StringBuilder()
    val spans = ArrayList<Span>()
    val all = md.replace("\r\n", "\n").lines()
    // dividers, quotes, callouts and code first: a divider becomes one placeholder line (the blank lines Markdown needs
    // around it go), the others lines that know their block (a quote's blank line after it goes too)
    val lines = ArrayList<Any>() // a Line, or a Span for a divider
    var k = 0
    while (k < all.size) {
        val l = all[k]
        val t = l.trim()
        if (t.startsWith("```")) {
            k++
            while (k < all.size && all[k].trim() != "```") { lines += Line(all[k], BlockKinds.CODE, raw = true); k++ }
            k++ // the closing fence
            continue
        }
        if (t.startsWith(">")) {
            val callout = CALLOUT_LINE.matches(t)
            if (callout) k++
            while (k < all.size && all[k].trim().startsWith(">")) {
                lines += Line(all[k].trim().removePrefix(">").removePrefix(" "), if (callout) BlockKinds.CALLOUT else BlockKinds.QUOTE)
                k++
            }
            if (k < all.size && all[k].isBlank() && k + 1 < all.size) k++
            continue
        }
        val attachment = ATTACHMENT_LINE.matchEntire(t)
        if (DIVIDER_LINE.matches(t) || attachment != null) {
            if ((lines.lastOrNull() as? Line)?.let { it.text.isEmpty() && it.block == null } == true) lines.removeAt(lines.lastIndex)
            lines += if (attachment != null) Span(0, 0, SpanType.ATTACHMENT, attachment.groupValues[2], name = attachment.groupValues[1]) else Span(0, 0, SpanType.DIVIDER)
            k++
            if (k < all.size && all[k].isBlank()) k++
            continue
        }
        lines += Line(l); k++
    }
    lines.forEachIndexed { li, item ->
        if (li > 0) text.append('\n')
        if (item is Span) { spans += item.copy(start = text.length, end = text.length + 1); text.append(OBJECT_CHAR); return@forEachIndexed }
        val ln = item as Line
        val lineStart = text.length
        if (ln.raw) { text.append(ln.text); spans += Span(lineStart, text.length, SpanType.BLOCK, ln.block!!); return@forEachIndexed }
        val rawLine = ln.text
        var line = rawLine.removeSuffix("  ")
        val indent = line.takeWhile { it == ' ' }.length
        line = line.trimStart(' ')
        var heading = 0
        var align: String? = null
        ALIGNED.matchEntire(line)?.let { m ->
            // <p align="center">…</p> / <h2 align="right">…</h2>
            align = if (m.groupValues[3] == "center") "center" else "end"
            heading = m.groupValues[2].toIntOrNull() ?: 0
            line = m.groupValues[4]
        }
        var para: Span? = null
        val level = (indent / 2).coerceAtMost(6)
        if (align == null) CHECK_ITEM.find(line)?.let { m ->
            para = Span(0, 0, SpanType.PARA, "check", level, checked = m.groupValues[1] != " "); line = line.substring(m.range.last + 1)
        } ?: BULLET_ITEM.find(line)?.let { m ->
            para = Span(0, 0, SpanType.PARA, "bullet", level); line = line.substring(m.range.last + 1)
        } ?: NUMBER_ITEM.find(line)?.let { m ->
            para = Span(0, 0, SpanType.PARA, "number", (indent / 3).coerceAtMost(6)); line = line.substring(m.range.last + 1)
        } ?: HEADING.find(line)?.let { m ->
            heading = m.groupValues[1].length.coerceAtMost(3); line = line.substring(m.range.last + 1)
        }
        parseInline(line, text, spans)
        val lineEnd = text.length
        para?.let { spans += it.copy(start = lineStart, end = lineEnd) }
        ln.block?.let { spans += Span(lineStart, lineEnd, SpanType.BLOCK, it) }
        align?.let { spans += Span(lineStart, lineEnd, SpanType.ALIGN, it) }
        // "# ", "## ", "### ": the text styles Title, Heading and Subheading
        if (heading > 0 && lineEnd > lineStart) {
            val (_, size, weight) = HEADINGS[heading - 1]
            spans += Span(lineStart, lineEnd, SpanType.SIZE, size.toString())
            spans += Span(lineStart, lineEnd, SpanType.WEIGHT, weight.toString())
        }
    }
    return RichText(text.toString(), spans)
}

// what a line starts with, in Markdown (built once: an import or export runs them on every line)
/** A start a plain line must not have, or it would read back as Markdown: a heading, a list, a divider, a quote, code. */
private val MARKDOWN_START = Regex("^(#{1,6}( |$)|[-+] |\\d+\\. |-{3,}$|\\*{3,}$|_{3,}$|>|```)")
private val CHECK_ITEM = Regex("^[-*+] \\[([ xX])] ")
private val BULLET_ITEM = Regex("^[-*+] ")
private val NUMBER_ITEM = Regex("^\\d+[.)] ")
private val HEADING = Regex("^(#{1,6}) ")
private val DIVIDER_LINE = Regex("^(-{3,}|\\*{3,}|_{3,})$")
/** A paragraph or heading with its alignment: <p align="center">…</p>, <h2 align="right">…</h2>. */
private val ALIGNED = Regex("^<(p|h([1-3])) align=\"(center|right)\">(.*)</(?:p|h[1-3])>$")
/** A GitHub alert's first line ("> [!NOTE]", or TIP, IMPORTANT, WARNING, CAUTION): a callout. */
private val CALLOUT_LINE = Regex("^>\\s*\\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)]\\s*$", RegexOption.IGNORE_CASE)

/** A line of imported text, the block it's in, and whether it's [raw] (code: no Markdown read in it). */
private data class Line(val text: String, val block: String? = null, val raw: Boolean = false)

private val INLINE = listOf(
    Regex("\\*\\*(.+?)\\*\\*") to { s: Int, e: Int -> listOf(Span(s, e, SpanType.WEIGHT, "700")) },
    Regex("__(.+?)__") to { s: Int, e: Int -> listOf(Span(s, e, SpanType.WEIGHT, "700")) },
    Regex("~~(.+?)~~") to { s: Int, e: Int -> listOf(Span(s, e, SpanType.STRIKE)) },
    Regex("\\*(.+?)\\*") to { s: Int, e: Int -> listOf(Span(s, e, SpanType.ITALIC)) },
    Regex("(?<![\\w])_(.+?)_(?![\\w])") to { s: Int, e: Int -> listOf(Span(s, e, SpanType.ITALIC)) },
    Regex("`(.+?)`") to { s: Int, e: Int -> listOf(Span(s, e, SpanType.FONT, "mono")) },
    Regex("<u>(.+?)</u>") to { s: Int, e: Int -> listOf(Span(s, e, SpanType.UNDERLINE)) },
    Regex("<mark>(.+?)</mark>") to { s: Int, e: Int -> listOf(Span(s, e, SpanType.HIGHLIGHT, DEFAULT_MARK)) },
    Regex("==(.+?)==") to { s: Int, e: Int -> listOf(Span(s, e, SpanType.HIGHLIGHT, DEFAULT_MARK)) },
)
/** <span style="color:#RRGGBB;font-size:1.3em">, either or both; <mark style="background:#RRGGBB">. */
private val STYLE_TAG = Regex("<(span|mark) style=\"([^\"]*)\">(.+?)</\\1>")
private val STYLE_COLOR = Regex("(?:^|;)\\s*(color|background):\\s*(#[0-9A-Fa-f]{6})")
/** The sizes the size box offers (9 to 68 pt, the page's text being 17): a size read from a file stays inside them. */
private const val MIN_SIZE = 9f / 17
private const val MAX_SIZE = 4f
private val STYLE_SIZE = Regex("(?:^|;)\\s*font-size:\\s*([0-9.]+)em")
private val IMAGE_MD = Regex("!\\[([^\\]]*)]\\([^)]*\\)")

/** Appends [s] to [out] without its inline markers, adding a span for each. Nested markers are read recursively. */
private fun parseInline(s: String, out: StringBuilder, spans: MutableList<Span>) {
    var i = 0
    while (i < s.length) {
        if (s[i] == '\\' && i + 1 < s.length) { out.append(s[i + 1]); i += 2; continue }
        // the earliest marker from here (ties: the order of INLINE, so ** wins over *)
        var best: Pair<MatchResult, ((Int, Int) -> List<Span>)?>? = null
        for ((re, make) in INLINE) re.find(s, i)?.let { m -> if (best == null || m.range.first < best!!.first.range.first) best = m to make }
        STYLE_TAG.find(s, i)?.let { m -> if (best == null || m.range.first < best!!.first.range.first) best = m to null }
        IMAGE_MD.find(s, i)?.let { m -> if (best == null || m.range.first < best!!.first.range.first) best = m to null }
        val b = best
        val nextEscape = s.indexOf('\\', i).let { if (it < 0) s.length else it }
        if (b == null || nextEscape < b.first.range.first) {
            val stop = minOf(nextEscape, b?.first?.range?.first ?: s.length)
            out.append(s, i, stop); i = stop; continue
        }
        val (m, make) = b
        out.append(s, i, m.range.first)
        val start = out.length
        when {
            m.value.startsWith("![") -> out.append(m.groupValues[1]) // images aren't carried in: their alt text stays
            make == null -> {
                parseInline(m.groupValues[3], out, spans)
                val style = m.groupValues[2]
                STYLE_COLOR.find(style)?.let { c -> spans += Span(start, out.length, if (m.groupValues[1] == "mark") SpanType.HIGHLIGHT else SpanType.COLOR, c.groupValues[2].uppercase()) }
                if (m.groupValues[1] == "span") STYLE_SIZE.find(style)?.groupValues?.get(1)?.toFloatOrNull()?.takeIf { it > 0f }?.coerceIn(MIN_SIZE, MAX_SIZE)?.let { spans += Span(start, out.length, SpanType.SIZE, it.toString()) }
            }
            else -> { parseInline(m.groupValues[1], out, spans); spans += make(start, out.length) }
        }
        i = m.range.last + 1
    }
}
