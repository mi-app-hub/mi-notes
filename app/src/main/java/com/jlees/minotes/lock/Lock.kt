// Security: App Lock (opening mi. Notes asks for a fingerprint, face or the phone's own screen lock) and locked notes
// (opening one, or its menu, asks the same; a locked note's text is hidden on its card, left out of search, and never
// synced: it stays on this phone). mi. Notes keeps no PIN or password of its own: Android checks, through its own prompt.
package com.jlees.minotes.lock

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material3.FilledTonalButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.jlees.minotes.NotesViewModel
import com.jlees.minotes.ui.common.LocalUi
import com.jlees.minotes.ui.common.Sym
import com.jlees.minotes.ui.common.Txt

object Lock {
    private const val WAYS = BIOMETRIC_WEAK or DEVICE_CREDENTIAL

    /** Whether the phone has a screen lock (or a fingerprint or face) to check with. */
    fun available(ctx: Context) = BiometricManager.from(ctx).canAuthenticate(WAYS) == BiometricManager.BIOMETRIC_SUCCESS

    /** Android's prompt, saying [why]; [onOk] once it's you. Closing it does nothing; anything else that stops it is said. */
    fun ask(activity: FragmentActivity, why: String, onOk: () -> Unit) {
        val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onOk()
            override fun onAuthenticationError(code: Int, message: CharSequence) {
                // (closed, or Cancel: nothing to say; "Too many attempts" and the like, Android's own words)
                if (code != BiometricPrompt.ERROR_USER_CANCELED && code != BiometricPrompt.ERROR_NEGATIVE_BUTTON && code != BiometricPrompt.ERROR_CANCELED)
                    com.jlees.minotes.ui.common.Notices.show(message.toString(), long = true)
            }
        })
        runCatching {
            prompt.authenticate(BiometricPrompt.PromptInfo.Builder().setTitle("mi. Notes").setSubtitle(why).setAllowedAuthenticators(WAYS).build())
        }
    }
}

/** What covers mi. Notes while it's locked: its name, and a button to unlock (the prompt also opens by itself). */
@Composable
fun LockScreen(vm: NotesViewModel) {
    if (!vm.appLocked) return
    val ui = LocalUi.current
    LaunchedEffect(Unit) { vm.unlockApp() }
    Column(
        Modifier.fillMaxSize().background(ui.cs.surface).pointerInput(Unit) { detectTapGestures { } }.padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Sym("lock", 48f, ui.cs.onSurfaceVariant)
        Txt("mi. Notes is locked", 20f, ui.cs.onSurface, ui.bold)
        FilledTonalButton(onClick = { vm.unlockApp() }) { Txt("Unlock", 15f, ui.cs.onSecondaryContainer, ui.semibold) }
    }
}
