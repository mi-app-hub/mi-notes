package com.jlees.minotes

import com.jlees.minotes.data.JsonStore
import com.jlees.minotes.notes.NotesStore
import com.jlees.minotes.notes.RichText
import com.jlees.minotes.sync.DriveApi
import com.jlees.minotes.sync.DriveException
import com.jlees.minotes.sync.FOLDER_MIME
import com.jlees.minotes.sync.NotesSync
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.file.Files

/** A sync run end to end against a Drive kept in memory, which trashes a folder's contents with it as Google's does. */
@RunWith(RobolectricTestRunner::class)
class NotesSyncTest {
    private class FakeDrive : DriveApi {
        class F(val id: String, var name: String, var parent: String, val props: MutableMap<String, String>, val folder: Boolean, var content: String?, var trashed: Boolean = false)
        val files = LinkedHashMap<String, F>()
        var onDownload: (String) -> Unit = {}
        /** Runs once Drive has made a change (a sync cut short right after: throw). */
        var afterUpdate: () -> Unit = {}
        private var next = 0
        private fun json(f: F): JsonObject = buildJsonObject {
            put("id", f.id); put("name", f.name); put("parents", JsonArray(listOf(JsonPrimitive(f.parent))))
            if (f.content != null) put("md5Checksum", NotesSync.md5(f.content!!))
            put("trashed", f.trashed); put("mimeType", if (f.folder) FOLDER_MIME else "text/markdown")
            put("appProperties", JsonObject(f.props.mapValues { JsonPrimitive(it.value) }))
        }
        override fun list(q: String): List<JsonObject> {
            val wanted = Regex("key='([^']+)' and value='([^']+)'").findAll(q).map { it.groupValues[1] to it.groupValues[2] }.toList()
            return files.values.filter { f -> wanted.all { (k, v) -> f.props[k] == v } && !(q.contains("trashed = false") && f.trashed) }.map(::json)
        }
        override fun create(name: String, parent: String, props: Map<String, String>, content: String?) =
            F("d${next++}", name, parent, props.toMutableMap(), content == null, content).also { files[it.id] = it }.let(::json)
        override fun update(id: String, name: String?, props: Map<String, String>?, trashed: Boolean?, from: String?, to: String?, content: String?): JsonObject {
            val f = files.getValue(id)
            name?.let { f.name = it }; props?.let { f.props.putAll(it) }; content?.let { f.content = it }
            afterUpdate()
            if (to != null && to != from) f.parent = to
            if (trashed != null) {
                f.trashed = trashed
                if (f.folder && trashed) files.values.filter { it.parent == id }.forEach { it.trashed = true } // as Drive does
            }
            return json(f)
        }
        override fun startPageToken() = "t"
        override fun changes(token: String): Pair<List<Pair<String, JsonObject?>>, String> = throw DriveException(410, "list everything")
        override fun download(id: String): String { onDownload(id); return files.getValue(id).content!! }
        override fun upload(name: String, parent: String, props: Map<String, String>, file: java.io.File, mime: String) =
            create(name, parent, props, String(file.readBytes(), Charsets.ISO_8859_1))
        override fun downloadTo(id: String, to: java.io.File) = to.writeBytes(files.getValue(id).content!!.toByteArray(Charsets.ISO_8859_1))
        override fun storage() = com.jlees.minotes.sync.Storage(null, 0, 0)
        fun noteFile(noteId: String) = files.values.single { it.props["miNote"] == noteId }
    }

    private val drive = FakeDrive()
    private val notes = NotesStore(JsonStore(Files.createTempDirectory("notes").toFile()))
    private val attachments = Files.createTempDirectory("attachments").toFile()
    private val sync = NotesSync(JsonStore(Files.createTempDirectory("sync").toFile()), notes, attachments, signIn = { "token" }, driveFor = { drive })
    private fun sync(busy: String? = null) = runBlocking { assertTrue(sync.run { busy }) }
    private fun text(id: String) = notes[id]!!.body.text

    @Test fun aFolderDeletedOnThePhoneKeepsItsNotes() {
        val work = notes.addFolder("Work")
        val n = notes.create(work.id, RichText("screws"), "Hardware")
        sync()
        notes.deleteFolder(work.id)
        sync()
        // the note left the folder before it went to the trash, so it isn't trashed with it
        assertFalse(drive.noteFile(n.id).trashed)
        assertTrue(drive.files.values.single { it.folder && it.props["miFolder"] == work.id }.trashed)
        sync()
        assertNull(notes[n.id]!!.deletedAt)
    }

    @Test fun aNoteChangedOnThePhoneDuringASyncIsLeftForTheNextOne() {
        val a = notes.create(null, RichText("a"), "A")
        val b = notes.create(null, RichText("b"), "B") // first in the list, so done first
        sync()
        drive.noteFile(a.id).content = "# A\n\na from the web"
        drive.noteFile(b.id).content = "# B\n\nb from the web"
        // while B comes in, A is typed in on the phone
        drive.onDownload = { if (it == drive.noteFile(b.id).id) notes.edit(a.id, "A", RichText("a typed on the phone")) }
        sync()
        assertEquals("a typed on the phone", text(a.id)) // not replaced by the web's
        drive.onDownload = {}
        sync()
        // the next sync sees both changed: the phone's stays, the web's comes in beside it
        assertEquals("a typed on the phone", text(a.id))
        assertTrue(notes.notes.any { it.title == "A (from Google Drive)" && it.body.text == "a from the web" })
    }

    @Test fun aNoteTypedInWhileItsOwnTextComesDownKeepsWhatWasTyped() {
        val a = notes.create(null, RichText("a"), "A")
        sync()
        drive.noteFile(a.id).content = "# A\n\nfrom the web"
        drive.onDownload = { notes.edit(a.id, "A", RichText("typed on the phone")) }
        sync()
        assertEquals("typed on the phone", text(a.id)) // the phone wins: never replaced by what was coming down
        drive.onDownload = {}
        sync()
        assertEquals("typed on the phone", text(a.id))
        assertTrue(notes.notes.any { it.title == "A (from Google Drive)" && it.body.text == "from the web" }) // and nothing's lost
    }

    @Test fun aSyncCutShortPartwayKeepsTheNotesItAlreadySent() {
        val a = notes.create(null, RichText("a"), "A")
        val b = notes.create(null, RichText("b"), "B")
        sync()
        notes.edit(a.id, "A", RichText("a2")); notes.edit(b.id, "B", RichText("b2"))
        var updates = 0
        drive.afterUpdate = { if (++updates == 2) throw com.jlees.minotes.sync.DriveException(0, "offline") } // the second note fails
        runBlocking { sync.run { null } }
        drive.afterUpdate = {}
        // B went up first (first in the list), then A failed; B is edited again before the next good sync
        notes.edit(b.id, "B", RichText("b2 again"))
        sync()
        assertEquals(false, notes.notes.any { it.title.endsWith("(from Google Drive)") }) // it knew that note was in step
        assertEquals(2, notes.notes.size)
    }

    @Test fun aSyncCutShortAfterSendingAnEditDoesntCopyTheNoteNextTime() {
        val a = notes.create(null, RichText("a"), "A")
        sync()
        notes.edit(a.id, "A", RichText("edited"))
        // the app closed right after Drive took the edit, before the sync could note it
        drive.afterUpdate = { throw com.jlees.minotes.sync.DriveException(0, "closed") }
        runBlocking { sync.run { null } }
        drive.afterUpdate = {}
        sync()
        assertEquals(listOf("edited"), notes.notes.map { it.body.text }) // in step: no "(from Google Drive)" copy
        assertTrue(drive.noteFile(a.id).content!!.contains("edited"))
    }

    @Test fun theNoteOpenInTheEditorIsNotReplacedUnderTheCursor() {
        val a = notes.create(null, RichText("a"), "A")
        sync()
        drive.noteFile(a.id).content = "# A\n\nfrom the web"
        sync(busy = a.id)
        assertEquals("a", text(a.id))
        sync()
        assertEquals("from the web", text(a.id))
    }

    @Test fun attachmentsGoUpComeDownAndGoWhenTakenOff() {
        java.io.File(attachments, "pic1.jpg").writeText("picture")
        val n = notes.create(null, RichText("see the picture\n\uFFFC", listOf(com.jlees.minotes.notes.Span(16, 17, com.jlees.minotes.notes.SpanType.ATTACHMENT, "pic1.jpg", name = "map.jpg"))), "Trip")
        sync()
        val up = drive.files.values.single { it.props["miAttachment"] == "pic1.jpg" }
        assertEquals("picture", up.content)
        assertEquals("![map.jpg](attachments/pic1.jpg)", drive.noteFile(n.id).content!!.lines().last()) // the note's text has it where it sits
        // a phone without the file (a new one, or after a restore) gets it
        java.io.File(attachments, "pic1.jpg").delete()
        sync()
        assertEquals("picture", java.io.File(attachments, "pic1.jpg").readText())
        // taken off the note: gone from Drive too
        notes.edit(n.id, "Trip", RichText("see the picture"))
        sync()
        assertTrue(up.trashed)
    }

    @Test fun aLockedNoteLeavesDriveAndComesBackWhenUnlocked() {
        val n = notes.create(null, RichText("secret"), "Bank")
        sync()
        notes.setLocked(n.id, true)
        sync()
        assertTrue(drive.noteFile(n.id).trashed) // off Drive (and so off the web)
        sync()
        assertNull(notes[n.id]!!.deletedAt) // and still a live note here, not "deleted on the web"
        notes.setLocked(n.id, false)
        sync()
        assertFalse(drive.noteFile(n.id).trashed)
    }

    @Test fun notesRestoredFromABackupOnAnotherPhoneStayInTheirFolders() {
        // the first phone syncs a note in Work
        val work = notes.addFolder("Work")
        val n = notes.create(work.id, RichText("screws"), "Hardware")
        sync()
        // a second phone: the same notes and folders from a backup, and no sync state of its own
        val backedUp = notes.notes to notes.folders
        val second = NotesStore(JsonStore(Files.createTempDirectory("notes2").toFile())).apply { addAll(backedUp.first, backedUp.second) }
        val secondSync = NotesSync(JsonStore(Files.createTempDirectory("sync2").toFile()), second, attachments, signIn = { "token" }, driveFor = { drive })
        runBlocking { assertTrue(secondSync.run { null }) }
        val folderInDrive = drive.files.values.single { it.folder && it.props["miFolder"] == work.id }.id
        assertEquals(folderInDrive, drive.noteFile(n.id).parent) // still in Work in Drive
        assertEquals(work.id, second[n.id]!!.folder)               // and on the second phone
        sync()
        assertEquals(work.id, notes[n.id]!!.folder)                // and back on the first
    }
}
