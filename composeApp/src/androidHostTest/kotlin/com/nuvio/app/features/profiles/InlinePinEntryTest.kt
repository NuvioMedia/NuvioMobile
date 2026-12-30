package com.nuvio.app.features.profiles

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.nuvio.app.core.ui.NuvioTheme
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class InlinePinEntryTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun showsWhyThePinCouldNotBeChecked() =
        assertError(PinVerifyResult(message = "Connect once first"), "Connect once first")

    @Test
    fun reportsAWrongPin() = assertError(PinVerifyResult(), "Incorrect PIN")

    @Test
    fun reportsALockout() = assertError(PinVerifyResult(retryAfterSeconds = 30), "Locked. Try again in 30s")

    private fun assertError(result: PinVerifyResult, expected: String) {
        compose.setContent {
            NuvioTheme {
                InlinePinEntry(profileName = "Kids", onVerified = {}, onCancel = {}, verifyPin = { result })
            }
        }
        repeat(4) { compose.onNodeWithText("1").performClick() }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(expected).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
