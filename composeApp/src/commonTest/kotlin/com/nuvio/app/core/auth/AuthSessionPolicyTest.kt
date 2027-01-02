package com.nuvio.app.core.auth

import kotlin.test.Test
import kotlin.test.assertEquals

class AuthSessionPolicyTest {
    @Test
    fun keepsCachedSessionWhenSessionIsMissingWithoutSignOut() {
        // Access token expired while offline: no session loaded, but the
        // stored refresh token may still be valid, so do not wipe or log out.
        assertEquals(
            LostSessionAction.KeepCachedSession,
            lostSessionAction(isSignOut = false, hadAccountSession = true),
        )
    }

    @Test
    fun resetsLocalDataOnExplicitSignOut() {
        assertEquals(
            LostSessionAction.ResetLocalData,
            lostSessionAction(isSignOut = true, hadAccountSession = true),
        )
    }

    @Test
    fun showsUnauthenticatedWhenNoAccountSessionExisted() {
        assertEquals(
            LostSessionAction.ShowUnauthenticated,
            lostSessionAction(isSignOut = false, hadAccountSession = false),
        )
        assertEquals(
            LostSessionAction.ShowUnauthenticated,
            lostSessionAction(isSignOut = true, hadAccountSession = false),
        )
    }
}
