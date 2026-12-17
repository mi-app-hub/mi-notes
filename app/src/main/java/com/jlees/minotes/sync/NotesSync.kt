// Runs a sync with Google Drive: finds (or makes) mi/notes in mi.'s hidden folder there, lists mi. Notes' files there, asks SyncRules what
// each folder and note needs, then does it: Drive calls off the main thread, changes to notes on it (the store is
// Compose state). What it learns is kept in sync.json, so the next run knows what changed since.
package com.jlees.minotes.sync

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.jlees.minotes.data.JsonStore
import com.jlees.minotes.notes.Note
import com.jlees.minotes.notes.NotesStore
import com.jlees.minotes.notes.markdownToNote
import com.jlees.minotes.notes.noteToMarkdown
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.UUID

/**
 * [signIn]: a Google token without showing anything (null when Google's sign-in has to be asked again); given the one
 * that just expired, it's forgotten first and a fresh one comes back. [driveFor]: the Drive calls, with the token to use.
 */
class NotesSync(
    private val store: JsonStore,
    private val notes: NotesStore,
    /** Where attachments' files are (attach/Attachments.dir). */
    private val attachmentsDir: java.io.File,
    /** A note whose text the web's is about to replace, as it was (for its Version History). */
    private val onReplaced: (Note) -> Unit = {},
    private val signIn: suspend (expired: String?) -> String?,
    driveFor: (token: () -> String) -> DriveApi = ::Drive,
) {
    var state by mutableStateOf(SyncState()); private set
    /** A sync is under way. */
    var running by mutableStateOf(false); private set
    /** Counts up each time a sync brings attachments' files to the phone (for what shows them to look again). */
    var filesArrived by androidx.compose.runtime.mutableIntStateOf(0); private set
    /** Why the last sync didn't finish, in plain words (null when it did). */
    var problem by mutableStateOf<String?>(null); private set
    private val lock = Mutex()

    fun load() { state = store.read(KEY, SyncState.serializer()) ?: SyncState() }

    /**
     * Forgets everything about Drive (sync turned off): turned on again, notes are matched to their files by id. Waits for
     * a sync under way, which would otherwise write what it knew back.
     */
    suspend fun reset() = lock.withLock {
        state = SyncState(); problem = null
        withContext(Dispatchers.IO) { store.write(KEY, SyncState.serializer(), state) }
    }

    // the sign-in token for the sync under way, renewed once if Google says it expired
    private var token = ""
    private val drive = driveFor { token }

    /** A Drive call off the main thread; an expired token is renewed once and the call tried again. */
    private suspend fun <T> io(f: () -> T): T = withContext(Dispatchers.IO) {
        try { f() } catch (e: DriveException) {
            if (e.code != 401) throw e
            token = signIn(token) ?: throw e
            f()
        }
    }

    /** mi. Notes' files and folders on Drive during a sync: what Drive said, then each of this sync's own changes. */
    private val files = LinkedHashMap<String, RemoteFile>()
    /** A file Drive just answered with (made or changed by this sync), kept in [files]. */
    private fun keep(o: kotlinx.serialization.json.JsonObject): RemoteFile = remoteOf(o).also { files[it.id] = it }

    /**
     * mi/notes and its files: what changed since the last sync, from Drive's changes feed (one request when nothing did),
     * applied to the files as they were then; or, the first time (or when Drive no longer knows where the feed was up to),
     * everything listed. Returns mi/notes' id and where the feed carries on from next time.
     */
    private fun snapshot(): Pair<String, String> {
        val token = state.pageToken; val root = state.root
        if (token != null && root != null) {
            try {
                val (changes, next) = drive.changes(token)
                files.clear()
                applyChanges(state.remote, changes.map { (id, o) -> Change(id, o?.takeIf(::isNotes)?.let(::remoteOf)) }, root).forEach { files[it.id] = it }
                return root to next
            } catch (e: DriveException) { if (e.code !in listOf(400, 404, 410)) throw e }
        }
        val next = drive.startPageToken() // first: a change made while listing is then in the next sync's feed
        val found = findRoot()
        files.clear()
        drive.list(hasProp(Props.APP, Props.NOTES)).map(::remoteOf).filter { it.id != found }.forEach { files[it.id] = it }
        return found to next
    }

    /**
     * One sync. [busy]: the note open in the editor now (asked before each note is done): its changes go up, but its text
     * isn't replaced under the cursor (that waits until it's closed).
     * Returns false when it couldn't finish ([problem] says why: [SIGNED_OUT] when Google's sign-in has to be asked again).
     */
    suspend fun run(busy: () -> String?): Boolean = lock.withLock {
        running = true; problem = null
        try {
            val signedIn = signIn(null)
            if (signedIn == null) { problem = SIGNED_OUT; return false }
            token = signedIn
            val (root, feed) = io { snapshot() }
            // what's done is kept as it's done, so a sync cut short (the app closed meanwhile) doesn't do it twice
            suspend fun keepState(s: SyncState, finished: Boolean = false) {
                state = s.copy(lastSync = if (finished) System.currentTimeMillis() else s.lastSync, remote = files.values.toList(), pageToken = feed)
                withContext(Dispatchers.IO) { store.write(KEY, SyncState.serializer(), state) }
            }
            var s = state.copy(root = root)
            val (folded, toTrash) = syncFolders(s, files.values.toList(), root)
            s = folded
            // a second pass uploads the copies a conflict brought in
            for (pass in 0..1) {
                val (next, copies) = try { syncNotes(s, files.values.toList(), root, busy, toTrash.map { it.folderId }.toSet()) }
                catch (e: Exception) {
                    // cut short (offline, Drive failing, the app closing): the notes already done are kept as done, or a
                    // later edit to one would look like both sides changed and bring in a copy of the phone's own text
                    partial?.let { withContext(kotlinx.coroutines.NonCancellable) { keepState(it) } }
                    throw e
                }
                s = next
                keepState(s)
                if (!copies) break
            }
            s = trashFolders(s, toTrash)
            keepState(syncAttachments(s, root), finished = true)
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e // (the app closing, not a problem with Drive)
        } catch (e: DriveException) {
            problem = when {
                e.code == 0 -> OFFLINE
                e.busy -> "Google Drive is busy. It'll sync again shortly"
                e.code == 401 || e.code == 403 -> SIGNED_OUT
                else -> "Google Drive had a problem. Try again in a moment" // (its code goes to the log, below)
            }
            android.util.Log.w("NotesSync", "sync failed: ${e.code} ${e.message}")
            false
        } catch (e: Exception) {
            problem = "Couldn't sync with Google Drive"
            android.util.Log.w("NotesSync", "sync failed", e)
            false
        } finally { running = false }
    }

    /**
     * The notes' attachments, after the notes (so one a note brought in from the web is known): each file goes up the
     * first time, comes down to a phone that hasn't got it, and goes from Drive once no note here has it. They live in
     * mi/notes/attachments, a file each, named and tagged by its file name.
     */
    private suspend fun syncAttachments(s0: SyncState, root: String): SyncState {
        val wanted = notes.notes.filter { !it.locked }.flatMap { it.attachments }.map { it.file }.filter { com.jlees.minotes.attach.isSafeName(it) }.toSet()
        val here = attachmentsDir.list().orEmpty().toSet()
        val onDrive = files.values.filter { it.attachment != null && !it.trashed }.associate { it.attachment!! to it.id }
        val plan = planAttachments(wanted, here, onDrive, s0.attachments.toSet())
        if (plan.upload.isNotEmpty()) {
            val folder = files.values.firstOrNull { it.isFolder && it.role == "attachments" && !it.trashed && it.parent == root }?.id
                ?: keep(io { drive.create("attachments", root, mapOf(Props.APP to Props.NOTES, Props.ROLE to "attachments")) }).id
            for (f in plan.upload) {
                val file = java.io.File(attachmentsDir, f)
                val mime = if (f.endsWith(".pdf", true)) "application/pdf" else "image/jpeg"
                keep(io { drive.upload(f, folder, mapOf(Props.APP to Props.NOTES, Props.ATTACHMENT to f), file, mime) })
            }
        }
        for ((f, id) in plan.download) {
            // written beside it first, so a download cut short never leaves half a file under its name
            val part = java.io.File(attachmentsDir, "$f.part")
            try { io { drive.downloadTo(id, part) }; part.renameTo(java.io.File(attachmentsDir, f)) } finally { part.delete() }
        }
        if (plan.download.isNotEmpty()) filesArrived++
        for (id in plan.trash) keep(io { drive.update(id, trashed = true) })
        return s0.copy(attachments = plan.known)
    }

    /** mi/notes in the hidden folder: found by its appProperties, else made (with mi/ around it, shared by the mi. apps). */
    private fun findRoot(): String {
        drive.list("${hasProp(Props.ROLE, "root")} and ${hasProp(Props.APP, Props.NOTES)} and trashed = false").firstOrNull()?.let { return remoteOf(it).id }
        val family = drive.list("${hasProp(Props.ROLE, "family")} and trashed = false").firstOrNull()?.let { remoteOf(it).id }
            ?: remoteOf(drive.create("mi", HIDDEN, mapOf(Props.ROLE to "family"))).id
        return remoteOf(drive.create("notes", family, mapOf(Props.APP to Props.NOTES, Props.ROLE to "root"))).id
    }

    /**
     * The folders; the second value: the Drive folders deleted on the phone, trashed by [trashFolders] once the notes have
     * moved out of them (trashing a Drive folder trashes everything still in it, which would delete those notes). They stay
     * in the state meanwhile, so the notes pass sees the notes in them move to No Folder.
     */
    private suspend fun syncFolders(s0: SyncState, remote: List<RemoteFile>, root: String): Pair<SyncState, List<SyncedFolder>> {
        val folders = s0.folders.associateBy { it.folderId }.toMutableMap()
        val toTrash = ArrayList<SyncedFolder>()
        val byDrive = remote.filter { it.isFolder }.associateBy { it.id }
        for (a in planFolders(notes.folders, s0.folders, remote)) when (a) {
            is FolderAction.Upload -> {
                val f = notes.folder(a.folderId) ?: continue
                val made = keep(io { drive.create(f.name, root, mapOf(Props.APP to Props.NOTES, Props.FOLDER to f.id)) })
                folders[f.id] = SyncedFolder(f.id, made.id, f.name)
            }
            is FolderAction.Download -> {
                val r = byDrive[a.driveId] ?: continue
                notes.addAll(emptyList(), listOf(com.jlees.minotes.notes.Folder(r.folderId!!, r.name)))
                folders[r.folderId] = SyncedFolder(r.folderId, r.id, r.name)
            }
            is FolderAction.Rename -> {
                if (a.onPhone) notes.renameFolder(a.folderId, a.name)
                if (a.onDrive) keep(io { drive.update(a.driveId, name = a.name, trashed = false) })
                folders[a.folderId] = SyncedFolder(a.folderId, a.driveId, a.name)
            }
            is FolderAction.TrashDrive -> folders[a.folderId]?.let { toTrash += it }
            is FolderAction.DeleteLocal -> { notes.deleteFolder(a.folderId); folders.remove(a.folderId) }
            is FolderAction.Forget -> folders.remove(a.folderId)
            is FolderAction.Link -> folders[a.folderId] = SyncedFolder(a.folderId, a.driveId, a.name)
        }
        return s0.copy(folders = folders.values.toList()) to toTrash
    }

    /**
     * Trashes the Drive folders deleted on the phone, now the notes are out of them. One still holding something (a note
     * open in the editor waits to move) stays remembered, to be trashed by the next sync.
     */
    private suspend fun trashFolders(s0: SyncState, toTrash: List<SyncedFolder>): SyncState {
        val empty = toTrash.filter { emptyOnDrive(it.driveId, files.values) }
        for (f in empty) keep(io { drive.update(f.driveId, trashed = true) })
        val ids = empty.map { it.folderId }.toSet()
        return s0.copy(folders = s0.folders.filter { it.folderId !in ids })
    }

    /** What a pass over the notes had done when it stopped (kept by [run] when the pass fails partway). */
    private var partial: SyncState? = null

    /** One pass over the notes; the second value: a conflict brought a copy in, to upload in another pass. */
    /** [deleted]: folders deleted on the phone whose Drive folders aren't trashed yet: a note new from Drive in one comes in with no folder. */
    private suspend fun syncNotes(s0: SyncState, remote: List<RemoteFile>, root: String, busy: () -> String?, deleted: Set<String>): Pair<SyncState, Boolean> {
        val driveOf = s0.folders.associate { it.folderId to it.driveId }
        val folderOf = s0.folders.associate { it.driveId to it.folderId }
        fun parentFor(folder: String?) = folder?.let { driveOf[it] } ?: root
        val files = remote.associateBy { it.id }
        // names already used in each Drive folder, so two notes with one title get "Title.md" and "Title (2).md"
        val names = HashMap<String, MutableSet<String>>()
        remote.filter { !it.trashed && !it.isFolder }.forEach { names.getOrPut(it.parent ?: root) { HashSet() } += it.name }
        /** The name for a note titled [title] in [parent]; [current] kept while it still fits ("Title.md", "Title (2).md"). */
        fun nameIn(parent: String, title: String, current: String? = null): String {
            val taken = names.getOrPut(parent) { HashSet() }
            val base = fileNameFor(title, emptySet()).removeSuffix(".md")
            if (current != null && (current == "$base.md" || Regex(Regex.escape(base) + " \\(\\d+\\)\\.md").matches(current))) return current
            return fileNameFor(title, taken).also { taken += it }
        }
        val synced = s0.notes.associateBy { it.noteId }.toMutableMap()
        var copies = false
        val now = System.currentTimeMillis()
        fun props(n: Note) = mapOf(Props.APP to Props.NOTES, Props.NOTE to n.id, Props.PINNED to n.pinned.toString(), Props.COLOR to n.color.name.lowercase(), Props.CREATED to n.created.toString(), Props.REMIND to reminderProp(n.reminder))
        fun record(n: Note, fileId: String, remoteMd5: String) {
            synced[n.id] = SyncedNote(n.id, fileId, md5(noteToMarkdown(n)), remoteMd5, n.folder, n.pinned, n.color, n.deletedAt != null, n.reminder)
        }

        partial = null
        try {
        // the notes as planned: one changed on the phone while this sync runs (typed in, pinned) is left for the next sync,
        // which that change starts, rather than done from what it was (and recorded as in step when it isn't)
        // a locked note isn't synced at all: to sync it's as if it weren't on the phone (its file in Drive goes to the
        // trash, as a note deleted for good would), and it comes back as a new one once it's unlocked
        val planned = notes.notes.filter { !it.locked }.associateBy { it.id }
        for (a in planNotes(planned.values.toList(), s0.notes, remote, { md5(noteToMarkdown(it)) }, { folderOf[it] })) {
            if ((a is NoteAction.Upload || a is NoteAction.Update) && notes[a.noteId] !== planned[a.noteId]) continue
            // the note open in the editor sends its changes up, but nothing replaces its text under the cursor: that waits
            if (a.noteId == busy() && a is NoteAction.Update && (a.pullText || a.conflict)) continue
            when (a) {
                is NoteAction.Upload -> {
                    val n = notes[a.noteId] ?: continue
                    val parent = parentFor(n.folder)
                    val made = keep(io { drive.create(nameIn(parent, n.title), parent, props(n), noteToMarkdown(n)) })
                    record(n, made.id, made.md5)
                }
                is NoteAction.Download -> {
                    val r = files[a.fileId] ?: continue
                    val md = io { drive.download(r.id) }
                    val n = markdownToNote(md, r.name.removeSuffix(".md"), a.noteId, now)
                        .copy(folder = folderOf[r.parent]?.takeIf { it !in deleted }, pinned = r.pinned, color = r.color, reminder = r.reminder, created = r.created.takeIf { it > 0 } ?: now)
                    notes.put(n)
                    // in a folder deleted on the phone: out of it on Drive too, before that folder goes to the trash
                    if (folderOf[r.parent] in deleted) keep(io { drive.update(r.id, name = nameIn(root, n.title), from = r.parent, to = root) })
                    record(n, r.id, r.md5)
                }
                is NoteAction.Update -> {
                    val r = files[a.fileId] ?: continue
                    var n = notes[a.noteId] ?: continue
                    if (a.pullText || a.conflict) {
                        val md = io { drive.download(r.id) }
                        // typed in (or opened in the editor) while it came down: the phone's text stays, for the next
                        // sync to weigh against Drive's
                        if (notes[a.noteId] !== planned[a.noteId] || a.noteId == busy()) continue
                        val from = markdownToNote(md, r.name.removeSuffix(".md"), a.noteId, now)
                        if (a.conflict) {
                            // both changed: the phone's text stays, the file's comes in beside it as a note of its own
                            val title = (from.title.ifBlank { "Untitled" }) + " (from Google Drive)"
                            notes.put(from.copy(id = UUID.randomUUID().toString(), title = title, folder = a.merged.folder, created = now, edited = now))
                            copies = true
                        } else { onReplaced(n); n = n.copy(title = from.title, body = from.body, edited = now) }
                    }
                    val m = a.merged
                    n = n.copy(folder = m.folder, pinned = m.pinned, color = m.color, reminder = m.reminder,
                        deletedAt = if (m.deleted) (n.deletedAt ?: now) else null)
                    if (n != notes[a.noteId]) notes.replace(n)
                    // Drive: the text if the phone's changed (or a conflict kept it), and whatever details differ
                    val pushText = a.pushText || a.conflict
                    val parent = parentFor(m.folder)
                    val moved = parent != (r.parent ?: root)
                    val name = if (pushText || moved) nameIn(parent, n.title, if (moved) null else r.name) else null
                    val metaChanged = m.pinned != a.remote.pinned || m.color != a.remote.color || m.reminder != a.remote.reminder
                    val result = if (pushText || moved || metaChanged || m.deleted != r.trashed)
                        keep(io { drive.update(r.id, name = name.takeIf { it != r.name }, props = if (metaChanged || pushText) props(n) else null,
                            trashed = m.deleted.takeIf { it != r.trashed }, from = r.parent, to = parent, content = if (pushText) noteToMarkdown(n) else null) })
                    else r
                    record(n, r.id, result.md5.ifBlank { r.md5 })
                }
                is NoteAction.TrashFile -> { keep(io { drive.update(a.fileId, trashed = true) }); synced.remove(a.noteId) }
                is NoteAction.Forget -> synced.remove(a.noteId)
            }
        }
        } finally { partial = s0.copy(notes = synced.values.toList()) }
        return s0.copy(notes = synced.values.toList()) to copies
    }

    /** Google Drive's space and what mi.'s hidden folder takes, or null when it can't be had (signed out, offline). */
    suspend fun storage(): Storage? = runCatching {
        token = signIn(null) ?: return null
        io { drive.storage() }
    }.getOrNull()

    companion object {
        private const val KEY = "sync"
        const val SIGNED_OUT = "Sign in to Google again to keep syncing"
        const val OFFLINE = "Couldn't reach Google Drive. Check your connection"
        fun md5(s: String): String = MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
