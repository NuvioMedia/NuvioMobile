package com.nuvio.app.features.home

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HomeScrollPositionTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun earlierRowsKeepTheTopUntilTheUserScrolls() {
        val first = mutableStateOf(3)
        lateinit var state: LazyListState
        compose.setContent {
            state = rememberLazyListState()
            MaintainHomeScrollPosition(state, profileId = 1, showHeroSlot = false, firstCatalogKey = first.value.toString())
            LazyColumn(state = state, modifier = Modifier.height(240.dp).testTag("rows")) {
                items((first.value..30).toList(), key = { it }) {
                    Box(Modifier.fillMaxWidth().height(80.dp))
                }
            }
        }

        compose.runOnIdle { first.value = 2 }
        compose.runOnIdle { assertEquals(2, state.layoutInfo.visibleItemsInfo.first().key) }
        compose.onNodeWithTag("rows").performTouchInput { swipeUp() }
        val anchor = compose.runOnIdle {
            assertTrue(state.firstVisibleItemIndex > 0)
            state.layoutInfo.visibleItemsInfo.first().key
        }
        compose.runOnIdle { first.value = 1 }
        compose.runOnIdle { assertEquals(anchor, state.layoutInfo.visibleItemsInfo.first().key) }
    }
}
