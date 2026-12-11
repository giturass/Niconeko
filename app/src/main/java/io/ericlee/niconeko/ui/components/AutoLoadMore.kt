package io.ericlee.niconeko.ui.components

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

@Composable
fun AutoLoadMoreEffect(
    gridState: LazyGridState,
    hasMore: Boolean,
    loading: Boolean,
    loadingMore: Boolean,
    hasError: Boolean,
    itemCount: Int,
    onLoadMore: () -> Unit,
    bufferItems: Int = 4,
) {
    val currentLoadMore by rememberUpdatedState(onLoadMore)
    val shouldLoadMore by remember(gridState, hasMore, loading, loadingMore, hasError, itemCount, bufferItems) {
        derivedStateOf {
            if (!hasMore || loading || loadingMore || hasError || itemCount <= 0) return@derivedStateOf false
            val layout = gridState.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: return@derivedStateOf false
            val total = layout.totalItemsCount
            total > 0 && lastVisible >= (total - 1 - bufferItems).coerceAtLeast(0)
        }
    }
    LaunchedEffect(shouldLoadMore, itemCount) {
        if (shouldLoadMore) currentLoadMore()
    }
}

@Composable
fun AutoLoadMoreEffect(
    listState: LazyListState,
    hasMore: Boolean,
    loading: Boolean,
    loadingMore: Boolean,
    hasError: Boolean,
    itemCount: Int,
    onLoadMore: () -> Unit,
    bufferItems: Int = 4,
) {
    val currentLoadMore by rememberUpdatedState(onLoadMore)
    val shouldLoadMore by remember(listState, hasMore, loading, loadingMore, hasError, itemCount, bufferItems) {
        derivedStateOf {
            if (!hasMore || loading || loadingMore || hasError || itemCount <= 0) return@derivedStateOf false
            val layout = listState.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: return@derivedStateOf false
            val total = layout.totalItemsCount
            total > 0 && lastVisible >= (total - 1 - bufferItems).coerceAtLeast(0)
        }
    }
    LaunchedEffect(shouldLoadMore, itemCount) {
        if (shouldLoadMore) currentLoadMore()
    }
}
