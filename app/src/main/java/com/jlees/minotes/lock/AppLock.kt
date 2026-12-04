// When App Lock asks again, and which locked notes are open without asking: the time mi. Notes was away, measured
// against Lock After. A screen mi. Notes opened itself (a picker, the camera, Android's PIN screen) gets a few minutes
// more, so coming back from it doesn't lock the app behind you; a see-through one (the share sheet) never stops the
// app, so it gets none.
package com.jlees.minotes.lock

/** How long a screen mi. Notes opened itself can keep it away before App Lock asks again (Lock After's own time on top). */
const val LOCK_GRACE_MS = 5 * 60_000L

/** Whether coming back now asks again: away [lockAfterMinutes] or longer (plus the grace when [onPurpose]). 0 [leftAt]: never left. */
fun lockAgain(leftAt: Long, now: Long, lockAfterMinutes: Int, onPurpose: Boolean): Boolean =
    leftAt != 0L && now - leftAt >= lockAfterMinutes * 60_000L + (if (onPurpose) LOCK_GRACE_MS else 0L)

class AppLock {
    /** Locked notes opened since mi. Notes was last away for Lock After: they open without asking again till then. */
    private val unlocked = HashSet<String>()
    private var leftAt = 0L
    private var awayOnPurpose = false
    private var stopped = false

    fun isUnlocked(id: String) = id in unlocked
    fun unlock(id: String) { unlocked += id }

    /** mi. Notes is opening another screen itself. */
    fun leavingOnPurpose() { awayOnPurpose = true; stopped = false }
    /** mi. Notes stopped (gone from view). */
    fun left(now: Long) { leftAt = now; stopped = true }
    /** Resumed without having stopped: the screen it opened was see-through (the share sheet), so no grace is owed. */
    fun resumed() { if (!stopped) awayOnPurpose = false }
    /** Back in view: true when it locks again now (and the locked notes opened before close up again). */
    fun returned(now: Long, lockAfterMinutes: Int): Boolean {
        val again = lockAgain(leftAt, now, lockAfterMinutes, awayOnPurpose)
        awayOnPurpose = false; stopped = false
        if (again) unlocked.clear()
        return again
    }
}
