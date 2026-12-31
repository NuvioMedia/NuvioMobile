package com.nuvio.app.features.player

import android.app.Application
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@Suppress("DEPRECATION")
class PlayerSystemBarsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun playbackHidesNavigationAgainWhenFocusReturns() {
        val playerVisible = mutableStateOf(true)
        compose.setContent {
            if (playerVisible.value) HidePlayerSystemBars()
        }
        val window = compose.activity.window
        val decor = window.decorView

        compose.runOnIdle {
            assertTrue(decor.navigationIsHidden())
            decor.dispatchWindowFocus(false)
            WindowCompat.getInsetsController(window, decor).show(WindowInsetsCompat.Type.systemBars())
            assertFalse(decor.navigationIsHidden())

            decor.dispatchWindowFocus(true)
            assertTrue(decor.navigationIsHidden())
            playerVisible.value = false
        }
        compose.runOnIdle {
            assertFalse(decor.navigationIsHidden())
            decor.dispatchWindowFocus(true)
            assertFalse(decor.navigationIsHidden())
        }
    }

    private fun View.navigationIsHidden(): Boolean =
        systemUiVisibility and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION != 0

    private fun View.dispatchWindowFocus(focused: Boolean) {
        ReflectionHelpers.callInstanceMethod<Unit>(
            viewTreeObserver,
            "dispatchOnWindowFocusChange",
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, focused),
        )
    }
}
