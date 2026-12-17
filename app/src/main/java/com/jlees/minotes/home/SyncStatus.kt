// Google Drive sync on the home page, while it's on: how it's going, in the header (tap it to sync now), and pulling the
// notes down to sync (Gestures › Pull to Refresh). Nothing here shows while sync is off.
package com.jlees.minotes.home

import android.text.format.DateUtils
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.jlees.minotes.NotesViewModel
import com.jlees.minotes.sync.NotesSync
import com.jlees.minotes.sync.rememberSignIn
import com.jlees.minotes.ui.common.LocalUi
import com.jlees.minotes.ui.common.Sym
import com.jlees.minotes.ui.common.Txt
import com.jlees.minotes.ui.common.pressScale
import com.jlees.minotes.ui.common.touchable
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

/** What sync is doing, in a few words, and the symbol for it. */
internal fun syncStatus(running: Boolean, problem: String?, lastSync: Long, now: Long): Pair<String, String> = when {
    running -> "sync" to "Syncing…"
    problem == NotesSync.SIGNED_OUT -> "cloud" to "Sign in again"
    problem == NotesSync.OFFLINE -> "cloud_off" to "Offline"
    problem != null -> "cloud" to "Not synced"
    lastSync == 0L -> "cloud" to "Not synced yet"
    now - lastSync < 60_000 -> "cloud" to "Synced just now"
    else -> "cloud" to "Synced " + DateUtils.getRelativeTimeSpanString(lastSync, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE)
}

/**
 * The header's sync capsule: tap to sync now (or sign in to Google again, when that's what it needs). While sync is off
 * it says so, and opens the setting that turns it on.
 */
@Composable
fun SyncStatus(vm: NotesViewModel) {
    val ui = LocalUi.current
    if (!vm.settings.driveSync) return Capsule("cloud_off", "Sync is off", ui.cs.onSurfaceVariant, ui.cs.onSurfaceVariant, "Google Drive sync is off. Tap to turn it on") { vm.openSyncSettings() }
    val s = vm.sync
    // "Synced 3 min ago" moves on by itself, once a minute, while the app is on screen
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(s.state.lastSync, lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) { while (true) { now = System.currentTimeMillis(); delay(60_000) } }
    }
    val (icon, text) = syncStatus(s.running, s.problem, s.state.lastSync, now)
    val signIn = rememberSignIn { email -> vm.syncTurnedOn(email) }
    val bad = s.problem != null
    Capsule(icon, text, if (bad) ui.cs.error else ui.cs.primary, if (bad) ui.cs.error else ui.cs.onSurfaceVariant,
        // why it didn't sync is read out too (the capsule has room for only a word or two)
        if (s.problem == NotesSync.SIGNED_OUT) "Google Drive: ${s.problem}. Tap to sign in"
        else "Google Drive: $text. ${s.problem?.let { "$it. " } ?: ""}Tap to sync now", turning = s.running) { if (s.problem == NotesSync.SIGNED_OUT) signIn() else vm.syncNow(announce = true) }
}

/** The capsule itself: a symbol (turning while [turning]) and a few words, pressed like the app's other tiles. */
@Composable
private fun Capsule(icon: String, text: String, tint: androidx.compose.ui.graphics.Color, ink: androidx.compose.ui.graphics.Color, label: String, turning: Boolean = false, onClick: () -> Unit) {
    val ui = LocalUi.current
    val source = remember { MutableInteractionSource() }
    val turn = if (turning) {
        val t = rememberInfiniteTransition(label = "syncing")
        t.animateFloat(0f, -360f, infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Restart), label = "turn")
    } else null
    Row(
        Modifier.pressScale(source).heightIn(min = 36.dp).clip(CircleShape).background(ui.cs.surfaceContainerHigh)
            .touchable(source = source, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = label }
            .padding(start = 10.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(18.dp).graphicsLayer { rotationZ = turn?.value ?: 0f }) { Sym(icon, 18f, tint) }
        Txt(text, 13f, ink, ui.semibold, Modifier.padding(start = 6.dp), maxLines = 1)
    }
}

/**
 * Pulling the notes down at their top syncs with Google Drive, with mi.'s round refresh mark turning as you pull (while
 * sync and Gestures › Pull to Refresh are on; otherwise just [content]). The mark stays while that sync runs.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncPull(vm: NotesViewModel, content: @Composable () -> Unit) {
    if (!vm.settings.driveSync || !vm.settings.pullToRefresh) return content()
    val ui = LocalUi.current
    var pulled by remember { mutableStateOf(false) }
    // a sync started some other way (after an edit) shows in the header, not here
    LaunchedEffect(vm.sync.running) { if (!vm.sync.running) pulled = false }
    val state = rememberPullToRefreshState()
    val refreshing = pulled && vm.sync.running
    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = { pulled = true; vm.syncNow(announce = true) },
        state = state,
        indicator = {
            PullToRefreshDefaults.Indicator(state, refreshing, Modifier.align(Alignment.TopCenter),
                containerColor = ui.cs.surfaceContainerHigh, color = ui.cs.primary)
        },
    ) { content() }
}
