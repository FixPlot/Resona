package com.aidj.app

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*

internal object UiSessionState {
    val libCategoryState = mutableStateOf(LibCategory.TRACKS)
    val libDrillState = mutableStateOf<LibDrillDown?>(null)
    var libReturnToSearch by mutableStateOf(false)
    val libSortByState = mutableStateOf(TrackSort.TITLE)
    val libSortAscState = mutableStateOf(true)

    val searchQueryState = mutableStateOf("")
    val searchFilterState = mutableStateOf<String?>(null)

    var eqPage by mutableIntStateOf(0)
    var eqSelectedBandId by mutableLongStateOf(-1L)

    val settingsSectionState = mutableStateOf<SettingsSection?>(null)

    val listScrolls = HashMap<String, Pair<Int, Int>>()
    val colScrolls = HashMap<String, Int>()
}

@Composable
internal fun rememberSessionLazyListState(key: String): LazyListState {
    val saved = UiSessionState.listScrolls[key]
    val state = remember(key) { LazyListState(saved?.first ?: 0, saved?.second ?: 0) }
    DisposableEffect(key, state) {
        onDispose {
            UiSessionState.listScrolls[key] = state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset
        }
    }
    return state
}

@Composable
internal fun rememberSessionScrollState(key: String): ScrollState {
    val saved = UiSessionState.colScrolls[key] ?: 0
    val state = remember(key) { ScrollState(saved) }
    DisposableEffect(key, state) {
        onDispose { UiSessionState.colScrolls[key] = state.value }
    }
    return state
}
