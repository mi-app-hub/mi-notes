// Settings › Security: App Lock (opening mi. Notes asks for a fingerprint, face or the phone's screen lock) and how long
// it can be away before it asks again. Locking a single note is in its menu (lock/).
package com.jlees.minotes.ui.settings

import com.jlees.minotes.NotesViewModel

fun securitySection(vm: NotesViewModel) = SettingsSection("security", "Security", "lock", "How notes are kept private", listOfNotNull(
    SettingsRow("App Lock", "lock fingerprint face pin password biometric secure private") {
        SwitchItem("lock", "App Lock", "Unlock mi. Notes with your fingerprint, face or screen lock", vm.settings.appLock) { vm.setAppLock(it) }
    },
    SettingsRow("Lock After", "lock after timeout minutes away") {
        ChoiceItem("schedule", "Lock After", "How long mi. Notes can be away before it asks again, for App Lock and locked notes", vm.settings.lockAfter) { v -> vm.updateSettings { copy(lockAfter = v) } }
    },
))
