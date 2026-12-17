// Settings › About: mi. Notes itself (its version and updates), then help (learning it, then reaching out, then the
// other mi. apps), then the fine print (privacy, source, credits).
package com.jlees.minotes.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import com.jlees.minotes.AppIconPreview
import com.jlees.minotes.BuildConfig
import com.jlees.minotes.R
import com.jlees.minotes.NotesViewModel
import com.jlees.minotes.Sheet
import com.jlees.minotes.ui.common.*
import com.jlees.minotes.logic.Feedback
import com.jlees.minotes.update.REPO

private const val SOURCE_URL = Feedback.REPO
private const val GUIDE_URL = "https://mi-app-hub.github.io/mi-notes/user"
private const val PRIVACY_URL = "https://mi-app-hub.github.io/mi-notes/privacy"

fun aboutSection(vm: NotesViewModel) = SettingsSection("about", "About", "info", "Updates, help, feedback, credits", listOf(
    SettingsHeading("mi. Notes"),
    SettingsRow("Check for Updates", "version update") {
        val u = vm.updater
        Item("restart_alt", "Check for Updates", when { u.checking -> "Checking…"; u.downloading -> "Downloading update…"; else -> "mi. Notes ${BuildConfig.VERSION_NAME}" },
            onClick = { vm.updater.checkNow() })
    },
    SettingsRow("What's New", "whats new release notes changes changelog version") {
        Item("star", "What's New", "What changed in mi. Notes ${BuildConfig.VERSION_NAME}", onClick = { vm.whatsNew.showAgain() })
    },
    SettingsHeading("Help & Feedback"),
    SettingsRow("Gesture Walkthrough", "help gestures intro tutorial tour guide") {
        Item("toolbar", "Gesture Walkthrough", "Try every swipe, step by step", onClick = { vm.sheet = Sheet.NONE; vm.updateSettings { copy(walkthroughSeen = false) } })
    },
    SettingsRow("User Guide", "help how to") { LinkItem("help", "User Guide", "Every gesture, tool and setting", GUIDE_URL) },
    // GitHub issue forms with the version filled in (mi-brand §10 Feedback); nothing is sent until it's submitted there
    SettingsRow("Report a Bug", "feedback issue bug report problem crash broken github") {
        LinkItem("bug_report", "Report a Bug", "Tell us what isn't working, on GitHub", Feedback.bugReport(BuildConfig.VERSION_NAME))
    },
    SettingsRow("Suggest a Feature", "feedback feature request idea suggestion github") {
        LinkItem("star", "Suggest a Feature", "Share an idea for mi. Notes, on GitHub", Feedback.featureRequest(BuildConfig.VERSION_NAME))
    },
    // the rest of the family (mi-brand: More mi. Apps), folded into one row: each opened if it's installed, else its website
    SettingsRow("More mi. Apps", "other more apps family mi " + MORE_APPS.joinToString(" ") { it.slug }) { MoreMiAppsItem() },
    SettingsHeading("Legal & Credits"),
    SettingsRow("Privacy Policy", "privacy data collection policy network") { LinkItem("shield", "Privacy Policy", "mi. Notes collects no personal data", PRIVACY_URL) },
    SettingsRow("Source Code", "github open source") { LinkItem("code", "Source Code", "github.com/$REPO", SOURCE_URL) },
    SettingsRow("Credits", "licenses open source attribution") { CreditsItem() },
))

/** Another mi. app: its slug (mi-<slug>: its name, package, repo and site all follow from it), its one line (the
 *  family table in the mi-brand skill) and its launcher icon. */
private class MiApp(val slug: String, val line: String, val icon: Int) {
    val name get() = "mi. " + slug.replaceFirstChar { it.uppercase() }
    val pkg get() = "com.jlees.mi$slug"
}

/** Every other mi. app. Each one's site and repo follow the family's pattern (mi-app-hub.github.io/mi-<app>). */
private val MORE_APPS = listOf(
    MiApp("browser", "A simple, private browser built around one Pill", R.drawable.ic_family_browser),
    MiApp("budget", "Your purchases, budgets and subscriptions, private on your phone", R.drawable.ic_family_budget),
    MiApp("edits", "A simple, private video and audio editor", R.drawable.ic_family_edits),
    MiApp("sports", "Live scores for the teams, players and leagues you follow", R.drawable.ic_family_sports),
    MiApp("weather", "Every detail of the weather where you are, all inside the app", R.drawable.ic_family_weather),
)

/**
 * The other mi. apps, tucked under one row: each with its own launcher icon (its glyph in its colour on the icon's
 * near-black circle), its name and one line. A tap opens it if it's installed (its package is in the manifest's
 * <queries>), else its website.
 */
@Composable
private fun MoreMiAppsItem() {
    val ctx = LocalContext.current
    val names = MORE_APPS.map { it.slug.replaceFirstChar(Char::uppercase) }
    ExpandItem("apps", "More mi. Apps", names.dropLast(1).joinToString(", ") + " and " + names.last(), null) { _ ->
        MORE_APPS.forEach { app ->
            OptionRow(app.name, selected = false, leading = { AppIconPreview(app.icon, Color(0xFF0D0D0F), 36.dp) }, detail = app.line) {
                val launch = ctx.packageManager.getLaunchIntentForPackage(app.pkg)
                if (launch != null) runCatching { ctx.startActivity(launch) } else ctx.openPage("https://mi-app-hub.github.io/mi-${app.slug}/")
            }
        }
    }
}

/** Opens [url] in the phone's browser (nothing happens if there's none). */
private fun android.content.Context.openPage(url: String) { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }

/** A row that opens a page in the phone's browser. */
@Composable
private fun LinkItem(icon: String, title: String, subtitle: String, url: String) {
    val ctx = LocalContext.current
    Item(icon, title, subtitle, onClick = { ctx.openPage(url) },
        trailing = { Sym("open_in_new", 20f, LocalUi.current.cs.onSurfaceVariant) })
}

@Composable
private fun CreditsItem() {
    val ui = LocalUi.current
    ExpandItem("info", "Credits", "Open-source projects mi. Notes is built with", null) { _ ->
        listOf(
            "Font" to "Google Sans Flex, SIL Open Font License",
            "Icons" to "Material Symbols, Apache License 2.0",
            "UI" to "Jetpack Compose & Material 3, Apache License 2.0",
            "Colors" to "MaterialKolor, MIT License",
            "Text Recognition" to "Google ML Kit, ML Kit Terms of Service",
        ).forEach { (what, who) ->
            Column(Modifier.fillMaxWidth().padding(start = 72.dp, end = 20.dp, top = 6.dp, bottom = 6.dp)) {
                Txt(what, 14f, ui.cs.onSurface, ui.semibold)
                Txt(who, 13f, ui.cs.onSurfaceVariant, ui.regular)
            }
        }
    }
}
