package com.jlees.minotes

import com.jlees.minotes.data.Settings
import com.jlees.minotes.data.importedOver
import com.jlees.minotes.data.pans
import com.jlees.minotes.data.SortOrder
import com.jlees.minotes.notes.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotesRulesTest {
    private fun note(id: String, title: String = id, text: String = "", folder: String? = null, pinned: Boolean = false, edited: Long = 0, created: Long = 0, deletedAt: Long? = null, spans: List<Span> = emptyList()) =
        Note(id, title, RichText(text, spans), folder, pinned, created = created, edited = edited, deletedAt = deletedAt)

    @Test fun pinnedFirstThenManualOrder() {
        val notes = listOf(note("a"), note("b", pinned = true), note("c"), note("d", pinned = true))
        assertEquals(listOf("b", "d", "a", "c"), visibleNotes(notes, null, "", SortOrder.MANUAL).map { it.id })
    }

    @Test fun sortsByEditedCreatedAndTitle() {
        val notes = listOf(note("x", "banana", edited = 1, created = 3), note("y", "Apple", edited = 3, created = 1), note("z", "cherry", edited = 2, created = 2))
        assertEquals(listOf("y", "z", "x"), visibleNotes(notes, null, "", SortOrder.EDITED).map { it.id })
        assertEquals(listOf("x", "z", "y"), visibleNotes(notes, null, "", SortOrder.CREATED).map { it.id })
        assertEquals(listOf("y", "x", "z"), visibleNotes(notes, null, "", SortOrder.TITLE).map { it.id })
    }

    @Test fun filtersByFolderSearchAndTrash() {
        val notes = listOf(note("a", text = "buy milk", folder = "f"), note("b", "Milk run"), note("c", text = "milk", deletedAt = 5), note("d", text = "eggs", folder = "f"))
        assertEquals(listOf("a", "d"), visibleNotes(notes, "f", "", SortOrder.MANUAL).map { it.id })
        assertEquals(listOf("a", "b"), visibleNotes(notes, null, "MILK", SortOrder.MANUAL).map { it.id })
        assertEquals(listOf("c"), trashed(notes).map { it.id })
    }

    @Test fun trashKeepsThirtyDays() {
        val day = 86_400_000L
        val notes = listOf(note("old", deletedAt = 0), note("new", deletedAt = 25 * day), note("live"))
        assertEquals(listOf("new", "live"), purgeExpired(notes, 31 * day).map { it.id })
        assertEquals(24, daysLeft(notes[1], 31 * day))
        assertEquals(1, daysLeft(note("x", deletedAt = 0), 30 * day - 1))
    }

    @Test fun countsInWords() {
        assertEquals("1 note", counted(1, "note"))
        assertEquals("0 notes", counted(0, "note"))
        assertEquals("3 notes", counted(3, "note"))
        assertEquals("1 day", counted(1, "day"))
        assertEquals("12 words", counted(12, "word"))
        assertEquals("3 notes deleted more than 30 days ago", expiredWords(3, "30 Days"))
    }

    // a blank title stays blank: the first line of text is never shown as the title (it's the text's own first line)
    @Test fun blankTitleStaysBlank() {
        assertEquals("Untitled", displayTitle(note("a", "", "\n  Groceries \nmilk")))
        assertEquals("Groceries", displayTitle(note("a", " Groceries ", "milk")))
        assertNull(cardTitle(note("a", "", "Groceries\nmilk")))
        assertEquals("Untitled", cardTitle(note("a", "", "  ")))
        assertEquals(listOf("Groceries", "milk"), previewLines(note("a", "", "Groceries\nmilk"), 5))
    }

    // ---- requests from outside: shared text, the New Note shortcut, minotes:// links
    @Test fun readsWhatOtherAppsAsk() {
        val view = "android.intent.action.VIEW"
        assertEquals(Incoming.Shared("hi"), incoming("android.intent.action.SEND", "hi", null))
        assertNull(incoming("android.intent.action.SEND", "  ", null))
        assertEquals(Incoming.Blank, incoming(NEW_NOTE_ACTION, null, null))
        assertEquals(Incoming.New("Shop", "milk\neggs"), incoming(view, null, "minotes://new?title=Shop&text=milk%0Aeggs"))
        assertEquals(Incoming.New("", "just text"), incoming(view, null, "minotes://new?text=just+text"))
        assertEquals(Incoming.Append("Shop", "bread"), incoming(view, null, "minotes://append?title=%20Shop%20&text=bread"))
        // a title stays one line; nothing to add, or no note named: nothing happens
        assertEquals(Incoming.New("a b", ""), incoming(view, null, "minotes://new?title=a%0Ab"))
        assertNull(incoming(view, null, "minotes://append?title=Shop"))
        assertNull(incoming(view, null, "minotes://append?text=bread"))
        // only our own links, and only what they're for (there's no delete)
        assertNull(incoming(view, null, "https://example.com/new?text=x"))
        assertNull(incoming(view, null, "minotes://delete?title=Shop"))
        assertNull(incoming(view, null, "minotes://new?text=%zz"))
        assertNull(incoming("android.intent.action.MAIN", null, null))
    }

    @Test fun appendsToTheNoteWithThatTitle() {
        val shop = note("a", " Shop ", "milk")
        val gone = note("b", "Shop", "old", deletedAt = 5)
        assertEquals("a", noteTitled(listOf(gone, shop), "shop")?.id)
        assertNull(noteTitled(listOf(gone), "Shop")) // never into Recently Deleted
        val body = RichText("milk", listOf(Span(0, 4, SpanType.PARA, "check")))
        assertEquals(RichText("milk\nbread", body.spans), appended(body, "bread"))
        assertEquals(RichText("bread"), appended(RichText(""), "bread"))
    }

    @Test fun previewWritesListMarkers() {
        val text = "Shopping\nmilk\neggs\none\ntwo\nnested\nthree\nplain"
        val p = paragraphs(text)
        fun para(i: Int, kind: String, level: Int = 0, checked: Boolean = false) = Span(p[i].first, p[i].second, SpanType.PARA, kind, level, checked)
        val n = note("a", "", text, spans = listOf(para(1, "check", checked = true), para(2, "check"), para(3, "number"), para(4, "number"), para(5, "number", 1), para(6, "number")))
        assertEquals(listOf("Shopping", "☑ milk", "☐ eggs", "1. one", "2. two", "  1. nested", "3. three", "plain"), previewLines(n, 10))
        assertEquals(1 to 2, checklistProgress(n.body))
        assertNull(checklistProgress(RichText("x")))
    }

    @Test fun plainTextKeepsBlankLinesAndTitle() {
        assertEquals("T\n\na\n\nb", plainText(note("x", "T", "a\n\nb")))
    }

    @Test fun settingsRepairDamagedValues() {
        val s = Settings(cornerRadius = 5, fontScale = 9f, previewLines = 0).sanitized()
        assertEquals(28, s.cornerRadius); assertEquals(1.2f, s.fontScale); assertEquals(2, s.previewLines)
    }

    @Test fun wordsAreCounted() = assertEquals(3, wordCount("one  two\n$OBJECT_CHAR three"))

    @Test fun oldGridSettingLoadsAsStaggered() {
        val s = com.jlees.minotes.data.json.decodeFromString(Settings.serializer(), """{"layout":"grid","hidePillOnScroll":true}""")
        assertEquals(com.jlees.minotes.data.NotesLayout.STAGGERED, s.layout)
    }

    @Test fun recentlyDeletedKeepsAsLongAsTheSettingSays() {
        val day = 86_400_000L
        val notes = listOf(note("a", deletedAt = 0), note("b", deletedAt = 60 * day))
        assertEquals(listOf("b"), purgeExpired(notes, 65 * day, days = 7).map { it.id })
        assertEquals(listOf("a", "b"), purgeExpired(notes, 65 * day, days = 90).map { it.id })
        assertEquals(85, daysLeft(notes[1], 65 * day, days = 90))
    }

    @Test fun panningIsPerPlaceAndOnlyWhenOn() {
        val off = Settings()
        assertEquals(false, off.pans(com.jlees.minotes.data.PanArea.SETTINGS))
        val on = Settings(panLongText = true)
        assertEquals(true, on.pans(com.jlees.minotes.data.PanArea.SETTINGS))
        assertEquals(true, on.pans(com.jlees.minotes.data.PanArea.NOTE_MENU))
        assertEquals(false, on.pans(com.jlees.minotes.data.PanArea.NOTES)) // lists start off
    }

    @Test fun aBackupKeepsWhatBelongsToThisPhone() {
        val mine = Settings(lastFolder = "f", lastUpdateCheck = 5, lastSeenVersion = 100)
        val theirs = Settings(lastFolder = "g", lastUpdateCheck = 9, lastSeenVersion = 90, accentColor = "#34C759", notificationsAsked = true)
        val result = theirs.importedOver(mine)
        assertEquals("#34C759", result.accentColor)
        assertEquals(Triple("f", 5L, 100), Triple(result.lastFolder, result.lastUpdateCheck, result.lastSeenVersion))
        assertEquals(false, result.notificationsAsked) // the other phone showed its notice; this one hasn't yet
    }

    @Test fun aBackupDoesntTurnAppLockOff() {
        // App Lock takes a fingerprint to turn off: a backup made without it (or with another wait) leaves it as it is
        val mine = Settings(appLock = true, lockAfter = com.jlees.minotes.data.LockAfter.entries.last())
        val result = Settings().importedOver(mine)
        assertEquals(true, result.appLock)
        assertEquals(com.jlees.minotes.data.LockAfter.entries.last(), result.lockAfter)
    }

    @Test fun aLockedNotesTextStaysOutOfEverySearch() {
        val locked = com.jlees.minotes.notes.Note("a", title = "Bank", body = RichText("pin 1234"), locked = true)
        assertEquals(false, com.jlees.minotes.notes.matchesSearch(locked, "1234")) // Recently Deleted's search uses this too
        assertEquals(true, com.jlees.minotes.notes.matchesSearch(locked, "bank")) // its title still finds it
        assertEquals(true, com.jlees.minotes.notes.matchesSearch(locked.copy(locked = false), "1234"))
    }

    @Test fun settingsSearchFindsEveryWordAnywhere() {
        fun find(q: String) = com.jlees.minotes.ui.settings.settingMatches(q, "Look & Feel", "Theme", "light dark system mode", null)
        assertEquals(true, find("dark mode"))
        assertEquals(true, find("mode  DARK")) // in any order, any case, extra spaces
        assertEquals(true, find("look theme")) // the section's title counts too
        assertEquals(false, find("dark notes")) // every word, not just one
    }

    @Test fun aShorterKeepPeriodCountsWhatItWouldDelete() {
        val day = 86_400_000L; val now = 100 * day
        val notes = listOf(
            com.jlees.minotes.notes.Note("live"),
            com.jlees.minotes.notes.Note("2 days", deletedAt = now - 2 * day),
            com.jlees.minotes.notes.Note("20 days", deletedAt = now - 20 * day),
            com.jlees.minotes.notes.Note("60 days", deletedAt = now - 60 * day),
        )
        assertEquals(2, com.jlees.minotes.notes.expiredCount(notes, now, 7))
        assertEquals(1, com.jlees.minotes.notes.expiredCount(notes, now, 30))
        assertEquals(0, com.jlees.minotes.notes.expiredCount(notes, now, 90))
        // the same line purgeExpired draws: what it counts is exactly what would go
        assertEquals(notes.size - 2, com.jlees.minotes.notes.purgeExpired(notes, now, 7).size)
        assertEquals("1 note deleted more than 30 days ago", com.jlees.minotes.notes.expiredWords(1, "30 Days"))
        assertEquals("2 notes deleted more than 1 week ago", com.jlees.minotes.notes.expiredWords(2, "1 Week"))
    }

    @Test fun tagsAreWordsAfterAHashAnywhereButNotHeadingsNumbersOrLinks() {
        val n = Note("a", "Plans #Work", RichText("# Big heading\nbuy milk #home and #2 then see site.com/#top and a#b #road-trip"))
        assertEquals(setOf("work", "home", "road-trip"), tagsOf(n))
        // not inside code: a code block, or code in a line
        val code = Note("c", "", RichText("#real\n#include <x>\nuse #fff here", listOf(Span(6, 18, SpanType.BLOCK, BlockKinds.CODE), Span(23, 27, SpanType.FONT, "mono"))))
        assertEquals(setOf("real"), tagsOf(code))
        // as Obsidian: nested tags, a number with a letter, not a number alone, not escaped
        assertEquals(setOf("work/meetings", "2026goals"), tagsOf(Note("b", "", RichText("#work/meetings #2026goals #1984 \\#not"))))
        assertEquals(setOf("work"), tagsOf(n.copy(locked = true))) // a locked note's text isn't read
        assertEquals(listOf("home", "road-trip"), allTags(listOf(n.copy(title = ""), Note("b", "", RichText("#home"))))) // the most used first
    }

    @Test fun searchNarrowsByTagsDateAndWhatsInANote() {
        val day = 86_400_000L; val now = 100 * day
        val notes = listOf(
            Note("pic", "", RichText("#trip\n\uFFFC", listOf(Span(6, 7, SpanType.ATTACHMENT, "a.jpg"))), edited = now - 2 * day),
            Note("pdf", "", RichText("#trip #work\n\uFFFC", listOf(Span(12, 13, SpanType.ATTACHMENT, "b.pdf"))), edited = now - 40 * day),
            Note("rem", "Secret", RichText("hidden words"), edited = now, reminder = Reminder(now), locked = true),
        )
        fun ids(f: SearchFilter, q: String = "") = visibleNotes(notes, null, q, SortOrder.MANUAL, f, now).map { it.id }
        assertEquals(listOf("pdf"), ids(SearchFilter(tags = setOf("trip", "work"))))
        assertEquals(listOf("pic", "rem"), ids(SearchFilter(within = Within.WEEK)))
        assertEquals(listOf("pic"), ids(SearchFilter(has = setOf(Has.PICTURES))))
        assertEquals(listOf("rem"), ids(SearchFilter(has = setOf(Has.REMINDER))))
        // a reminder that's rung and won't again isn't one any more
        assertEquals(emptyList<String>(), visibleNotes(notes.map { if (it.id == "rem") it.copy(reminder = Reminder(1)) else it }, null, "", SortOrder.MANUAL, SearchFilter(has = setOf(Has.REMINDER)), now).map { it.id })
        assertEquals(emptyList<String>(), ids(SearchFilter(), "hidden")) // a locked note's text isn't searched
        assertEquals(listOf("rem"), ids(SearchFilter(), "secret"))     // its title is
    }
}
