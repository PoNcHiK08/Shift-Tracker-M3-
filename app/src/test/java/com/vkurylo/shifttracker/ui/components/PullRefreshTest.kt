package com.vkurylo.shifttracker.ui.components

import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.vkurylo.shifttracker.ui.theme.ShiftTrackerTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Pulling the Calendar or Summary list down refreshes, but only when calendar import or cloud sync is on. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35])
class PullRefreshTest {
    @get:Rule val composeRule = createComposeRule()

    private var refreshes = 0

    private fun show(available: Boolean) = composeRule.setContent {
        ShiftTrackerTheme {
            CompositionLocalProvider(LocalPullRefresh provides PullRefresh(available, refreshing = false, onRefresh = { refreshes++ })) {
                PullRefreshBox(indicatorTop = 0.dp, modifier = Modifier.fillMaxSize()) {
                    LazyColumn(Modifier.fillMaxSize()) { items(30) { Text("Row $it") } }
                }
            }
        }
    }

    @Test
    fun pullingDownRefreshes() {
        show(available = true)
        composeRule.onNodeWithTag(PULL_REFRESH_TAG).performTouchInput { swipeDown(startY = top + 10f, endY = bottom, durationMillis = 400) }
        composeRule.waitForIdle()
        assertEquals(1, refreshes)
    }

    @Test
    fun withNothingToRefreshPullingDoesNothing() {
        show(available = false)
        composeRule.onNodeWithTag(PULL_REFRESH_TAG).performTouchInput { swipeDown(startY = top + 10f, endY = bottom, durationMillis = 400) }
        composeRule.waitForIdle()
        assertEquals(0, refreshes)
    }
}
