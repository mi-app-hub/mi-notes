package com.jlees.minotes

import com.jlees.minotes.home.syncStatus
import com.jlees.minotes.sync.NotesSync
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The home page's sync capsule says what's going on, in a few words. */
@RunWith(RobolectricTestRunner::class)
class SyncStatusTest {
    private val now = 10_000_000L
    @Test fun saysWhatSyncIsDoing() {
        assertEquals("Syncing…", syncStatus(true, null, 0, now).second)
        assertEquals("Sign in again", syncStatus(false, NotesSync.SIGNED_OUT, now, now).second)
        assertEquals("Not synced", syncStatus(false, "Google Drive had a problem. Try again in a moment", now, now).second)
        assertEquals("Offline", syncStatus(false, com.jlees.minotes.sync.NotesSync.OFFLINE, now, now).second) // no connection says so
        assertEquals("Not synced yet", syncStatus(false, null, 0, now).second)
        assertEquals("Synced just now", syncStatus(false, null, now - 20_000, now).second)
        assertEquals(true, syncStatus(false, null, now - 5 * 60_000, now).second.startsWith("Synced 5 min"))
    }
}
