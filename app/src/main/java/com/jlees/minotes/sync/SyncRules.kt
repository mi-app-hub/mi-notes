// Sync with Google Drive: what to do, decided without the network or Android, so every case is unit-tested
// (SyncRulesTest). Each note is compared three ways: as it is on the phone, as its Drive file is, and as both were the
// last time they were in step. Whatever changed since then wins, field by field (its text, folder, pin, colour, whether
// it's deleted); a note whose text changed on both sides keeps the phone's text and comes in from Drive as a copy, so
// nothing is ever lost.
//
// Drive layout, shared by every mi. app (mi-brand "Sync with Google Drive"), inside Drive's hidden app data folder (only
// mi.'s apps see it): mi/<app>/…; for mi. Notes, mi/notes/<Folder>/<Title>.md, notes in no folder in mi/notes itself.
// What Markdown can't hold (the note's id, pin and colour) rides in each file's appProperties.
package com.jlees.minotes.sync

import com.jlees.minotes.notes.Note
import com.jlees.minotes.notes.NoteColor
import com.jlees.minotes.notes.Folder
import com.jlees.minotes.notes.Reminder
import kotlinx.serialization.Serializable

/** A note and its Drive file as they were when last in step. [localMd5]: the phone's Markdown of it then; [remoteMd5]: the file's. */
@Serializable
data class SyncedNote(
    val noteId: String,
    val fileId: String,
    val localMd5: String,
    val remoteMd5: String,
    val folder: String? = null,
    val pinned: Boolean = false,
    val color: NoteColor = NoteColor.NONE,
    val deleted: Boolean = false,
    val reminder: Reminder? = null,
)

/** A folder and its Drive folder as they were when last in step. */
@Serializable
data class SyncedFolder(val folderId: String, val driveId: String, val name: String, val deleted: Boolean = false)

/** What sync remembers between runs. Belongs to this phone and this Google account: never in a backup. */
@Serializable
data class SyncState(
    /** The Drive folder mi/notes, once found or made. */
    val root: String? = null,
    val notes: List<SyncedNote> = emptyList(),
    val folders: List<SyncedFolder> = emptyList(),
    /** When the last sync finished (ms), 0 before the first. */
    val lastSync: Long = 0,
    /** mi. Notes' files and folders on Drive as of the last sync, kept up to date from Drive's changes feed. */
    val remote: List<RemoteFile> = emptyList(),
    /** Where Drive's changes feed carries on from (what changed since the last sync); null: list everything. */
    val pageToken: String? = null,
    /** The attachments in Drive that a note here had at the last sync: one no note has now was taken off here, so goes from Drive too. */
    val attachments: List<String> = emptyList(),
)

/** One of mi. Notes' files or folders on Drive, as listed. [noteId] for a note, [folderId] for a folder (appProperties). */
@Serializable
data class RemoteFile(
    val id: String,
    val name: String,
    val parent: String?,
    val md5: String = "",
    val trashed: Boolean = false,
    val isFolder: Boolean = false,
    val noteId: String? = null,
    val folderId: String? = null,
    val pinned: Boolean = false,
    val color: NoteColor = NoteColor.NONE,
    val created: Long = 0,
    val reminder: Reminder? = null,
    /** An attachment's file name (in mi/notes/attachments): never a note or a folder. */
    val attachment: String? = null,
    /** "root", "family", "attachments": a folder of sync's own. */
    val role: String? = null,
)

/** One entry of Drive's changes feed: [file] changed (or was made), or, null, it's gone or no longer one of mi. Notes'. */
data class Change(val fileId: String, val file: RemoteFile?)

/** The files as they were ([before]), with [changes] applied in order; mi/notes itself ([root]) is never one of them. */
fun applyChanges(before: List<RemoteFile>, changes: List<Change>, root: String): List<RemoteFile> {
    val files = LinkedHashMap<String, RemoteFile>()
    before.forEach { files[it.id] = it }
    for (c in changes) if (c.file == null || c.fileId == root) files.remove(c.fileId) else files[c.fileId] = c.file
    return files.values.toList()
}

/** What one note needs. */
sealed interface NoteAction {
    val noteId: String
    /** On the phone only: make its file. */
    data class Upload(override val noteId: String) : NoteAction
    /** In Drive only (made on the web): make the note. */
    data class Download(override val noteId: String, val fileId: String) : NoteAction
    /**
     * On both, changed on one side or both: bring them in step. [pullText]: the file's text replaces the note's;
     * [pushText]: the note's text replaces the file's; [conflict]: both changed, so the phone's text stays and the
     * file's comes in as a new note. [merged]: the folder, pin, colour and deleted the two end up with.
     */
    data class Update(override val noteId: String, val fileId: String, val pullText: Boolean, val pushText: Boolean, val conflict: Boolean, val merged: Meta, val local: Meta, val remote: Meta) : NoteAction
    /** Gone from the phone for good (deleted forever, or out of Recently Deleted): its file goes to Drive's trash. */
    data class TrashFile(override val noteId: String, val fileId: String) : NoteAction
    /** Nothing left on either side: forget it. */
    data class Forget(override val noteId: String) : NoteAction
}

/** A note's details besides its text, the ones sync carries. */
data class Meta(val folder: String?, val pinned: Boolean, val color: NoteColor, val deleted: Boolean, val reminder: Reminder? = null)

/**
 * What each note needs. [localMd5] is the MD5 of a note's Markdown as mi. Notes writes it (the file's content);
 * [folderOf] turns a Drive folder id into a local folder id (null: mi/notes itself, or a folder sync doesn't know).
 */
fun planNotes(
    local: List<Note>,
    state: List<SyncedNote>,
    remote: List<RemoteFile>,
    localMd5: (Note) -> String,
    folderOf: (String?) -> String?,
): List<NoteAction> {
    val files = remote.filter { !it.isFolder && it.noteId != null }
    val byFile = files.associateBy { it.id }
    val byNote = files.groupBy { it.noteId!! }
    val known = state.associateBy { it.noteId }
    val out = ArrayList<NoteAction>()
    val seen = HashSet<String>()
    fun remoteMeta(r: RemoteFile) = Meta(folderOf(r.parent), r.pinned, r.color, r.trashed, r.reminder)
    fun localMeta(n: Note) = Meta(n.folder, n.pinned, n.color, n.deletedAt != null, n.reminder)

    for (n in local) {
        seen += n.id
        val s = known[n.id]
        val r = s?.let { byFile[it.fileId] } ?: byNote[n.id]?.firstOrNull { !it.trashed } ?: byNote[n.id]?.firstOrNull()
        when {
            // never synced (or sync forgot): its file, if one exists already, is matched by the note's id
            s == null && r == null -> if (n.deletedAt == null) out += NoteAction.Upload(n.id)
            s == null -> {
                val same = r!!.md5 == localMd5(n)
                val lm = localMeta(n)
                out += NoteAction.Update(n.id, r.id, pullText = false, pushText = !same, conflict = false, merged = lm, local = lm, remote = remoteMeta(r))
            }
            // its file is gone from Drive altogether (deleted for good there, not just trashed): put it back
            r == null -> out += if (n.deletedAt == null) NoteAction.Upload(n.id) else NoteAction.Forget(n.id)
            else -> {
                val md5 = localMd5(n)
                val lText = md5 != s.localMd5
                val rText = r.md5 != s.remoteMd5
                // both changed to the same text (a sync cut short after sending the phone's): in step, nothing to send or copy
                val same = r.md5 == md5
                val lm = localMeta(n); val rm = remoteMeta(r)
                val base = Meta(s.folder, s.pinned, s.color, s.deleted, s.reminder)
                // field by field, the side that changed it since the last sync wins; when both did, the phone does
                val merged = Meta(
                    folder = pick(base.folder, lm.folder, rm.folder),
                    pinned = pick(base.pinned, lm.pinned, rm.pinned),
                    color = pick(base.color, lm.color, rm.color),
                    deleted = pick(base.deleted, lm.deleted, rm.deleted),
                    reminder = pick(base.reminder, lm.reminder, rm.reminder),
                )
                val conflict = lText && rText && !same
                if (lText || rText || merged != lm || merged != rm)
                    out += NoteAction.Update(n.id, r.id, pullText = rText && !lText && !same, pushText = lText && !same, conflict = conflict, merged = merged, local = lm, remote = rm)
            }
        }
    }
    // in Drive but not on the phone: made on the web, or the phone deleted it for good
    for ((noteId, fs) in byNote) {
        if (noteId in seen) continue
        seen += noteId
        val s = known[noteId]
        val f = fs.firstOrNull { !it.trashed } ?: fs.first()
        out += when {
            s == null -> if (f.trashed) continue else NoteAction.Download(noteId, f.id)
            f.trashed -> NoteAction.Forget(noteId)
            else -> NoteAction.TrashFile(noteId, f.id)
        }
    }
    for (s in state) if (s.noteId !in seen) out += NoteAction.Forget(s.noteId)
    return out
}

/** Of a field's value when last in step ([base]), on the phone and on Drive: the one that changed, the phone's if both did. */
internal fun <T> pick(base: T, local: T, remote: T): T = if (local != base) local else remote

/** What one folder needs. */
sealed interface FolderAction {
    data class Upload(val folderId: String) : FolderAction
    data class Download(val driveId: String) : FolderAction
    data class Rename(val folderId: String, val driveId: String, val name: String, val onPhone: Boolean, val onDrive: Boolean) : FolderAction
    /**
     * On both already, alike, but not in step before (a backup restored on another phone, sync turned off and on):
     * nothing to change, but sync must know they're one folder, or the notes in it would read as in no folder.
     */
    data class Link(val folderId: String, val driveId: String, val name: String) : FolderAction
    /** Deleted on the phone: its Drive folder goes to the trash. */
    data class TrashDrive(val folderId: String, val driveId: String) : FolderAction
    /** Trashed on Drive: deleted on the phone (its notes move out of it, as deleting a folder does). */
    data class DeleteLocal(val folderId: String) : FolderAction
    data class Forget(val folderId: String) : FolderAction
}

/** What each folder needs, the same way as [planNotes]: folders are matched by their id, kept in appProperties. */
fun planFolders(local: List<Folder>, state: List<SyncedFolder>, remote: List<RemoteFile>): List<FolderAction> {
    val dirs = remote.filter { it.isFolder && it.folderId != null }
    val byFolder = dirs.groupBy { it.folderId!! }
    val known = state.associateBy { it.folderId }
    val out = ArrayList<FolderAction>()
    val seen = HashSet<String>()
    for (f in local) {
        seen += f.id
        val s = known[f.id]
        val r = byFolder[f.id]?.let { list -> list.firstOrNull { !it.trashed } ?: list.first() }
        when {
            r == null -> out += FolderAction.Upload(f.id)
            r.trashed && s != null && f.name == s.name -> out += FolderAction.DeleteLocal(f.id)
            else -> {
                val base = s?.name ?: r.name
                val name = pick(base, f.name, r.name)
                if (name != f.name || name != r.name || r.trashed) out += FolderAction.Rename(f.id, r.id, name, onPhone = name != f.name, onDrive = name != r.name || r.trashed)
                else if (s == null) out += FolderAction.Link(f.id, r.id, r.name)
            }
        }
    }
    for ((folderId, list) in byFolder) {
        if (folderId in seen) continue
        seen += folderId
        val r = list.firstOrNull { !it.trashed } ?: list.first()
        out += when {
            known[folderId] == null -> if (r.trashed) continue else FolderAction.Download(r.id)
            r.trashed -> FolderAction.Forget(folderId)
            else -> FolderAction.TrashDrive(folderId, r.id)
        }
    }
    for (s in state) if (s.folderId !in seen) out += FolderAction.Forget(s.folderId)
    return out
}

/**
 * What attachments need (each named by its file). [wanted]: those the phone's notes have (locked notes' left out);
 * [here]: files on the phone; [onDrive]: file → Drive id; [known]: those in step at the last sync.
 */
data class AttachmentPlan(val upload: List<String>, val download: List<Pair<String, String>>, val trash: List<String>, val known: List<String>)

fun planAttachments(wanted: Set<String>, here: Set<String>, onDrive: Map<String, String>, known: Set<String>): AttachmentPlan {
    val upload = (wanted intersect here) - onDrive.keys
    val download = (wanted - here).mapNotNull { f -> onDrive[f]?.let { f to it } }
    // only one in step before goes: one put in Drive on the web, for a note this phone hasn't brought in yet, stays
    val trash = (onDrive.keys - wanted).filter { it in known }.map { onDrive.getValue(it) }
    return AttachmentPlan(upload.toList(), download, trash, (wanted intersect (onDrive.keys + upload)).toList())
}

/** Whether nothing of mi. Notes' is left in Drive folder [driveId] (so trashing it can't take a note with it). */
fun emptyOnDrive(driveId: String, files: Collection<RemoteFile>): Boolean = files.none { it.parent == driveId && !it.trashed }

/** The file name a note gets: its title (or "Untitled"), made safe for Drive and every computer it may be copied to. */
fun fileNameFor(title: String, taken: Set<String>): String {
    val base = title.trim().replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), " ").replace(Regex(" {2,}"), " ").trim().take(100).ifBlank { "Untitled" }
    if ("$base.md" !in taken) return "$base.md"
    var i = 2
    while ("$base ($i).md" in taken) i++
    return "$base ($i).md"
}
