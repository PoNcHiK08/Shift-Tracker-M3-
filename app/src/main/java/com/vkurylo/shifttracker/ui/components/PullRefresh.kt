package com.vkurylo.shifttracker.ui.components

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** What pull-to-refresh does in this app (see RefreshController), provided by MainActivity. */
@Immutable
data class PullRefresh(
    /** Something to refresh (calendar import or cloud sync is on); otherwise pulling does nothing. */
    val available: Boolean,
    val refreshing: Boolean,
    val onRefresh: () -> Unit,
) {
    companion object {
        val None = PullRefresh(available = false, refreshing = false, onRefresh = {})
    }
}

val LocalPullRefresh = compositionLocalOf { PullRefresh.None }

const val PULL_REFRESH_TAG = "pullRefresh"

/**
 * [content] (a scrolling list) with Material 3 pull-to-refresh. The indicator comes down below [indicatorTop],
 * e.g. the top app bar the list scrolls under.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PullRefreshBox(
    indicatorTop: Dp,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val refresh = LocalPullRefresh.current
    val state = rememberPullToRefreshState()
    PullToRefreshBox(
        isRefreshing = refresh.refreshing,
        onRefresh = refresh.onRefresh,
        modifier = modifier.testTag(PULL_REFRESH_TAG),
        state = state,
        enabled = refresh.available,
        indicator = {
            PullToRefreshDefaults.LoadingIndicator(
                state = state,
                isRefreshing = refresh.refreshing,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = indicatorTop + 4.dp),
            )
        },
        content = content,
    )
}
