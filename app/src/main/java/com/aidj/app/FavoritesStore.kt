package com.aidj.app

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

object FavoritesStore {
    private val _ids = MutableStateFlow<Set<Long>>(emptySet())
    val ids = _ids.asStateFlow()
    private var prefs: SharedPreferences? = null

    fun init(ctx: Context) {
        if (prefs != null) return
        val p = ctx.applicationContext.getSharedPreferences("ai_dj_favs", Context.MODE_PRIVATE)
        prefs = p
        val raw = p.getString("fav_ids", "[]") ?: "[]"
        val set = LinkedHashSet<Long>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val id = arr.optLong(i, 0L)
                if (id != 0L) set.add(id)
            }
        }
        _ids.value = set
    }

    fun isFavorite(trackId: Long): Boolean = trackId in _ids.value

    fun toggle(trackId: Long): Boolean {
        if (trackId == 0L) return false
        val cur = _ids.value
        val next = if (trackId in cur) cur - trackId else cur + trackId
        _ids.value = next
        val arr = JSONArray().apply { next.forEach { put(it) } }
        prefs?.edit()?.putString("fav_ids", arr.toString())?.apply()
        return trackId in next
    }

    fun replaceOrMerge(newIds: Set<Long>, replace: Boolean) {
        val next = if (replace) newIds.filterTo(LinkedHashSet()) { it != 0L }
        else LinkedHashSet(_ids.value).apply { addAll(newIds.filter { it != 0L }) }
        _ids.value = next
        val arr = JSONArray().apply { next.forEach { put(it) } }
        prefs?.edit()?.putString("fav_ids", arr.toString())?.apply()
    }
}
