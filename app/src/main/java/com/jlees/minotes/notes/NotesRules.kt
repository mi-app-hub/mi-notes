// Decisions about the notes collection: which notes show and in what order, what a card previews, when Recently
// Deleted lets go of a note. Plain functions, no Android, all unit-tested (NotesRulesTest).
package com.jlees.minotes.notes

import com.jlees.minotes.data.SortOrder

/** How long Recently Deleted keeps a note by default (Settings › Recently Deleted › Keep Deleted Notes). */
const val TRASH_DAYS = 30
private const val DAY_MS = 86_400_000L

/**
 * The home page's notes: live notes in [folder] (null: all), matching [query] in title or text (a locked note: its title
 * only) and [filter], pinned first, then in [sort] order. [notes] is in manual order (the order they were dragged into).
 */
fun visibleNotes(notes: List<Note>, folder: String?, query: String, sort: SortOrder, filter: SearchFilter = SearchFilter(), now: Long = System.currentTimeMillis()): List<Note> {
    val q = query.trim()
    val shown = notes.filter { n ->
        n.deletedAt == null && (folder == null || n.folder == folder) &&
            matchesSearch(n, q) &&
            filter.matches(n, now)
    }
    val sorted = when (sort) {
        SortOrder.MANUAL -> shown
        SortOrder.EDITED -> shown.sortedByDescending { it.edited }
        SortOrder.CREATED -> shown.sortedByDescending { it.created }
        SortOrder.TITLE -> shown.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { displayTitle(it) })
    }
    return sorted.filter { it.pinned } + sorted.filterNot { it.pinned }
}

/** When [r] rings next, at [now] or after (null: it rang once, and that's passed). Repeats keep their time of day and date. */
fun nextTime(r: Reminder, now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Long? {
    if (r.at >= now) return r.at
    if (r.repeat == Repeat.NONE) return null
    val start = java.time.Instant.ofEpochMilli(r.at).atZone(zone)
    fun nth(k: Long): java.time.ZonedDateTime = when (r.repeat) {
        Repeat.DAILY -> start.plusDays(k); Repeat.WEEKLY -> start.plusWeeks(k)
        Repeat.MONTHLY -> start.plusMonths(k); Repeat.YEARLY -> start.plusYears(k); Repeat.NONE -> start
    }
    // jump near (by the longest a step can be, so it never jumps past one), then step on: each counted from the first,
    // so the 31st stays the 31st in months that have one
    val longest = when (r.repeat) { Repeat.DAILY -> 25L; Repeat.WEEKLY -> 7 * 24 + 1L; Repeat.MONTHLY -> 31 * 24 + 1L; else -> 366 * 24 + 1L } * 3_600_000L
    var k = maxOf(0L, (now - r.at) / longest)
    while (nth(k).toInstant().toEpochMilli() < now) k++
    return nth(k).toInstant().toEpochMilli()
}

/** What search can narrow notes to, besides its words: tags (all of them), when last edited, and what's in them. */
data class SearchFilter(val tags: Set<String> = emptySet(), val within: Within? = null, val has: Set<Has> = emptySet()) {
    val isEmpty get() = tags.isEmpty() && within == null && has.isEmpty()
    fun matches(n: Note, now: Long): Boolean =
        (tags.isEmpty() || tagsOf(n).containsAll(tags)) &&
            (within == null || now - n.edited < within.days * DAY_MS) &&
            has.all { h ->
                when (h) {
                    Has.PICTURES -> n.attachments.any { !it.isPdf }
                    Has.PDFS -> n.attachments.any { it.isPdf }
                    Has.REMINDER -> n.reminder?.let { nextTime(it, now) } != null // (one that's rung, and won't again, isn't one)
                    Has.CHECKLIST -> checklistProgress(n.body) != null
                }
            }
}

enum class Within(val label: String, val days: Int) { TODAY("Today", 1), WEEK("Past Week", 7), MONTH("Past Month", 30), YEAR("Past Year", 365) }
enum class Has(val label: String) { PICTURES("Pictures"), PDFS("PDFs"), REMINDER("Reminders"), CHECKLIST("Checklists") }

/**
 * A #tag, as Obsidian and Bear write them (Markdown itself has none): # then letters, digits, _, - or / (a nested tag,
 * "#work/meetings"), with at least one that isn't a digit ("#2026goals" is a tag, "#1" isn't); not a heading's "# ",
 * not escaped ("\#"), not inside a word or a web address ("a#b", "/#top"). Anywhere in a note, its title included;
 * matched without case.
 */
val TAG = Regex("(?<![\\p{L}\\p{N}_#/&\\\\])#((?=[\\p{L}\\p{N}_/-]*[\\p{L}_/-])[\\p{L}\\p{N}_/-]+)")

/** A note's tags, lowercased. A locked note's text isn't read for them (only its title). */
fun tagsOf(n: Note): Set<String> {
    val title = TAG.findAll(n.title).map { it.groupValues[1].lowercase() }
    if (n.locked) return title.toSet()
    // not inside code (a code block, or code in a line: "#include", "#fff" aren't tags, as in Obsidian)
    val code = n.body.spans.filter { (it.type == SpanType.BLOCK && it.value == BlockKinds.CODE) || (it.type == SpanType.FONT && it.value == "mono") }
    val body = TAG.findAll(n.body.text).filter { m -> code.none { m.range.first >= it.start && m.range.first < it.end } }.map { it.groupValues[1].lowercase() }
    return (title + body).toSet()
}

/** Every tag in the live notes, the most used first (then A to Z). */
fun allTags(notes: List<Note>): List<String> = notes.filter { it.deletedAt == null }.flatMap { tagsOf(it) }
    .groupingBy { it }.eachCount().entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).map { it.key }

/** The notes in Recently Deleted, newest deletion first. */
fun trashed(notes: List<Note>) = notes.filter { it.deletedAt != null }.sortedByDescending { it.deletedAt }

/** [notes] without those deleted more than [days] ago. */
fun purgeExpired(notes: List<Note>, now: Long, days: Int = TRASH_DAYS) = notes.filter { it.deletedAt == null || now - it.deletedAt < days * DAY_MS }

/** How many of [notes] a Keep Deleted Notes of [days] would delete for good at [now] (purgeExpired's other side). */
fun expiredCount(notes: List<Note>, now: Long, days: Int): Int = notes.count { it.deletedAt != null && now - it.deletedAt >= days * DAY_MS }

/** What deleting [n] notes past a period of [period] ("1 Week") says: "3 notes deleted more than 1 week ago". */
fun expiredWords(n: Int, period: String) = "${counted(n, "note")} deleted more than ${period.lowercase()} ago"

/** "1 note", "3 notes", "2 days": a count in words, the same everywhere one is shown ([thing] in the singular). */
fun counted(n: Int, thing: String) = if (n == 1) "1 $thing" else "$n ${thing}s"

/** Whole days left before a deleted note is gone (at least 1 while it's still there). */
fun daysLeft(note: Note, now: Long, days: Int = TRASH_DAYS): Int {
    val gone = (note.deletedAt ?: return days) + days * DAY_MS
    return ((gone - now + DAY_MS - 1) / DAY_MS).toInt().coerceAtLeast(1)
}

/** Whether [n] answers a search for [query]: its title, or its text (a locked note's text stays out of search). */
fun matchesSearch(n: Note, query: String): Boolean {
    val q = query.trim()
    return q.isEmpty() || n.title.contains(q, ignoreCase = true) || (!n.locked && n.body.plain.contains(q, ignoreCase = true))
}

/** A note's title, or "Untitled": a note without a title never borrows its first line (the title is only what you wrote there). */
fun displayTitle(n: Note): String = n.title.trim().ifEmpty { "Untitled" }

/** A card's title: none for a note without one that has text (its text shows from the top), "Untitled" for a blank note. */
fun cardTitle(n: Note): String? = n.title.trim().ifEmpty { if (n.body.plain.isBlank()) "Untitled" else null }

/**
 * A card's preview: up to [maxLines] lines of the note's text, with list markers drawn as text: "•", "1.", "☐" / "☑",
 * indented two spaces a level.
 */
fun previewLines(n: Note, maxLines: Int): List<String> =
    if (n.locked) listOf("Locked") else markedLines(n.body).filter { it.isNotBlank() }.take(maxLines)

/** Every paragraph of [rt] as a line of text, list markers written out, dividers left out. */
fun markedLines(rt: RichText): List<String> {
    val text = rt.text
    var numbers = IntArray(8)
    return paragraphs(text).map { (s, e) ->
        val line = text.substring(s, e).replace(OBJECT_CHAR.toString(), "").trimEnd()
        val para = rt.spans.firstOrNull { it.type == SpanType.PARA && it.start <= s && it.end >= s }
        val kind = ListKind.of(para?.value)
        val level = (para?.level ?: 0).coerceIn(0, 7)
        if (kind == ListKind.NUMBER) { numbers[level]++; for (l in level + 1 until 8) numbers[l] = 0 } else numbers = IntArray(8)
        val marker = when (kind) {
            ListKind.BULLET -> "• "; ListKind.NUMBER -> "${numbers[level]}. "
            ListKind.CHECK -> if (para?.checked == true) "☑ " else "☐ "; ListKind.NONE -> ""
        }
        if (line.isBlank()) "" else "  ".repeat(level) + marker + line.trim() // an empty item is an empty line
    }
}

/** Checklist progress: (done, total), or null when the note has no checklist. */
fun checklistProgress(body: RichText): Pair<Int, Int>? {
    val checks = body.spans.filter { it.type == SpanType.PARA && it.value.equals(ListKind.CHECK.name, true) }
    return if (checks.isEmpty()) null else checks.count { it.checked } to checks.size
}

/** Each paragraph's [start, end) in [text], the newline not included; an empty text is one empty paragraph. */
fun paragraphs(text: String): List<Pair<Int, Int>> {
    val out = ArrayList<Pair<Int, Int>>()
    var s = 0
    while (true) {
        val nl = text.indexOf('\n', s)
        if (nl < 0) { out += s to text.length; return out }
        out += s to nl; s = nl + 1
    }
}

/** Words and characters in a note, for its info. */
fun wordCount(text: String) = WORD.findAll(text.replace(OBJECT_CHAR, ' ')).count()
private val WORD = Regex("\\S+")

/** A note as plain text, for sharing and copying: its title, then its text with list markers written out. */
fun plainText(n: Note): String {
    val body = markedLines(n.body).joinToString("\n").trim('\n')
    return if (n.title.isBlank()) body else "${n.title.trim()}\n\n$body"
}

// ---- what other apps ask of mi. Notes: shared text, the app icon's New Note shortcut, and minotes:// links for
// automation apps (Tasker and the like). Links only ever add: they can't delete or change what's already written.

/** One request from outside the app. */
sealed interface Incoming {
    /** Text shared from another app: a new note, its first line the title when it reads like one. */
    data class Shared(val text: String) : Incoming
    /** The app icon's New Note shortcut. */
    data object Blank : Incoming
    /** `minotes://new?title=…&text=…`: a new note. */
    data class New(val title: String, val text: String) : Incoming
    /** `minotes://append?title=…&text=…`: [text] added to the end of the note titled [title] (a new note when there's none). */
    data class Append(val title: String, val text: String) : Incoming
    /** A reminder's notification tapped: its note opens. */
    data class Open(val id: String) : Incoming
}

/** The app icon shortcut's action (MainActivity). */
const val NEW_NOTE_ACTION = "com.jlees.minotes.NEW_NOTE"
private const val MAX_LINK_TITLE = 200

/** What an incoming intent asks for, from its [action], shared [text] and [link] (its data URI); null: nothing for us. */
fun incoming(action: String?, text: String?, link: String?): Incoming? = when (action) {
    "android.intent.action.SEND" -> text?.takeIf { it.isNotBlank() }?.take(ShareNote.MAX_SHARED_TEXT)?.let { Incoming.Shared(it) }
    NEW_NOTE_ACTION -> Incoming.Blank
    "android.intent.action.VIEW" -> link?.let(::linkRequest)
    else -> null
}

private fun linkRequest(link: String): Incoming? {
    val uri = runCatching { java.net.URI(link) }.getOrNull() ?: return null
    if (uri.scheme != "minotes") return null
    val q = uri.rawQuery.orEmpty().split('&').mapNotNull { p ->
        val kv = p.split('=', limit = 2)
        if (kv.size == 2) kv[0] to (runCatching { java.net.URLDecoder.decode(kv[1], "UTF-8") }.getOrNull() ?: return@mapNotNull null) else null
    }.toMap()
    // a title is one line, kept short; text as long as a share can be
    val title = q["title"].orEmpty().replace('\n', ' ').trim().take(MAX_LINK_TITLE)
    val text = q["text"].orEmpty().take(ShareNote.MAX_SHARED_TEXT)
    return when (uri.host) {
        "new" -> Incoming.New(title, text)
        "append" -> if (title.isEmpty() || text.isBlank()) null else Incoming.Append(title, text)
        else -> null
    }
}

/** The live note titled [title] (ignoring case and spaces around it), for a link to add to. */
fun noteTitled(notes: List<Note>, title: String): Note? = notes.firstOrNull { it.deletedAt == null && it.title.trim().equals(title.trim(), ignoreCase = true) }

/** [body] with [text] added on lines of its own at the end; its formatting stays as it was. */
fun appended(body: RichText, text: String): RichText = if (body.text.isEmpty()) RichText(text) else body.copy(text = body.text + "\n" + text)
