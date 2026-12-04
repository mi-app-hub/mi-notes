package com.jlees.minotes

import com.jlees.minotes.notes.Folder
import com.jlees.minotes.notes.Note
import com.jlees.minotes.notes.NoteColor
import com.jlees.minotes.notes.RichText
import com.jlees.minotes.sync.Change
import com.jlees.minotes.sync.FolderAction
import com.jlees.minotes.sync.Meta
import com.jlees.minotes.sync.NoteAction
import com.jlees.minotes.sync.RemoteFile
import com.jlees.minotes.sync.SyncedFolder
import com.jlees.minotes.sync.SyncedNote
import com.jlees.minotes.sync.applyChanges
import com.jlees.minotes.sync.emptyOnDrive
import com.jlees.minotes.sync.planAttachments
import com.jlees.minotes.sync.fileNameFor
import com.jlees.minotes.sync.planFolders
import com.jlees.minotes.sync.planNotes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sync's decisions: each note and folder compared as it is on the phone, in Drive, and when last in step. */
class SyncRulesTest {
    // a note's "MD5" here is its text, so changes are easy to see
    private fun md5(n: Note) = n.body.text
    private fun folderOf(drive: String?) = mapOf("dWork" to "work")[drive]
    private fun note(id: String, text: String, folder: String? = null, pinned: Boolean = false, deleted: Boolean = false) =
        Note(id, "", RichText(text), folder, pinned, deletedAt = if (deleted) 1L else null)
    private fun file(noteId: String, text: String, parent: String? = "root", pinned: Boolean = false, trashed: Boolean = false, id: String = "f$noteId") =
        RemoteFile(id, "$noteId.md", parent, md5 = text, trashed = trashed, noteId = noteId, pinned = pinned)
    private fun synced(noteId: String, text: String, folder: String? = null, pinned: Boolean = false, deleted: Boolean = false) =
        SyncedNote(noteId, "f$noteId", text, text, folder, pinned, NoteColor.NONE, deleted)
    private fun plan(local: List<Note>, state: List<SyncedNote>, remote: List<RemoteFile>) = planNotes(local, state, remote, ::md5, ::folderOf)

    @Test fun aNewNoteOnThePhoneIsUploadedAndOneFromTheWebIsDownloaded() {
        val p = plan(listOf(note("a", "hi")), emptyList(), listOf(file("b", "from web")))
        assertEquals(listOf(NoteAction.Upload("a"), NoteAction.Download("b", "fb")), p)
    }

    @Test fun nothingChangedMeansNothingToDo() {
        assertEquals(emptyList<NoteAction>(), plan(listOf(note("a", "hi")), listOf(synced("a", "hi")), listOf(file("a", "hi"))))
    }

    @Test fun theSideThatChangedTheTextWins() {
        val up = plan(listOf(note("a", "edited on phone")), listOf(synced("a", "hi")), listOf(file("a", "hi"))).single() as NoteAction.Update
        assertTrue(up.pushText && !up.pullText && !up.conflict)
        val down = plan(listOf(note("a", "hi")), listOf(synced("a", "hi")), listOf(file("a", "edited on web"))).single() as NoteAction.Update
        assertTrue(down.pullText && !down.pushText && !down.conflict)
    }

    @Test fun textChangedOnBothSidesKeepsBoth() {
        val u = plan(listOf(note("a", "phone")), listOf(synced("a", "hi")), listOf(file("a", "web"))).single() as NoteAction.Update
        assertTrue(u.conflict && u.pushText && !u.pullText) // the phone's text stays; the web's comes in as a copy
    }

    @Test fun detailsMergeFieldByField() {
        // pinned on the phone, moved into Work on the web: both happen
        val u = plan(listOf(note("a", "hi", pinned = true)), listOf(synced("a", "hi")), listOf(file("a", "hi", parent = "dWork"))).single() as NoteAction.Update
        assertEquals(Meta("work", pinned = true, color = NoteColor.NONE, deleted = false), u.merged)
        assertTrue(!u.pullText && !u.pushText)
    }

    @Test fun aReminderSetOnEitherSideComesToTheOther() {
        val r = com.jlees.minotes.notes.Reminder(5_000, com.jlees.minotes.notes.Repeat.WEEKLY)
        val fromWeb = plan(listOf(note("a", "hi")), listOf(synced("a", "hi")), listOf(file("a", "hi").copy(reminder = r))).single() as NoteAction.Update
        assertEquals(r, fromWeb.merged.reminder)
        val removedHere = plan(listOf(note("a", "hi")), listOf(synced("a", "hi").copy(reminder = r)), listOf(file("a", "hi").copy(reminder = r))).single() as NoteAction.Update
        assertEquals(null, removedHere.merged.reminder) // taken off on the phone: off in Drive too
        assertEquals(r, com.jlees.minotes.sync.reminderOf(com.jlees.minotes.sync.reminderProp(r)))
    }

    @Test fun deletingMovesBetweenRecentlyDeletedAndDrivesTrash() {
        val toTrash = plan(listOf(note("a", "hi", deleted = true)), listOf(synced("a", "hi")), listOf(file("a", "hi"))).single() as NoteAction.Update
        assertTrue(toTrash.merged.deleted)
        val fromTrash = plan(listOf(note("a", "hi")), listOf(synced("a", "hi")), listOf(file("a", "hi", trashed = true))).single() as NoteAction.Update
        assertTrue(fromTrash.merged.deleted) // trashed on the web: into Recently Deleted on the phone
    }

    @Test fun deletedForeverOnThePhoneTrashesTheFileAndAFileGoneFromDriveIsPutBack() {
        assertEquals(listOf(NoteAction.TrashFile("a", "fa")), plan(emptyList(), listOf(synced("a", "hi")), listOf(file("a", "hi"))))
        assertEquals(listOf(NoteAction.Forget("a")), plan(emptyList(), listOf(synced("a", "hi")), listOf(file("a", "hi", trashed = true))))
        assertEquals(listOf(NoteAction.Upload("a")), plan(listOf(note("a", "hi")), listOf(synced("a", "hi")), emptyList()))
        assertEquals(listOf(NoteAction.Forget("a")), plan(emptyList(), listOf(synced("a", "hi")), emptyList()))
    }

    @Test fun aNoteWhoseSyncWasForgottenIsMatchedToItsFileByID() {
        val same = plan(listOf(note("a", "hi")), emptyList(), listOf(file("a", "hi"))).single() as NoteAction.Update
        assertTrue(!same.pushText && !same.pullText)
        val differs = plan(listOf(note("a", "phone")), emptyList(), listOf(file("a", "web"))).single() as NoteAction.Update
        assertTrue(differs.pushText) // the phone's copy goes up; nothing is pulled over it
    }

    @Test fun foldersAreMadeRenamedAndDeletedEitherWay() {
        val drive = { id: String, name: String, trashed: Boolean -> RemoteFile("d$id", name, "root", isFolder = true, folderId = id, trashed = trashed) }
        assertEquals(listOf(FolderAction.Upload("work"), FolderAction.Download("dhome")),
            planFolders(listOf(Folder("work", "Work")), emptyList(), listOf(drive("home", "Home", false))))
        assertEquals(listOf(FolderAction.Rename("work", "dwork", "Jobs", onPhone = true, onDrive = false)),
            planFolders(listOf(Folder("work", "Work")), listOf(SyncedFolder("work", "dwork", "Work")), listOf(drive("work", "Jobs", false))))
        assertEquals(listOf(FolderAction.Rename("work", "dwork", "Jobs", onPhone = false, onDrive = true)),
            planFolders(listOf(Folder("work", "Jobs")), listOf(SyncedFolder("work", "dwork", "Work")), listOf(drive("work", "Work", false))))
        assertEquals(listOf(FolderAction.DeleteLocal("work")),
            planFolders(listOf(Folder("work", "Work")), listOf(SyncedFolder("work", "dwork", "Work")), listOf(drive("work", "Work", true))))
        assertEquals(listOf(FolderAction.TrashDrive("work", "dwork")),
            planFolders(emptyList(), listOf(SyncedFolder("work", "dwork", "Work")), listOf(drive("work", "Work", false))))
    }

    @Test fun aFolderOnBothThatSyncHasntSeenBeforeIsLinked() {
        // a backup restored on a new phone (or sync turned off and on): the same folder on both, nothing to change
        val drive = RemoteFile("dwork", "Work", "root", isFolder = true, folderId = "work")
        assertEquals(listOf(FolderAction.Link("work", "dwork", "Work")), planFolders(listOf(Folder("work", "Work")), emptyList(), listOf(drive)))
        // once linked, nothing more
        assertEquals(emptyList<FolderAction>(), planFolders(listOf(Folder("work", "Work")), listOf(SyncedFolder("work", "dwork", "Work")), listOf(drive)))
    }

    @Test fun changesFromDriveUpdateTheFilesAsTheyWere() {
        val before = listOf(file("a", "1"), file("b", "2"))
        val after = applyChanges(before, listOf(
            Change("fa", file("a", "edited")),  // changed
            Change("fb", null),                 // gone for good (or no longer mi. Notes')
            Change("fc", file("c", "new")),     // made on the web
            Change("root", RemoteFile("root", "notes", null)), // mi/notes itself is never one of the files
        ), root = "root")
        assertEquals(listOf("fa" to "edited", "fc" to "new"), after.map { it.id to it.md5 })
    }

    @Test fun aFolderDeletedOnThePhoneIsTrashedOnlyOnceNothingIsLeftInIt() {
        // trashing a Drive folder trashes what's still in it: a note left there would come back as deleted
        val inWork = file("a", "hi", parent = "dWork")
        assertTrue(!emptyOnDrive("dWork", listOf(inWork)))
        assertTrue(emptyOnDrive("dWork", listOf(inWork.copy(parent = "root"))))
        assertTrue(emptyOnDrive("dWork", listOf(inWork.copy(trashed = true)))) // already in Recently Deleted
    }

    @Test fun attachmentsGoUpComeDownAndOnlyOnesInStepBeforeGo() {
        val p = planAttachments(wanted = setOf("a.jpg", "b.pdf"), here = setOf("a.jpg"), onDrive = mapOf("b.pdf" to "db", "c.jpg" to "dc", "web.jpg" to "dw"), known = setOf("c.jpg"))
        assertEquals(listOf("a.jpg"), p.upload)
        assertEquals(listOf("b.pdf" to "db"), p.download)
        // c was in step and no note has it now: it goes; one added on the web for a note not brought in yet stays
        assertEquals(listOf("dc"), p.trash)
        assertEquals(setOf("a.jpg", "b.pdf"), p.known.toSet())
    }

    @Test fun fileNamesAreSafeAndNeverClash() {
        assertEquals("Groceries.md", fileNameFor("Groceries", emptySet()))
        assertEquals("Untitled.md", fileNameFor("  ", emptySet()))
        assertEquals("a b.md", fileNameFor("a/b", emptySet()))
        assertEquals("Groceries (2).md", fileNameFor("Groceries", setOf("Groceries.md")))
        assertEquals("Groceries (3).md", fileNameFor("Groceries", setOf("Groceries.md", "Groceries (2).md")))
    }
}
