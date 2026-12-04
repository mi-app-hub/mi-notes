// Reminders: a note's reminder rings as a notification at its time, and again each day, week, month or year when it
// repeats. Android's AlarmManager wakes ReminderReceiver then; nothing of mi. Notes runs in between. On time to the
// minute when Android allows it (Settings › Apps › Alarms & reminders), otherwise within a few minutes. After a restart
// or an update the reminders are set again (ReminderReceiver, from notes.json). A locked note's reminder says only that
// a locked note has one.
package com.jlees.minotes.remind

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import com.jlees.minotes.MainActivity
import com.jlees.minotes.R
import com.jlees.minotes.data.JsonStore
import com.jlees.minotes.notes.Note
import com.jlees.minotes.notes.Reminder
import com.jlees.minotes.notes.Repeat
import com.jlees.minotes.notes.displayTitle
import com.jlees.minotes.notes.previewLines
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import com.jlees.minotes.notes.nextTime

object Reminders {
    private const val CHANNEL = "reminders"
    const val OPEN_NOTE = "com.jlees.minotes.OPEN_NOTE"
    private const val RING = "com.jlees.minotes.REMIND"

    /**
     * Sets the alarm of every live note with a reminder still to ring, and lets go of the ones no note has now.
     * [private]: App Lock is on, so a notification says only that there's a reminder, not the note's title.
     */
    fun schedule(ctx: Context, notes: List<Note>, private: Boolean = false) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val now = System.currentTimeMillis()
        val due = notes.filter { it.deletedAt == null && it.reminder != null }.mapNotNull { n -> nextTime(n.reminder!!, now)?.let { n to it } }
        val prefs = ctx.getSharedPreferences("reminders", Context.MODE_PRIVATE)
        val ids = due.map { it.first.id }.toSet()
        for (id in prefs.getStringSet("ids", emptySet()).orEmpty() - ids) am.cancel(ring(ctx, id, null))
        for ((n, at) in due) set(ctx, am, at, ring(ctx, n.id, n, private))
        prefs.edit().putStringSet("ids", ids).apply()
    }

    /** Whether Android lets reminders ring on the minute (else within a few minutes of it). */
    fun exact(ctx: Context): Boolean = Build.VERSION.SDK_INT < 31 || ctx.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true

    private fun set(ctx: Context, am: AlarmManager, at: Long, pi: PendingIntent) {
        runCatching { if (exact(ctx)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) }
    }

    /** The alarm for note [id]: one per note (its id in the intent's data), carrying what the notification says. */
    private fun ring(ctx: Context, id: String, n: Note?, private: Boolean = false): PendingIntent {
        val i = Intent(ctx, ReminderReceiver::class.java).setAction(RING).setData(Uri.parse("minotes-reminder:$id")).putExtra("id", id)
        if (n != null) {
            val hidden = n.locked || private
            i.putExtra("title", if (n.locked) "A locked note" else if (private) "mi. Notes reminder" else displayTitle(n))
            if (!hidden) i.putExtra("text", previewLines(n, 1).firstOrNull().orEmpty())
            i.putExtra("at", n.reminder!!.at).putExtra("repeat", n.reminder.repeat.name)
        }
        return PendingIntent.getBroadcast(ctx, id.hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    internal fun notify(ctx: Context, i: Intent) {
        val id = i.getStringExtra("id") ?: return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Reminders", NotificationManager.IMPORTANCE_HIGH).apply { description = "Reminders you set on notes" })
        val open = PendingIntent.getActivity(ctx, id.hashCode(), Intent(ctx, MainActivity::class.java).setAction(OPEN_NOTE).setData(Uri.parse("minotes-note:$id")).putExtra("id", id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val text = i.getStringExtra("text").orEmpty()
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.sym_notifications)
            .setContentTitle(i.getStringExtra("title") ?: "mi. Notes")
            .apply { if (text.isNotBlank()) setContentText(text) }
            .setContentIntent(open).setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER).setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE) // the lock screen shows that there's one, not what it says
            .build()
        runCatching { nm.notify(id.hashCode(), n) } // (notifications turned off: nothing shows)
        // a repeating one: the next time is set now (nothing about the note changes)
        val repeat = runCatching { Repeat.valueOf(i.getStringExtra("repeat") ?: "") }.getOrNull() ?: return
        if (repeat == Repeat.NONE) return
        val next = nextTime(Reminder(i.getLongExtra("at", 0), repeat), System.currentTimeMillis() + 60_000) ?: return
        ctx.getSystemService(AlarmManager::class.java)?.let { set(ctx, it, next, PendingIntent.getBroadcast(ctx, id.hashCode(), Intent(i), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)) }
    }
}

/**
 * A reminder ringing (its notification), or the phone having restarted, mi. Notes updated or the clock or time zone
 * changed: every reminder is set again from the saved notes (read only; nothing is written).
 */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        if (i.action == "com.jlees.minotes.REMIND") { Reminders.notify(ctx, i); return }
        val done = goAsync()
        Thread {
            try {
                val store = JsonStore(File(ctx.filesDir, "data"))
                val notes = store.read("notes", ListSerializer(Note.serializer())).orEmpty()
                Reminders.schedule(ctx, notes, private = store.read("settings", com.jlees.minotes.data.Settings.serializer())?.appLock == true)
            } catch (_: Exception) {} finally { done.finish() }
        }.start()
    }
}
