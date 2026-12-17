// Remind Me (the note menu): a time soon in one tap (later today, tomorrow morning, next week) or any date and time,
// repeating or not; or taking a reminder off. Asks for notifications the first time (Android 13 and later).
package com.jlees.minotes.remind

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import com.jlees.minotes.ui.common.Sym
import androidx.compose.ui.Alignment
import androidx.compose.foundation.shape.RoundedCornerShape
import com.jlees.minotes.ui.common.touchable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.jlees.minotes.NotesViewModel
import com.jlees.minotes.notes.Reminder
import com.jlees.minotes.notes.Repeat
import com.jlees.minotes.ui.common.DialogAction
import com.jlees.minotes.ui.common.DialogCard
import com.jlees.minotes.ui.common.LocalUi
import com.jlees.minotes.ui.common.Notices
import com.jlees.minotes.ui.common.Txt
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.TemporalAdjusters

/** A reminder's time as a person says it: "Today 6:00 PM", "Tomorrow 9:00 AM", "Mon, Dec 8, 9:00 AM". */
fun reminderLabel(ctx: android.content.Context, at: Long, now: Long = System.currentTimeMillis()): String {
    val zone = ZoneId.systemDefault()
    val day = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val time = DateFormat.getTimeFormat(ctx).format(java.util.Date(at))
    return when (day) {
        today -> "Today $time"
        today.plusDays(1) -> "Tomorrow $time"
        else -> android.text.format.DateUtils.formatDateTime(ctx, at, android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_WEEKDAY or
            android.text.format.DateUtils.FORMAT_ABBREV_ALL or (if (day.year != today.year) android.text.format.DateUtils.FORMAT_SHOW_YEAR else 0)) + ", $time"
    }
}

/**
 * Remind Me, as a mi. dialog: the reminder already set (with Remove), three times in one tap as the note menu's tiles,
 * or a date and a time from their own pickers (fields that open the calendar and the clock), and how it repeats as a
 * connected choice. Cancel, or Set Reminder.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReminderDialog(vm: NotesViewModel, id: String, close: () -> Unit) {
    val ui = LocalUi.current
    val ctx = LocalContext.current
    val n = vm.notes[id] ?: return close()
    val zone = ZoneId.systemDefault()
    val now = java.time.LocalDateTime.now()
    val today = LocalDate.now()
    val existing = n.reminder?.let { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDateTime() }?.takeIf { it.isAfter(now) }
    var repeat by remember { mutableStateOf(n.reminder?.repeat ?: Repeat.NONE) }
    var day by remember { mutableStateOf(existing?.toLocalDate() ?: if (now.hour >= 20) today.plusDays(1) else today) }
    val time = rememberTimePickerState(existing?.hour ?: (if (now.hour in 8..19) now.hour + 1 else 9), existing?.minute ?: 0, DateFormat.is24HourFormat(ctx))
    var calendar by remember { mutableStateOf(false) }
    var clock by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) Notices.show("Notifications are off for mi. Notes, so reminders can't show", long = true)
    }
    fun set(at: java.time.LocalDateTime) {
        if (at.isBefore(now) && repeat == Repeat.NONE) return Notices.show("That time has passed")
        val ms = at.atZone(zone).toInstant().toEpochMilli()
        vm.notes.setReminder(id, Reminder(ms, repeat))
        close()
        // when it rings next: a repeat's first time from a time that's passed is its next one
        val next = com.jlees.minotes.notes.nextTime(Reminder(ms, repeat), System.currentTimeMillis()) ?: ms
        Notices.show("Reminder set for ${reminderLabel(ctx, next)}", done = true)
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    val timeName = java.time.format.DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT)
    val dayName = when (day) {
        today -> "Today"; today.plusDays(1) -> "Tomorrow"
        else -> day.format(java.time.format.DateTimeFormatter.ofPattern(if (day.year == today.year) "EEE, MMM d" else "MMM d, yyyy"))
    }

    DialogCard("Remind Me", actions = {
        DialogAction("Cancel") { close() }
        DialogAction(if (n.reminder != null) "Save" else "Set Reminder") { set(day.atTime(time.hour, time.minute)) }
    }) {
        // the one set now, with Remove
        n.reminder?.let { r ->
            androidx.compose.foundation.layout.Row(
                Modifier.fillMaxWidth().padding(bottom = 16.dp).clip(RoundedCornerShape(16.dp)).background(ui.cs.primaryContainer).padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Sym("notifications", 20f, ui.cs.onPrimaryContainer, Modifier.padding(end = 12.dp))
                androidx.compose.foundation.layout.Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                    Txt(com.jlees.minotes.notes.nextTime(r, System.currentTimeMillis())?.let { reminderLabel(ctx, it) } ?: "Rang ${reminderLabel(ctx, r.at)}", 15f, ui.cs.onPrimaryContainer, ui.semibold, maxLines = 2)
                    Txt(r.repeat.label, 12f, ui.cs.onPrimaryContainer.copy(alpha = 0.75f), ui.regular, maxLines = 1, pan = false)
                }
                androidx.compose.material3.TextButton(onClick = { vm.notes.setReminder(id, null); close(); Notices.current = com.jlees.minotes.ui.common.Undo("Reminder removed") { vm.notes.setReminder(id, r) } }) {
                    Txt("Remove", 14f, ui.cs.error, ui.bold)
                }
            }
        }
        // in one tap: a row each, its time at the end
        if (now.hour < 17) QuickRow("schedule", "Tonight", LocalTime.of(18, 0).format(timeName)) { set(today.atTime(18, 0)) }
        QuickRow("schedule", "Tomorrow", LocalTime.of(9, 0).format(timeName)) { set(today.plusDays(1).atTime(9, 0)) }
        QuickRow("calendar_today", "Next Week", "Mon " + LocalTime.of(9, 0).format(timeName)) { set(today.with(TemporalAdjusters.next(DayOfWeek.MONDAY)).atTime(9, 0)) }
        Txt("Or Choose", 13f, ui.cs.primary, ui.bold, Modifier.padding(start = 4.dp, top = 18.dp, bottom = 8.dp))
        // fields, a row each: what it is, then its value; each opens its own picker
        androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PickerField("calendar_today", "Date", dayName) { calendar = true }
            // a time that's passed already shows it before Set says so (a repeat carries it on to its next time instead)
            val passed = repeat == Repeat.NONE && day.atTime(time.hour, time.minute).isBefore(now)
            PickerField("schedule", "Time", LocalTime.of(time.hour, time.minute).format(timeName).let { if (passed) "Passed · $it" else it }, problem = passed) { clock = true }
            var repeats by remember { mutableStateOf(false) }
            androidx.compose.foundation.layout.Box {
                PickerField("repeat", "Repeat", repeat.label) { repeats = true }
                androidx.compose.material3.DropdownMenu(repeats, { repeats = false }, containerColor = ui.cs.surfaceContainer) {
                    Repeat.entries.forEach { r ->
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Txt(r.label, 15f, ui.cs.onSurface, ui.semibold) },
                            trailingIcon = if (r == repeat) { { Sym("check", 20f, ui.cs.primary) } } else null,
                            onClick = { repeat = r; repeats = false },
                        )
                    }
                }
            }
        }
        if (!Reminders.exact(ctx) && Build.VERSION.SDK_INT >= 31) androidx.compose.foundation.layout.Row(
            Modifier.fillMaxWidth().padding(top = 16.dp).clip(RoundedCornerShape(12.dp))
                .touchable { runCatching { ctx.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${ctx.packageName}"))) } }
                .padding(vertical = 8.dp, horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Sym("info", 18f, ui.cs.onSurfaceVariant, Modifier.padding(end = 10.dp))
            Txt("Reminders can ring a few minutes late. Tap to let them ring on the minute", 13f, ui.cs.onSurfaceVariant, ui.regular, lineHeight = 18f)
        }
    }

    // the calendar and the clock, each in its own full dialog over this one
    if (calendar) {
        val utc = { d: LocalDate -> d.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() }
        val picked = rememberDatePickerState(initialSelectedDateMillis = utc(day), selectableDates = object : androidx.compose.material3.SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis >= utc(today)
        })
        androidx.compose.material3.DatePickerDialog(
            onDismissRequest = { calendar = false },
            confirmButton = { DialogAction("Done") { picked.selectedDateMillis?.let { day = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }; calendar = false } },
            dismissButton = { DialogAction("Cancel") { calendar = false } },
            colors = DatePickerDefaults.colors(containerColor = ui.cs.surfaceContainerHigh),
        ) { DatePicker(picked, showModeToggle = false, colors = DatePickerDefaults.colors(containerColor = ui.cs.surfaceContainerHigh)) }
    }
    if (clock) {
        val was = remember { time.hour to time.minute }
        androidx.compose.material3.TimePickerDialog(
            onDismissRequest = { time.hour = was.first; time.minute = was.second; clock = false },
            confirmButton = { DialogAction("Done") { clock = false } },
            dismissButton = { DialogAction("Cancel") { time.hour = was.first; time.minute = was.second; clock = false } },
            title = { Txt("Time", 14f, ui.cs.onSurfaceVariant, ui.semibold, Modifier.padding(bottom = 16.dp)) },
            containerColor = ui.cs.surfaceContainerHigh,
        ) { androidx.compose.material3.TimePicker(time) }
    }
}

/** A time in one tap: a choice-list row, its time at the end. */
@Composable
private fun QuickRow(icon: String, label: String, detail: String, onClick: () -> Unit) {
    val ui = LocalUi.current
    androidx.compose.foundation.layout.Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).touchable(onClick = onClick).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Sym(icon, 22f, ui.cs.onSurfaceVariant, Modifier.padding(end = 16.dp))
        Txt(label, 15f, ui.cs.onSurface, ui.semibold, Modifier.weight(1f), maxLines = 1, pan = false)
        Txt(detail, 14f, ui.cs.onSurfaceVariant, ui.regular, Modifier.padding(start = 8.dp), maxLines = 1, pan = false)
    }
}

/** A picker that looks like a field (mi-brand), a whole row: what it is, its value at the end, opening its own picker. */
@Composable
private fun PickerField(icon: String, label: String, value: String, problem: Boolean = false, onClick: () -> Unit) {
    val ui = LocalUi.current
    androidx.compose.foundation.layout.Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(16.dp)).background(ui.cs.surfaceContainerHighest)
            .touchable(onClick = onClick).padding(start = 16.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Sym(icon, 20f, ui.cs.onSurfaceVariant, Modifier.padding(end = 12.dp))
        Txt(label, 15f, ui.cs.onSurface, ui.semibold, Modifier.padding(end = 8.dp), maxLines = 1, pan = false)
        Txt(value, 15f, if (problem) ui.cs.error else ui.cs.onSurfaceVariant, ui.regular, Modifier.weight(1f), maxLines = 1, align = androidx.compose.ui.text.style.TextAlign.End, pan = false)
        Sym("chevron_right", 20f, ui.cs.onSurfaceVariant, Modifier.padding(start = 4.dp))
    }
}
