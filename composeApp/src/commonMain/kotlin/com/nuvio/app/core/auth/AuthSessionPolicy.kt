package com.nuvio.app.core.auth

/**
 * What to do when Supabase reports that there is no authenticated session.
 *
 * [SessionStatus.NotAuthenticated][io.github.jan.supabase.auth.status.SessionStatus.NotAuthenticated]
 * carries `isSignOut`: true only when the session was explicitly cleared
 * (sign-out, revoked refresh token, session missing on the server). A plain
 * `isSignOut = false` just means no session was loaded, which also happens
 * when the access token expired while the device was offline and the refresh
 * could not reach the server. That must not wipe local account data or log
 * the user out: the stored refresh token may still be perfectly valid.
 */
internal enum class LostSessionAction {
    /** Keep the cached authenticated state and try to recover the session. */
    KeepCachedSession,

    /** The session is really gone: wipe local account data and sign out. */
    ResetLocalData,

    /** No account session was ever stored: simply show the signed-out state. */
    ShowUnauthenticated,
}

internal fun lostSessionAction(
    isSignOut: Boolean,
    hadAccountSession: Boolean,
): LostSessionAction = when {
    !hadAccountSession -> LostSessionAction.ShowUnauthenticated
    isSignOut -> LostSessionAction.ResetLocalData
    else -> LostSessionAction.KeepCachedSession
}
