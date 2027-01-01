package com.nuvio.app.features.player

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.IntSize
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlayerOrientationTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun leavingThePlayerUnlocksTheOrientation() = assertUnlocksAfterThePlayer()

    /** Android keeps the requested orientation when it kills the app, and the recreated activity starts with it. */
    @Test
    fun leavingThePlayerUnlocksALockFromBeforeTheAppWasKilled() {
        compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

        assertUnlocksAfterThePlayer()
    }

    @Test
    fun portraitShortsFollowTheVideoAcrossEpisodeChanges() {
        val visible = mutableStateOf(true)
        val size = mutableStateOf(IntSize.Zero)
        val activity = compose.activity
        compose.setContent {
            if (visible.value) {
                LockPlayerToLandscape()
                FollowVideoOrientation(activity, size.value)
            }
        }

        compose.runOnIdle {
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, activity.requestedOrientation)
            size.value = IntSize(1080, 1920)
        }
        compose.runOnIdle {
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT, activity.requestedOrientation)
            size.value = IntSize.Zero
        }
        compose.runOnIdle {
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT, activity.requestedOrientation)
            size.value = IntSize(1920, 1080)
        }
        compose.runOnIdle {
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, activity.requestedOrientation)
            size.value = IntSize(720, 1280)
        }
        compose.runOnIdle {
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT, activity.requestedOrientation)
            visible.value = false
        }
        compose.runOnIdle {
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, activity.requestedOrientation)
        }
    }

    private fun assertUnlocksAfterThePlayer() {
        val playerVisible = mutableStateOf(true)
        compose.setContent {
            if (playerVisible.value) LockPlayerToLandscape()
        }

        compose.runOnIdle {
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, compose.activity.requestedOrientation)
            playerVisible.value = false
        }
        compose.runOnIdle {
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, compose.activity.requestedOrientation)
        }
    }
}
