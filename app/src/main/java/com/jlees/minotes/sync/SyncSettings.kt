// Settings › Backup & Reset › Google Drive: turning sync on (only after saying plainly that notes will leave this
// device, then Google's own sign-in), syncing now, and how full the Drive is. Off unless turned on. (The web app, web/,
// isn't published yet: its row comes back here when it is.)
package com.jlees.minotes.sync

import android.app.Activity
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.jlees.minotes.Ask
import com.jlees.minotes.NotesViewModel
import com.jlees.minotes.ui.common.LocalUi
import com.jlees.minotes.ui.common.MiSwitch
import com.jlees.minotes.ui.common.Notices
import com.jlees.minotes.ui.settings.Item
import com.jlees.minotes.ui.settings.SettingsHeading
import com.jlees.minotes.ui.settings.SettingsRow
import kotlinx.coroutines.launch

/** The sync setting's heading and label: where the home page's "Sync is off" takes you. */
val SYNC_ROW: Pair<String?, String> = "Google Drive" to "Sync with Google Drive"

fun syncRows(vm: NotesViewModel): List<SettingsRow> = listOfNotNull(
    SettingsHeading(SYNC_ROW.first!!),
    SettingsRow(SYNC_ROW.second, "google drive sync cloud backup web online account") { SyncItem(vm) },
    if (!vm.settings.driveSync) null else SettingsRow("Sync Now", "sync now google drive refresh") { SyncNowItem(vm) },
    if (!vm.settings.driveSync) null else SettingsRow("Drive Storage", "google drive storage space full quota free used") { StorageItem(vm) },
)

/**
 * Google's sign-in, then [onDone] with the account's email: at once when access was given before, else after Google's
 * account picker and consent screen.
 */
@Composable
fun rememberSignIn(onDone: (String) -> Unit): () -> Unit {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult // closed without signing in
        val r = runCatching { DriveAuth.fromIntent(ctx, res.data) }.getOrNull()
        if (r?.accessToken == null) Notices.show("Couldn't sign in to Google") else onDone(DriveAuth.email(r))
    }
    return {
        scope.launch {
            val r = runCatching { DriveAuth.authorize(ctx) }.getOrElse {
                // no Google Play services, or no connection
                Notices.show("Couldn't reach Google. Sync needs Google Play services", long = true); return@launch
            }
            val pending = r.pendingIntent
            if (r.hasResolution() && pending != null) launcher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
            else onDone(DriveAuth.email(r))
        }
    }
}

@Composable
private fun SyncItem(vm: NotesViewModel) {
    val on = vm.settings.driveSync
    val signIn = rememberSignIn { email -> vm.syncTurnedOn(email) }
    val subtitle = when {
        !on -> "Keep your notes in step with your Google Drive"
        else -> vm.settings.driveAccount.ifBlank { "Your Google account" }
    }
    Item("cloud", "Sync with Google Drive", subtitle, trailing = { MiSwitch(on, null) }, toggled = on, onClick = {
        vm.ask = if (!on) Ask.Alert(
            "Sync with Google Drive?",
            "Your notes and folders will be copied to your Google Drive, in a hidden folder only mi. Notes can open, and kept in step " +
                "with it. They'll leave this device and be stored by Google. You can turn this off anytime.",
            "Turn On",
        ) { signIn() }
        else Ask.Alert(
            "Stop Syncing?",
            "Your notes stay on this phone, and the copies in your Google Drive stay there too. Changes won't sync anymore. " +
                "To delete those copies, open Google Drive's settings › Manage apps › mi. Notes › Delete hidden app data.",
            "Stop Syncing",
        ) { vm.syncTurnedOff() }
    })
}

@Composable
private fun SyncNowItem(vm: NotesViewModel) {
    val signIn = rememberSignIn { email -> vm.syncTurnedOn(email) }
    val s = vm.sync
    val subtitle = when {
        s.running -> "Syncing…"
        s.problem != null -> s.problem!!
        s.state.lastSync == 0L -> "Not synced yet"
        else -> "Synced " + DateUtils.getRelativeTimeSpanString(s.state.lastSync, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString().replaceFirstChar { it.lowercase() }
    }
    // signed out (access removed in the Google account): Google's sign-in again, then the sync
    Item("sync", "Sync Now", subtitle, onClick = { if (s.problem == NotesSync.SIGNED_OUT) signIn() else vm.syncNow(announce = true) })
}

/**
 * How full the Google Drive account is, as a bar (all of it: the account's space; filled: what it uses), and under it
 * how large the notes' backup there is. Read when shown, so it's never stale.
 */
@Composable
private fun StorageItem(vm: NotesViewModel) {
    val ctx = LocalContext.current
    val ui = LocalUi.current
    // (asked, and what came back: null when Google Drive couldn't be reached)
    val storage by androidx.compose.runtime.produceState<Pair<Boolean, Storage?>>(false to null, vm.sync.state.lastSync) { value = true to vm.sync.storage() }
    val (asked, s) = storage
    fun size(b: Long) = android.text.format.Formatter.formatShortFileSize(ctx, b)
    val full = s?.limit != null && s.used >= s.limit * 0.95
    val subtitle = when {
        !asked -> "Checking…"
        s == null -> "Couldn't check Google Drive"
        s.limit == null -> "${size(s.used)} used"
        else -> "${size(s.used)} of ${size(s.limit)} used" + if (full) ". Almost full: new attachments may not sync" else ""
    }
    Item("cloud", "Drive Storage", subtitle, danger = full, below = {
        androidx.compose.foundation.layout.Column(Modifier.padding(start = 56.dp)) {
            val share = if (s?.limit != null && s.limit > 0) (s.used.toFloat() / s.limit).coerceIn(0f, 1f) else 0f
            androidx.compose.material3.LinearProgressIndicator(
                progress = { share },
                modifier = Modifier.fillMaxWidth().height(8.dp),
                color = if (full) ui.cs.error else ui.cs.primary,
                trackColor = ui.cs.secondaryContainer, // (the row is surfaceContainerHighest: the track shows against it)
                strokeCap = androidx.compose.ui.graphics.StrokeCap.Round,
                gapSize = 0.dp,
                drawStopIndicator = {},
            )
            com.jlees.minotes.ui.common.Txt(if (s == null) " " else "Notes backup: ${size(s.ours)}", 13f, ui.cs.onSurfaceVariant, ui.regular, Modifier.padding(top = 8.dp))
        }
    })
}
