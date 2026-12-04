package com.jlees.minotes

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.jlees.minotes.attach.Attachments
import com.jlees.minotes.history.History
import com.jlees.minotes.notes.Note
import com.jlees.minotes.notes.Reminder
import com.jlees.minotes.notes.RichText
import com.jlees.minotes.notes.Span
import com.jlees.minotes.notes.SpanType
import com.jlees.minotes.remind.Reminders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File

/** What's kept on the phone besides the notes: attachments' files, Version History, and reminders' alarms. */
@RunWith(RobolectricTestRunner::class)
class AttachmentFilesTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private fun withPicture(file: String) = RichText("see\n￼", listOf(Span(4, 5, SpanType.ATTACHMENT, file)))

    @Test fun aPictureOnlyAnEarlierVersionHasIsKeptForRestoringIt() {
        val dir = Attachments.dir(app)
        File(dir, "inVersion.jpg").writeText("x")
        val n = Note("n1", "Trip", withPicture("inVersion.jpg"), edited = 1)
        History.keep(app, n) // the version that had it
        assertEquals("Trip", History.read(app, "n1").single().title)
        val now = n.copy(body = RichText("see")) // taken out of the note since
        var historyRead = false
        Attachments.clean(app, listOf(n)) { historyRead = true; emptySet() }
        assertFalse(historyRead) // nothing loose: no history read at all
        File(dir, "nowhere.jpg").writeText("x")
        Attachments.clean(app, listOf(now)) { History.attachmentFiles(app) }
        assertTrue(File(dir, "inVersion.jpg").exists())
        assertFalse(File(dir, "nowhere.jpg").exists())
    }

    @Test fun withAppLockOnAReminderDoesntShowTheNotesTitle() {
        val am = shadowOf(app.getSystemService(android.app.AlarmManager::class.java))
        Reminders.schedule(app, listOf(Note("p1", "Bank PIN", RichText("x"), reminder = Reminder(System.currentTimeMillis() + 3_600_000))), private = true)
        val intent = shadowOf(am.scheduledAlarms.single().operation).savedIntent
        assertEquals("mi. Notes reminder", intent.getStringExtra("title"))
        assertEquals(null, intent.getStringExtra("text"))
    }

    @Test fun remindersSetAlarmsAndLetThemGo() {
        val am = shadowOf(app.getSystemService(android.app.AlarmManager::class.java))
        val n = Note("r1", "Call", RichText("x"), reminder = Reminder(System.currentTimeMillis() + 3_600_000))
        Reminders.schedule(app, listOf(n))
        assertEquals(1, am.scheduledAlarms.size)
        Reminders.schedule(app, listOf(n.copy(reminder = null))) // taken off
        assertEquals(0, am.scheduledAlarms.size)
        Reminders.schedule(app, listOf(n.copy(reminder = Reminder(1_000)))) // rang once, long ago: nothing to set
        assertEquals(0, am.scheduledAlarms.size)
    }
}
