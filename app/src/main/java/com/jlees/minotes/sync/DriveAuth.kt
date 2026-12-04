// Google sign-in for sync, through Google Play services' authorization (the way Google asks Android apps to reach Drive).
// Only two things are asked for: mi.'s own hidden folder in your Drive ("drive.appdata": nothing else in your Drive), and
// your email address, to show which account it's syncing with. The first time, Google shows its own account picker and consent screen; after
// that a token comes back silently until access is removed in the Google account's settings.
package com.jlees.minotes.sync

import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

const val DRIVE_SCOPE = "https://www.googleapis.com/auth/drive.appdata"

object DriveAuth {
    private fun request() = AuthorizationRequest.builder()
        .setRequestedScopes(listOf(Scope(DRIVE_SCOPE), Scope("email")))
        .build()

    /** Asks for access: done at once if it was given before, else [AuthorizationResult.hasResolution] and Google's screen is to show. */
    suspend fun authorize(ctx: Context): AuthorizationResult = Identity.getAuthorizationClient(ctx).authorize(request()).await()

    /** The result of Google's screen, shown for [authorize]'s resolution. */
    fun fromIntent(ctx: Context, data: Intent?): AuthorizationResult = Identity.getAuthorizationClient(ctx).getAuthorizationResultFromIntent(data)

    /** A token without showing anything, or null when access has to be asked for again (it was removed, or never given). */
    suspend fun token(ctx: Context): String? = runCatching { authorize(ctx) }.getOrNull()?.takeIf { !it.hasResolution() }?.accessToken

    /** Forgets [token] (Google said it expired), so the next [token] call gets a fresh one. */
    suspend fun clear(ctx: Context, token: String) {
        runCatching { Identity.getAuthorizationClient(ctx).clearToken(com.google.android.gms.auth.api.identity.ClearTokenRequest.builder().setToken(token).build()).await() }
    }

    /** The signed-in account's email, when Google shares it. */
    @Suppress("DEPRECATION")
    fun email(r: AuthorizationResult): String = runCatching { r.toGoogleSignInAccount()?.email }.getOrNull().orEmpty()
}

/** A Play services task as a suspend call. */
suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { c ->
    addOnSuccessListener { c.resume(it) }
    addOnFailureListener { c.resumeWithException(it) }
    addOnCanceledListener { c.cancel() }
}
