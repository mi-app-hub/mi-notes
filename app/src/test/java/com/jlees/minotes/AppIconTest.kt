package com.jlees.minotes

import android.app.Application
import android.content.ComponentName
import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
import android.content.pm.ShortcutManager
import androidx.test.core.app.ApplicationProvider
import com.jlees.minotes.data.AppIconStyle
import com.jlees.minotes.data.Settings
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Look & Feel › App Icon: exactly one launcher entry on, and the New Note shortcut following it. */
@RunWith(RobolectricTestRunner::class)
class AppIconTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val dark = ComponentName(app, "com.jlees.minotes.AppIconDark")
    private val light = ComponentName(app, "com.jlees.minotes.AppIconLight")
    private fun state(c: ComponentName) = app.packageManager.getComponentEnabledSetting(c)
    private fun shortcutEntry() = app.getSystemService(ShortcutManager::class.java).dynamicShortcuts.single { it.id == "new_note" }.activity

    @Test fun pickingALookTurnsItsEntryOnAndTheOtherOffAndMovesTheShortcut() {
        app.addNewNoteShortcut()
        assertEquals(dark, shortcutEntry()) // the manifest's default
        applyAppIcon(app, AppIconStyle.LIGHT)
        assertEquals(COMPONENT_ENABLED_STATE_ENABLED, state(light))
        assertEquals(COMPONENT_ENABLED_STATE_DISABLED, state(dark))
        assertEquals(light, shortcutEntry())
        applyAppIcon(app, AppIconStyle.DARK)
        assertEquals(COMPONENT_ENABLED_STATE_ENABLED, state(dark))
        assertEquals(COMPONENT_ENABLED_STATE_DISABLED, state(light))
        assertEquals(dark, shortcutEntry())
    }

    @Test fun theLookIsSavedByAStableName() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        assert(json.encodeToString(Settings.serializer(), Settings(appIcon = AppIconStyle.LIGHT)).contains("\"appIcon\":\"light\""))
        assertEquals(AppIconStyle.DARK, json.decodeFromString(Settings.serializer(), "{}").appIcon) // older settings: Dark
    }
}
