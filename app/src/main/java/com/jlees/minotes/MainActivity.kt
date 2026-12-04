package com.jlees.minotes

import android.content.Intent
import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.jlees.minotes.ui.App
import com.jlees.minotes.ui.common.Haptics
import com.jlees.minotes.ui.common.LocalHaptics

class MainActivity : androidx.fragment.app.FragmentActivity() {
    private val vm: NotesViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen().setKeepOnScreenCondition { !vm.ready }
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        vm.start(if (savedInstanceState == null) request(intent) else null)
        vm.authenticate = { why, ok -> com.jlees.minotes.lock.Lock.ask(this, why, ok) }
        // with App Lock on (or a locked note open), Recents shows nothing of the notes, and screenshots can't be taken
        lifecycleScope.launch {
            androidx.compose.runtime.snapshotFlow { vm.ready && (vm.settings.appLock || vm.openId?.let { vm.notes[it]?.locked } == true) }.collect { secure ->
                if (secure) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
        // one Haptics for the whole UI, following the Gesture Haptics setting
        val haptics = Haptics(window.decorView) { vm.settings.hapticFeedback }
        setContent { if (vm.ready) CompositionLocalProvider(LocalHaptics provides haptics) { App(vm, this) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        request(intent)?.let(vm::receive)
    }

    /** What [i] asks of mi. Notes: shared text, the New Note shortcut, or a minotes:// link (NotesRules.incoming). */
    private fun request(i: Intent?) = i?.let {
        if (it.action == com.jlees.minotes.remind.Reminders.OPEN_NOTE) it.getStringExtra("id")?.let(com.jlees.minotes.notes.Incoming::Open)
        else com.jlees.minotes.notes.incoming(it.action, it.getStringExtra(Intent.EXTRA_TEXT), it.dataString)
    }

    override fun onStart() { super.onStart(); vm.returned(); vm.syncOnReturn() } // changes made on the web come in
    override fun onResume() { super.onResume(); vm.lock.resumed() } // (back from a see-through screen: no grace owed)
    override fun onStop() { vm.saveNow(); vm.syncNow(); vm.left(); super.onStop() } // and the latest go up
    override fun onDestroy() { vm.authenticate = null; super.onDestroy() } // (the prompt belongs to this Activity)

    // every screen mi. Notes opens itself goes through these (pickers, the camera, sharing, Google's sign-in, Android's
    // PIN screen behind the fingerprint prompt): coming back from one isn't leaving the app, for App Lock
    @Deprecated("Deprecated in Java")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        vm.lock.leavingOnPurpose(); @Suppress("DEPRECATION") super.startActivityForResult(intent, requestCode, options)
    }
    override fun startIntentSenderForResult(intent: android.content.IntentSender, requestCode: Int, fillInIntent: Intent?, flagsMask: Int, flagsValues: Int, extraFlags: Int, options: Bundle?) {
        vm.lock.leavingOnPurpose(); super.startIntentSenderForResult(intent, requestCode, fillInIntent, flagsMask, flagsValues, extraFlags, options)
    }
}
