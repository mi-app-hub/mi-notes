package com.jlees.minotes

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.jlees.minotes.data.LockAfter
import com.jlees.minotes.notes.RichText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** App Lock and locked notes: when mi. Notes asks again, and what it hides when it does. */
@RunWith(RobolectricTestRunner::class)
class LockTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private fun vm() = NotesViewModel(app, SavedStateHandle()).apply {
        authenticate = { _, ok -> ok() } // (Android's prompt, always you)
        lockAvailable = { true }          // (a phone with a screen lock)
        updateSettings { copy(appLock = true, lockAfter = LockAfter.NOW) }
    }

    @Test fun leavingTheAppLocksItAndHidesWhatShowedANote() {
        val vm = vm()
        val n = vm.notes.create(null, RichText("secret"), "Bank").also { vm.notes.setLocked(it.id, true) }
        vm.open(n.id, null)
        vm.ask = Ask.History(n.id) // a dialog: a window of its own, above the lock screen
        vm.left(); vm.returned()
        assertTrue(vm.appLocked)
        assertNull(vm.ask)
        assertNull(vm.openId) // the locked note isn't left open behind the lock
    }

    @Test fun backFromAScreenTheAppOpenedItselfDoesntLockIt() {
        val vm = vm()
        vm.lock.leavingOnPurpose() // the photo picker, the camera, Android's PIN screen…
        vm.left(); vm.returned()
        assertFalse(vm.appLocked)
        vm.left(); vm.returned() // leaving on your own, after: it locks
        assertTrue(vm.appLocked)
    }

    @Test fun aLockedNoteAsksBeforeItOpensOrShowsItsMenu() {
        val vm = vm()
        var asked = 0
        vm.authenticate = { _, _ -> asked++ } // (not you: the prompt is closed)
        val n = vm.notes.create(null, RichText("secret"), "Bank").also { vm.notes.setLocked(it.id, true) }
        vm.open(n.id, null); vm.showMenu(n.id)
        assertEquals(2, asked)
        assertNull(vm.openId); assertNull(vm.menuFor)
    }

    @Test fun aSeeThroughScreenTheAppOpenedOwesNoGrace() {
        val vm = vm()
        vm.lock.leavingOnPurpose(); vm.lock.resumed() // the share sheet: mi. Notes paused, never stopped
        vm.left(); vm.returned() // later, leaving on your own
        assertTrue(vm.appLocked)
    }

    @Test fun lockAgainCountsLockAfterAndTheGrace() {
        val min = 60_000L
        assertFalse(com.jlees.minotes.lock.lockAgain(0, 10 * min, 0, false)) // never left
        assertTrue(com.jlees.minotes.lock.lockAgain(1, 1, 0, false))         // Right Away
        assertFalse(com.jlees.minotes.lock.lockAgain(1, 4 * min, 1, true))  // 1 min, back from a picker within the grace
        assertTrue(com.jlees.minotes.lock.lockAgain(1, 7 * min, 1, true))
    }

    @Test fun withNoScreenLockToCheckWithNobodyIsLockedOut() {
        val vm = vm()
        var asked = 0
        vm.authenticate = { _, _ -> asked++ } // (Android's prompt can't succeed: nothing to check with)
        vm.lockAvailable = { false }          // a backup with App Lock restored here, or the screen lock removed since
        vm.left(); vm.returned()
        vm.unlockApp()
        assertFalse(vm.appLocked)
        assertFalse(vm.settings.appLock) // and App Lock is off
        val n = vm.notes.create(null, RichText("secret"), "Bank").also { vm.notes.setLocked(it.id, true) }
        vm.open(n.id, null)
        assertEquals(n.id, vm.openId) // a locked note opens too
        assertEquals(0, asked)
    }
}
