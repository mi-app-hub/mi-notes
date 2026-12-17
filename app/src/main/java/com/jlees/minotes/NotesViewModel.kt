// Holds the stores and the app-wide UI state (which note is open, which sheet, which dialog), and coordinates between
// them. Note and folder changes themselves are NotesStore's; this decides when they happen (with Undo, mostly).
package com.jlees.minotes

import com.jlees.minotes.notes.counted
import com.jlees.minotes.notes.expiredWords
import com.jlees.minotes.notes.expiredCount
import com.jlees.minotes.data.KeepDeleted
import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jlees.minotes.data.Backup
import com.jlees.minotes.data.JsonStore
import com.jlees.minotes.data.Saver
import com.jlees.minotes.data.Settings
import com.jlees.minotes.data.importedOver
import com.jlees.minotes.data.migrated
import com.jlees.minotes.notes.Folder
import com.jlees.minotes.notes.Incoming
import com.jlees.minotes.notes.appended
import com.jlees.minotes.notes.noteTitled
import com.jlees.minotes.notes.ListKind
import com.jlees.minotes.notes.Note
import com.jlees.minotes.notes.NotesStore
import com.jlees.minotes.notes.RichText
import com.jlees.minotes.notes.Span
import com.jlees.minotes.notes.SpanType
import com.jlees.minotes.ui.common.Notices
import com.jlees.minotes.ui.common.Undo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** The saved-state key for the open note (see openId). */
private const val OPEN_NOTE = "openNote"

/** The full-screen sheets over the home page. */
enum class Sheet { NONE, SETTINGS, TRASH }

/** The dialogs mi. Notes asks with. */
sealed interface Ask {
    data class RenameNote(val id: String) : Ask
    /** [thenMove]: the new folder takes this note in once made (from Move to Folder). */
    data class NewFolder(val thenMove: String? = null) : Ask
    data class RenameFolder(val id: String) : Ask
    /** A folder chip held: what to do with that folder (a choice list). */
    data class FolderMenu(val id: String) : Ask
    data class MoveNote(val id: String) : Ask
    /** Remind Me: when the note's reminder rings (remind/). */
    data class Reminder(val id: String) : Ask
    /** Version History: the note's earlier versions, to look at and restore (history/). */
    data class History(val id: String) : Ask
    data class Alert(val title: String, val message: String, val confirm: String? = null, val destructive: Boolean = false, val onConfirm: () -> Unit = {}) : Ask
}

class NotesViewModel(app: Application, private val saved: androidx.lifecycle.SavedStateHandle) : AndroidViewModel(app) {
    private val store = JsonStore(File(app.filesDir, "data"))
    val notes = NotesStore(store)

    var settings by mutableStateOf(Settings()); private set
    private val settingsSaver = Saver(300, { settings }) { store.write("settings", Settings.serializer(), it) }
    var ready by mutableStateOf(false); private set

    /** The folder the home page shows; null is All Notes. */
    var folder by mutableStateOf<String?>(null)
    var query by mutableStateOf("")
    /** Search's filters (tags, when edited, what's in a note), shown under the folders while searching. */
    var filter by mutableStateOf(com.jlees.minotes.notes.SearchFilter())
    /** The search field is open (the filters show while it is). */
    var searchOpen by mutableStateOf(false)
    /** Searching narrows the notes: words typed, or a filter on. */
    val searching get() = query.isNotBlank() || !filter.isEmpty
    /** The note open in the editor, and the card it grew out of (window px), to shrink back into. */
    // kept in the saved state too: if Android closes the app in the background (a photo being taken for a scan inside
    // the note), the note opens again where it was, and the scan's answer has somewhere to go
    private var openIdState by mutableStateOf<String?>(saved.get<String>(OPEN_NOTE))
    var openId: String?
        get() = openIdState
        private set(v) {
            val was = openIdState
            if (was != null && was != v) keepVersion(was)
            if (v != null && v != was) openedAs = notes[v]
            openIdState = v; saved[OPEN_NOTE] = v
        }
    /** The open note as it was when it opened: kept in its Version History when it closes changed. */
    private var openedAs: Note? = null
    private fun keepVersion(id: String) {
        flushEditor()
        val before = openedAs?.takeIf { it.id == id } ?: return
        val now = notes[id] ?: return
        if (before.title != now.title || before.body != now.body) viewModelScope.launch(Dispatchers.IO) { com.jlees.minotes.history.History.keep(getApplication(), before) }
    }

    /** Puts [v] back as note [id]'s title and text; what it had becomes a version too, and Undo brings it back. */
    fun restoreVersion(id: String, v: com.jlees.minotes.history.Version) {
        if (openId == id) closeNote() // (the editor holds the text it opened with)
        val now = notes[id] ?: return
        viewModelScope.launch(Dispatchers.IO) { com.jlees.minotes.history.History.keep(getApplication(), now) }
        notes.edit(id, v.title, v.body)
        Notices.current = com.jlees.minotes.ui.common.Undo("Version restored") { notes.edit(id, now.title, now.body) }
    }
    var openFrom by mutableStateOf<Rect?>(null); private set
    var sheet by mutableStateOf(Sheet.NONE)
    var settingsSearch by mutableStateOf("")
    /** The Settings section to open at (its id) the next time Settings opens, then forgotten. */
    var settingsStart by mutableStateOf<String?>(null)
    /** And the setting there to scroll to and light up, as a search result does: (its heading, its label). */
    var settingsFind by mutableStateOf<Pair<String?, String>?>(null)
    var ask by mutableStateOf<Ask?>(null)
    /** The note whose menu is open (long press on its card, or ⋮ in the editor). */
    var menuFor by mutableStateOf<String?>(null)
    /** Sync with Google Drive (Backup & Reset), off unless turned on. */
    val sync = com.jlees.minotes.sync.NotesSync(store, notes, com.jlees.minotes.attach.Attachments.dir(app),
        // the web's text coming in over a note's: what it had is kept in its Version History
        onReplaced = { before -> viewModelScope.launch(Dispatchers.IO) { com.jlees.minotes.history.History.keep(app, before) } }, signIn = { expired ->
        if (expired != null) com.jlees.minotes.sync.DriveAuth.clear(app, expired)
        com.jlees.minotes.sync.DriveAuth.token(app)
    })
    /** The attachment open in the viewer: (its note's id, its file), or null. */
    var viewing by mutableStateOf<Pair<String, String>?>(null)

    /** Copies picked pictures or PDFs in (off the main thread), then hands them to [then]; says when one couldn't be added. */
    fun importAttachments(uris: List<android.net.Uri>, then: (List<com.jlees.minotes.notes.Attachment>) -> Unit) {
        viewModelScope.launch {
            // making pictures small takes a moment each: it says so meanwhile (rather than looking as if nothing happened)
            val adding = Notices.working(if (uris.size == 1) "Adding…" else "Adding ${uris.size} files…")
            val added = try { com.jlees.minotes.attach.Attachments.add(getApplication(), uris) } finally { Notices.done(adding) }
            if (added.size < uris.size) Notices.show(if (added.isEmpty()) "Couldn't add that file" else "Some files couldn't be added")
            if (added.isNotEmpty()) then(added)
        }
    }

    /** The open note's editor: taking an attachment out of its text (where it was), and putting it back (set by EditorScreen while it's open). */
    var removeFromEditor: ((String) -> Int)? = null
    var putBackInEditor: ((Int, com.jlees.minotes.notes.Attachment) -> Unit)? = null

    /** Takes [a] out of the open note's text (the viewer's Remove); Undo puts it back where it was (its file stays until the app next starts). */
    fun detach(a: com.jlees.minotes.notes.Attachment) {
        val at = removeFromEditor?.invoke(a.file) ?: return
        if (at < 0) return
        Notices.current = com.jlees.minotes.ui.common.Undo(if (a.isPdf) "PDF removed" else "Picture removed") { putBackInEditor?.invoke(at, a) }
    }

    /** Something changed while a sync was running: another runs when it ends. */
    private var syncAgain = false
    val updater = com.jlees.minotes.update.Updater(this)
    val whatsNew = com.jlees.minotes.update.WhatsNew(this)

    /** Where each card is on screen (window px), so the editor can grow out of it. */
    val cardBounds = androidx.compose.runtime.mutableStateMapOf<String, Rect>()
    /** Where the home bar's Pill is (window px): Settings' and Recently Deleted's search Pills grow out of it. */
    var barPill: Rect? = null
    /** Where the open note's toolbar Pill is (window px), when the note is fully open: it turns into [barPill] on the way out. */
    var toolPill: () -> Rect? = { null }
    /** How open the note is (0 the home page … 1 the note filling the screen), read while it grows or shrinks. */
    var noteOpen: () -> Float = { 0f }
    /** The note open over the home page, or growing out of / shrinking back into its card: that card hides meanwhile. */
    var shownNote by mutableStateOf<String?>(null)

    private var started = false

    /** Loads everything (once per process: the ViewModel outlives a rotation). */
    fun start(request: Incoming?) {
        if (started) { request?.let(::receive); return }
        started = true
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                settings = store.read("settings", Settings.serializer())?.sanitized()?.migrated() ?: Settings()
                notes.load(keepDays = settings.keepDeleted.days)
                sync.load()
            }
            folder = settings.lastFolder?.takeIf { id -> notes.folders.any { it.id == id } }
            appLocked = settings.appLock
            if (openId != null && notes[openId] == null) openId = null // (deleted since, by another copy of the data)
            (notes.savers + settingsSaver).forEach { it.launchIn(viewModelScope) }
            ready = true
            if (store.keptAside) Notices.show("Couldn't read some saved data. It was kept aside", long = true)
            whatsNew.checkAtLaunch()
            updater.checkQuietly()
            request?.let(::receive)
            watchForSync()
            watchReminders()
            withContext(Dispatchers.IO) {
                com.jlees.minotes.history.History.clean(getApplication(), notes.notes)
                com.jlees.minotes.attach.Attachments.clean(getApplication(), notes.notes) { com.jlees.minotes.history.History.attachmentFiles(getApplication()) }
                // an update downloaded last time has been installed (or given up on) by now: its APK needn't stay
                File(getApplication<Application>().cacheDir, "updates").deleteRecursively()
            }
        }
    }

    fun updateSettings(f: Settings.() -> Settings) {
        val before = settings.keepDeleted
        settings = settings.f()
        if (settings.keepDeleted != before) notes.purge(settings.keepDeleted.days)
    }

    // ---- Keep Deleted Notes: a shorter period deletes older notes for good, so whatever shortens it says so first

    /**
     * What a Keep Deleted Notes of [keep] would delete for good now, among your notes and a backup's [extra] ones, as the
     * questions say it ("3 notes deleted more than 1 week ago will be deleted for good."); null when it deletes none.
     */
    fun expiringSentence(keep: KeepDeleted, extra: List<Note> = emptyList()): String? =
        expiredCount(notes.notes + extra.filter { notes[it.id] == null }, System.currentTimeMillis(), keep.days)
            .takeIf { it > 0 }?.let { "${expiredWords(it, keep.label)} will be deleted for good." }

    /** Settings › Recently Deleted › Keep Deleted Notes: at once, or after asking when it would delete notes. */
    fun setKeepDeleted(keep: KeepDeleted) {
        val gone = expiringSentence(keep) ?: return updateSettings { copy(keepDeleted = keep) }
        ask = Ask.Alert("Delete Older Notes?", "$gone This can't be undone.", "Delete", destructive = true) {
            updateSettings { copy(keepDeleted = keep) }
        }
    }

    fun showFolder(id: String?) { folder = id; if (settings.lastFolder != id) updateSettings { copy(lastFolder = id) } }

    // ---- notes

    /** A new note in the folder showing, opened. [checklist]: it starts as a checklist. */
    fun newNote(checklist: Boolean = false, from: Rect? = null) {
        val body = if (checklist) RichText("", listOf(Span(0, 0, SpanType.PARA, ListKind.CHECK.name.lowercase()))) else RichText()
        open(notes.create(folder, body).id, from)
    }

    fun open(id: String, from: Rect? = cardBounds[id]) {
        if (!unlocked(id, "Open the locked note") { open(id, from) }) return
        menuFor = null; openFrom = from; openId = id
    }

    /** The menu of note [id] (a locked note's asks first: it can copy and share the note). */
    fun showMenu(id: String) { if (unlocked(id, "Open the locked note") { menuFor = id }) menuFor = id }

    // ---- Security (lock/)

    /** mi. Notes is locked (App Lock): LockScreen covers it until Android's prompt says it's you. */
    var appLocked by mutableStateOf(false); private set
    /** Android's prompt, saying why it's asking, then the action once it's you (set by MainActivity). */
    var authenticate: ((String, () -> Unit) -> Unit)? = null
    /** When App Lock asks again, and the locked notes open without asking (lock/AppLock). */
    val lock = com.jlees.minotes.lock.AppLock()

    /** True when note [id] can be shown now; else Android's prompt asks, and [then] runs once it's you. */
    private fun unlocked(id: String, why: String, then: () -> Unit): Boolean {
        if (notes[id]?.locked != true || lock.isUnlocked(id)) return true
        itsYou(why) { lock.unlock(id); then() }
        return false
    }

    fun unlockApp() = itsYou("Unlock mi. Notes") { appLocked = false }

    /** Whether the phone has a screen lock (or a fingerprint or face) to check with (a stand-in in the tests). */
    var lockAvailable: () -> Boolean = { com.jlees.minotes.lock.Lock.available(getApplication()) }

    /**
     * Android's prompt, then [ok] once it's you. With nothing on the phone to check with (no screen lock: removed since,
     * or a backup with App Lock on restored here), nobody could ever unlock: it goes straight through, and App Lock
     * turns itself off and says so.
     */
    private fun itsYou(why: String, ok: () -> Unit) {
        if (!lockAvailable()) {
            if (settings.appLock) { updateSettings { copy(appLock = false) }; Notices.show("App Lock is off: this phone has no screen lock", long = true) }
            ok(); return
        }
        authenticate?.invoke(why, ok)
    }

    /** Leaving mi. Notes (the Activity stopped): the time is kept, for [returned]. */
    fun left() = lock.left(System.currentTimeMillis())
    /**
     * Back after Lock After or longer (AppLock decides, with its grace for screens mi. Notes opened itself): the app
     * locks again (App Lock), and so do the notes opened before.
     */
    fun returned() {
        if (!lock.returned(System.currentTimeMillis(), settings.lockAfter.minutes)) return
        // what showed a note's words goes: a dialog is a window of its own, above the lock screen, and a locked note
        // shouldn't be open again behind it
        if (openId?.let { notes[it]?.locked } == true) closeNote()
        if (settings.appLock) { appLocked = true; ask = null; menuFor = null; viewing = null }
    }

    /** Locks note [id] (it leaves Drive at the next sync) or, once it's you, unlocks it. */
    fun toggleLock(id: String) {
        val n = notes[id] ?: return
        if (!lockAvailable()) return Notices.show("Set a screen lock on your phone first", long = true)
        if (n.locked) { notes.setLocked(id, false); Notices.show("Note unlocked", done = true); return }
        notes.setLocked(id, true); lock.unlock(id)
        Notices.show(if (settings.driveSync) "Note locked. It stays on this phone, off Google Drive" else "Note locked", done = true)
    }

    /** App Lock turned on or off: either way, once it's you. */
    fun setAppLock(on: Boolean) {
        if (on && !lockAvailable()) return Notices.show("Set a screen lock on your phone first", long = true)
        itsYou(if (on) "Turn on App Lock" else "Turn off App Lock") { updateSettings { copy(appLock = on) } }
    }

    /** Leaving the editor. Every note is kept, blank ones too (they show as "Untitled"). */
    fun closeNote() { openId = null }

    /** A scan, or text shared from another app, as a new note in the folder showing, opened: its first line the title
     *  when it's plain, short and more follow. */
    fun newNoteFrom(rt: RichText) {
        val nl = rt.text.indexOf('\n')
        val titled = nl in 1..80 && rt.spans.none { it.type == SpanType.PARA && it.start == 0 }
        val body = if (!titled) rt else RichText(rt.text.substring(nl + 1), rt.spans.map { it.copy(start = it.start - nl - 1, end = it.end - nl - 1) })
        open(notes.create(folder, body, if (titled) rt.text.substring(0, nl) else "").id, null)
    }

    /** A request from outside (NotesRules.incoming): shared text, the New Note shortcut, a minotes:// link. */
    fun receive(r: Incoming) {
        sheet = Sheet.NONE; menuFor = null // the note comes up in front of whatever was showing
        fun create(title: String, text: String) = open(notes.create(folder, RichText(text), title).id, null)
        when (r) {
            is Incoming.Open -> notes[r.id]?.takeIf { it.deletedAt == null }?.let { open(it.id, null) }
            is Incoming.Shared -> newNoteFrom(RichText(r.text.trim()))
            Incoming.Blank -> newNote()
            is Incoming.New -> create(r.title, r.text)
            is Incoming.Append -> {
                val n = noteTitled(notes.notes, r.title) ?: return create(r.title, r.text)
                flushEditor() // what's being typed is saved first, so the addition goes after it
                notes.edit(n.id, n.title, appended(notes[n.id]!!.body, r.text))
                // open in the editor already: it closes (the editor holds the text it opened with), the note keeps the addition
                if (openId == n.id) closeNote() else open(n.id, null)
            }
        }
    }

    fun deleteNote(id: String) {
        val n = notes[id] ?: return
        val index = notes.notes.indexOf(n)
        if (openId == id) openId = null
        menuFor = null
        notes.delete(id)
        Notices.current = Undo("Note deleted") { notes.put(n, index) }
    }

    fun togglePin(id: String) {
        val n = notes[id] ?: return
        notes.setPinned(id, !n.pinned)
        Notices.show(if (n.pinned) "Unpinned" else "Pinned", done = !n.pinned)
    }

    fun duplicate(id: String) { notes.duplicate(id)?.let { Notices.show("Duplicated", done = true) }; menuFor = null }

    fun moveTo(id: String, folderId: String?) {
        val before = notes[id]?.folder
        notes.move(id, folderId)
        val name = notes.folder(folderId)?.name ?: "All Notes"
        Notices.current = Undo("Moved to $name") { notes.move(id, before) }
    }

    fun deleteForever(id: String) = notes.deleteForever(id)

    /** Back out of Recently Deleted; Undo puts them back in it, each with the days it had left. */
    fun restoreFromTrash(ids: List<String>) {
        val was = ids.mapNotNull { notes[it] }
        if (was.isEmpty()) return
        was.forEach { notes.restore(it.id) }
        Notices.current = Undo(if (was.size == 1) "Restored" else "Restored ${was.size} notes") { was.forEach { notes.replace(it) } }
    }

    fun emptyTrash() {
        ask = Ask.Alert("Empty Recently Deleted?", "Every note in Recently Deleted will be deleted for good. This can't be undone.", "Empty", destructive = true) {
            notes.emptyTrash()
        }
    }

    // ---- folders

    fun deleteFolder(id: String) {
        val inIt = notes.notes.filter { it.folder == id }.map { it.id }
        val (f, i) = notes.deleteFolder(id) ?: return
        if (folder == id) showFolder(null)
        Notices.current = Undo("Folder deleted") { notes.restoreFolder(f, i, inIt) }
    }

    // ---- backup

    // Google Drive sync belongs to this phone and its account: a backup never turns it on elsewhere
    fun backup() = Backup(settings.copy(driveSync = false, driveAccount = ""), notes.notes, notes.folders)

    /** A backup read back: its notes are added to yours (one you already have stays as it is); its settings replace yours. */
    fun restore(b: Backup) {
        val before = notes.notes.size
        notes.addAll(b.notes, b.folders)
        val added = notes.notes.size - before
        settings = b.settings.importedOver(settings)
        notes.purge(settings.keepDeleted.days) // what the import's question said would go, goes now (not silently at the next start)
        Notices.show("Restored ${counted(added, "note")}", done = true)
    }

    /** Notes from Import Notes, into the folder showing; [skipped] ("1 file was too big") ends the notice when set. */
    fun importNotes(added: List<Note>, skipped: String = "") {
        notes.addAll(added.map { it.copy(folder = folder) }, emptyList<Folder>())
        val imported = "Imported ${counted(added.size, "note")}"
        Notices.show(if (skipped.isEmpty()) imported else "$imported. $skipped", done = skipped.isEmpty())
    }

    /** Back to the defaults; the hidden state (the walkthrough seen, this phone's update and What's New marks, the folder showing), Google Drive sync and App Lock stay. */
    fun resetSettings() {
        val s = settings
        settings = Settings(walkthroughSeen = s.walkthroughSeen, lastFolder = s.lastFolder, lastUpdateCheck = s.lastUpdateCheck, lastSeenVersion = s.lastSeenVersion,
            driveSync = s.driveSync, driveAccount = s.driveAccount, // sync is this phone's link to an account, not a look
            appLock = s.appLock, lockAfter = s.lockAfter, // and App Lock takes a fingerprint to turn off: a reset doesn't
            notificationsAsked = s.notificationsAsked) // (this phone has asked already, as a restored backup keeps too)
        notes.purge(settings.keepDeleted.days) // a shorter default period: what the question said would go, goes now
        Notices.show("Settings reset", done = true)
    }

    /**
     * Wipe All Data: every note, folder and setting is deleted, and the app starts again fresh (as just
     * installed). It quits at once after deleting, so nothing in memory can be saved back.
     */
    fun wipeAll(activity: android.app.Activity) {
        val app = getApplication<Application>()
        app.filesDir.listFiles()?.forEach { it.deleteRecursively() }
        app.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
        app.packageManager.getLaunchIntentForPackage(app.packageName)?.let {
            activity.startActivity(it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK))
        }
        Runtime.getRuntime().exit(0)
    }

    /** The open note's editor hands over what was typed in its last moment (set by EditorScreen while a note is open). */
    var flushEditor: () -> Unit = {}

    /** Leaving the app: the editor's last keystrokes first, then whatever changed since it was last on disk. */
    // ---- Sync with Google Drive

    /**
     * Syncs now, if it's on. Asked while one is running, another follows it (what changed meanwhile may not be in it).
     * [announce]: say how it went (Sync Now, turning it on).
     */
    fun syncNow(announce: Boolean = false) {
        if (!settings.driveSync) return
        if (sync.running) { syncAgain = true; return }
        viewModelScope.launch {
            val ok = sync.run(busy = { openId })
            if (announce || (!ok && sync.problem == com.jlees.minotes.sync.NotesSync.SIGNED_OUT))
                Notices.show(if (ok) "Synced with Google Drive" else sync.problem ?: "Couldn't sync", done = ok)
            if (syncAgain && ok) { syncAgain = false; syncNow() }
        }
    }

    /** Back in the app: syncs, so changes made on the web come in (with Drive's changes feed, one request when none were). */
    fun syncOnReturn() { if (ready) syncNow() }

    /** Settings › Backup & Reset, where Sync with Google Drive is turned on (the home page's "Sync is off"). */
    fun openSyncSettings() { settingsSearch = ""; settingsStart = "data"; settingsFind = com.jlees.minotes.sync.SYNC_ROW; sheet = Sheet.SETTINGS }

    /**
     * While sync is on: a sync at launch, and after anything that changes what's kept in Drive: a note made, edited,
     * moved, pinned, deleted or restored, a folder made, renamed or deleted. A note being written waits until it's
     * closed (not a sync for every word); everything else syncs a moment after it happens, quick changes together.
     */
    private fun watchForSync() {
        syncNow()
        viewModelScope.launch {
            // what's kept changed since the last sync was asked for (a note only opened and closed needn't sync)
            var changed = false
            var last = notes.notes to notes.folders
            androidx.compose.runtime.snapshotFlow { Triple(notes.notes, notes.folders, openId) }
                .drop(1).collectLatest { (ns, fs, open) ->
                    if (ns !== last.first || fs !== last.second) { changed = true; last = ns to fs }
                    if (open != null || !changed) return@collectLatest
                    kotlinx.coroutines.delay(2_000)
                    changed = false
                    syncNow()
                }
        }
    }

    /** Keeps Android's alarms in step with the notes' reminders (and what each one's notification says). */
    private fun watchReminders() {
        viewModelScope.launch {
            androidx.compose.runtime.snapshotFlow {
                notes.notes.filter { it.reminder != null }.map { listOf(it.id, it.reminder, it.deletedAt == null, it.locked, it.title) } to settings.appLock
            }.distinctUntilChanged().collectLatest { (_, private) ->
                kotlinx.coroutines.delay(500)
                val all = notes.notes
                withContext(Dispatchers.Default) { com.jlees.minotes.remind.Reminders.schedule(getApplication(), all, private) }
                // a reminder to ring (one synced from another phone, say) with notifications off for mi. Notes: said once
                val now = System.currentTimeMillis()
                val due = all.any { n -> n.deletedAt == null && n.reminder?.let { com.jlees.minotes.notes.nextTime(it, now) } != null }
                if (due && !settings.notificationsAsked && !androidx.core.app.NotificationManagerCompat.from(getApplication()).areNotificationsEnabled()) {
                    updateSettings { copy(notificationsAsked = true) } // said once, not at every start
                    Notices.current = com.jlees.minotes.ui.common.Undo("Allow notifications so reminders can show", action = "Allow", ms = 8000) {
                        runCatching {
                            getApplication<Application>().startActivity(android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, getApplication<Application>().packageName)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    }
                }
            }
        }
    }

    /** Turned on, after the question and Google's sign-in: the first sync starts. */
    fun syncTurnedOn(account: String) {
        updateSettings { copy(driveSync = true, driveAccount = account) }
        syncNow(announce = true)
    }

    /** Turned off: nothing more is synced; the notes in Drive stay there, and sync forgets what it knew. */
    fun syncTurnedOff() {
        updateSettings { copy(driveSync = false, driveAccount = "") }
        syncAgain = false
        viewModelScope.launch { sync.reset() }
        Notices.show("Stopped syncing with Google Drive")
    }

    fun saveNow() { flushEditor(); (notes.savers + settingsSaver).forEach { it.writeNow() } }
}
