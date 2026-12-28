package com.aidj.app

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*

internal data class LibNavEntry(
    val cat: LibCategory = LibCategory.HOME,
    val drill: LibDrillDown? = null
)

internal object UiSessionState {
    val libCategoryState = mutableStateOf(LibCategory.HOME)
    val libDrillState = mutableStateOf<LibDrillDown?>(null)
    var libReturnToSearch by mutableStateOf(false)
    val libSortByState = mutableStateOf(TrackSort.TITLE)
    val libSortAscState = mutableStateOf(true)

    val libBackStack = ArrayDeque<LibNavEntry>()
    var libReturnScreen by mutableStateOf<ActiveScreen?>(null)
    var libReturnDrill by mutableStateOf<LibDrillDown?>(null)
    var libSavedBeforeReturn by mutableStateOf<LibNavEntry?>(null)

    fun pushLibNav(cat: LibCategory, drill: LibDrillDown?) {
        val entry = LibNavEntry(cat, drill)
        if (libBackStack.lastOrNull() == entry) return
        libBackStack.addLast(entry)
        while (libBackStack.size > 24) libBackStack.removeFirst()
    }

    fun clearLibReturn() {
        libReturnScreen = null
        libReturnDrill = null
        libSavedBeforeReturn = null
        libReturnToSearch = false
    }

    val searchQueryState = mutableStateOf("")
    val searchFilterState = mutableStateOf<String?>(null)

    var eqPage by mutableIntStateOf(0)
    var eqSelectedBandId by mutableLongStateOf(-1L)

    val settingsSectionState = mutableStateOf<SettingsSection?>(null)
    val settingsBackStack = ArrayDeque<SettingsSection?>()
    var settingsReturnScreen by mutableStateOf<ActiveScreen?>(null)
    var settingsReturnSection by mutableStateOf<SettingsSection?>(null)

    fun pushSettingsNav(sec: SettingsSection?) {
        if (settingsBackStack.lastOrNull() == sec) return
        settingsBackStack.addLast(sec)
        while (settingsBackStack.size > 12) settingsBackStack.removeFirst()
    }

    fun clearSettingsReturn() {
        settingsReturnScreen = null
        settingsReturnSection = null
    }

    val listScrolls = object : LinkedHashMap<String, Pair<Int, Int>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Int, Int>>?): Boolean = size > 40
    }
    val colScrolls = object : LinkedHashMap<String, Int>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?): Boolean = size > 24
    }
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
