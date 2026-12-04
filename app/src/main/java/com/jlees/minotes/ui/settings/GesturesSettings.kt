// Settings › Gestures: what the Pill's and the list's swipes do.
package com.jlees.minotes.ui.settings

import com.jlees.minotes.NotesViewModel

fun gesturesSection(vm: NotesViewModel) = SettingsSection("gestures", "Gestures", "vibration", "How gestures work throughout mi. Notes", listOfNotNull(
    SettingsHeading("Home Pill"),
    SettingsRow("Long Press to Search", "pill hold long press search find") {
        SwitchItem("search", "Long Press to Search", "Hold the Pill to search your notes", vm.settings.longPressSearch) { vm.updateSettings { copy(longPressSearch = it) } }
    },
    SettingsHeading("Note List"),
    SettingsRow("Swipe Rows", "swipe row delete pin list") {
        SwitchItem("swap_vert", "Swipe Rows", "In the list, swipe a note left to delete it or right to pin it", vm.settings.swipeRows) { vm.updateSettings { copy(swipeRows = it) } }
    },
    // only while Google Drive sync is on: there's nothing to refresh otherwise
    if (!vm.settings.driveSync) null else SettingsRow("Pull to Refresh", "pull down refresh sync google drive reload") {
        SwitchItem("sync", "Pull to Refresh", "Pull down at the top of your notes to sync with Google Drive", vm.settings.pullToRefresh) { vm.updateSettings { copy(pullToRefresh = it) } }
    },
))
