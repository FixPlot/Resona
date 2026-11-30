package com.aidj.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

internal enum class TrackSort {
    TITLE, ARTIST, BPM, ENERGY, DURATION;
    fun label(s: Strings): String = when (this) {
        TITLE -> s.sortTitle; ARTIST -> s.sortArtist; BPM -> "BPM"; ENERGY -> s.sortEnergy; DURATION -> s.sortDuration
    }
}

internal enum class LibCategory(val ru: String, val en: String) {
    TRACKS("Треки", "Tracks"), PLAYLISTS("Плейлисты", "Playlists"),
    ARTISTS("Артисты", "Artists"), ALBUMS("Альбомы", "Albums"),
    FOLDERS("Папки", "Folders"), FAVORITES("Избранное", "Favorites")
}

internal sealed class LibDrillDown {
    data class PlaylistView(val id: String) : LibDrillDown()
    data class ArtistView(val name: String) : LibDrillDown()
    data class AlbumView(val title: String, val artist: String) : LibDrillDown()
    data class FolderView(val path: String) : LibDrillDown()
}

private data class GroupCardInfo(val key: String, val title: String, val subtitle: String, val tracks: List<Track>)

@Composable
fun TrackThumb(track: Track, accent: Color, size: Dp = 44.dp) {
    val ctx = LocalContext.current
    var bmp by remember(track.id) { mutableStateOf(ArtworkLoader.getCachedThumb(track.id)) }
    LaunchedEffect(track.id) { if (bmp == null) bmp = ArtworkLoader.loadThumb(ctx, track) }
    Box(Modifier.size(size).clip(RoundedCornerShape(10.dp)).background(accent.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(b, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Text(track.title.take(1).uppercase(), color = accent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun ArtistAvatarThumb(artistName: String, fallbackTrack: Track?, accent: Color, size: Dp = 44.dp) {
    val ctx = LocalContext.current
    var avatar by remember(artistName) { mutableStateOf(ArtistAvatarLoader.getCached(artistName)) }
    var fb by remember(fallbackTrack?.id) { mutableStateOf(fallbackTrack?.let { ArtworkLoader.getCachedThumb(it.id) }) }
    LaunchedEffect(artistName) { if (avatar == null) avatar = ArtistAvatarLoader.load(ctx, artistName) }
    LaunchedEffect(fallbackTrack?.id) { if (fb == null && fallbackTrack != null) fb = ArtworkLoader.loadThumb(ctx, fallbackTrack) }
    Box(Modifier.size(size).clip(CircleShape).background(accent.copy(alpha = 0.16f)).border(0.6.dp, Color.White.copy(alpha = 0.14f), CircleShape), contentAlignment = Alignment.Center) {
        val img = avatar ?: fb
        if (img != null) Image(img, artistName, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Text(artistName.take(1).uppercase(), color = accent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}

private val artistSplitRx = Regex("""\s*(?:,(?!\s*(?:The\s+Creator|Jr\.?)\b)|;|\s/\s|\s×\s|[\(\[]?\b(?:feat\.?|ft\.?|featuring)\b)\s*""", RegexOption.IGNORE_CASE)

internal fun splitTrackArtists(raw: String): List<String> {
    val clean = raw.trim()
    if (clean.isEmpty()) return listOf("Unknown")
    val seen = HashSet<String>()
    return artistSplitRx.split(clean).mapNotNull { seg ->
        var s = seg.trim()
        if (s.endsWith(")") && !s.contains("(")) s = s.dropLast(1).trim()
        if (s.endsWith("]") && !s.contains("[")) s = s.dropLast(1).trim()
        if (s.startsWith("(") && !s.contains(")")) s = s.drop(1).trim()
        if (s.startsWith("[") && !s.contains("]")) s = s.drop(1).trim()
        s.takeIf { it.isNotEmpty() && seen.add(it.lowercase()) }
    }.ifEmpty { listOf(clean) }
}

private fun trackSubLine(tr: Track): String = buildString {
    append(tr.artist); append(" · "); append(fmtTime(tr.durationMs))
    if (tr.bpm > 0f) append(" · ${tr.bpm.toInt()} BPM")
    if (tr.key.isNotEmpty()) append(" · ${tr.key}")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreenContent(
    st: DjUiState, accent: Color, tab: Int, onTabChange: (Int) -> Unit,
    onJumpQueue: (Int) -> Unit, onRemoveQueue: (Int) -> Unit, onPlayTrack: (Track) -> Unit,
    onPlayFromList: (List<Track>, Int) -> Unit,
    onEnqueueNext: (Track) -> Unit, onVibe: () -> Unit, onRegenQueue: () -> Unit,
    onAddPlaylistFolder: () -> Unit, onAddPlaylistFile: () -> Unit, onOpenPlayer: () -> Unit
) {
    val s = LocalStrings.current; val en = s.isEn; val ctx = LocalContext.current
    val th by ThemeStore.config.collectAsState()
    val favIds by FavoritesStore.ids.collectAsState()
    val playlists by PlaylistStore.playlists.collectAsState()
    val customPlCnt by PlaylistStore.customCount.collectAsState()
    var cat by UiSessionState.libCategoryState
    var drill by UiSessionState.libDrillState
    var sortBy by UiSessionState.libSortByState
    var sortAsc by UiSessionState.libSortAscState
    var menuTrack by remember { mutableStateOf<Track?>(null) }

    fun openTrack(list: List<Track>, idx: Int, tr: Track) {
        if (st.current?.id == tr.id) { DjEngine.syncSequentialContext(list); onOpenPlayer() }
        else onPlayFromList(list, idx)
    }

    Column(Modifier.fillMaxSize().background(Color(0xFF0A0D14).copy(alpha = if (th.bottomGradStrength > 0 && th.bottomGradForLists) 0.44f else 0.72f)).statusBarsPadding().padding(horizontal = 16.dp).padding(top = 12.dp, bottom = 6.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
            items(LibCategory.entries) { c ->
                val sel = drill == null && cat == c
                val suf = when (c) { LibCategory.FAVORITES -> if (favIds.isNotEmpty()) " (${favIds.size})" else ""; LibCategory.PLAYLISTS -> if (playlists.isNotEmpty()) " (${playlists.size})" else ""; else -> "" }
                Box(Modifier.clip(RoundedCornerShape(50)).background(if (sel) accent else Color.White.copy(alpha = 0.08f)).clickable { drill = null; cat = c }.padding(horizontal = 13.dp, vertical = 7.dp)) {
                    Text((if (en) c.en else c.ru) + suf, color = if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.86f), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Spacer(Modifier.height(10.dp))

        val curDrill = drill
        if (curDrill != null) {
            val (hdrTitle, hdrSub, list) = when (curDrill) {
                is LibDrillDown.PlaylistView -> {
                    val pl = playlists.firstOrNull { it.id == curDrill.id }; val items = pl?.tracks ?: emptyList()
                    val sub = if (pl != null && pl.totalEntries > items.size) "${items.size} / ${pl.totalEntries}${if (en) "tracks" else "треков"}" else "${items.size}${if (en) "tracks" else "треков"}"
                    Triple(pl?.name ?: "Playlist", sub, items)
                }
                is LibDrillDown.ArtistView -> st.allTracks.filter { tr -> splitTrackArtists(tr.artist).any { it.equals(curDrill.name, true) } }.let { Triple(curDrill.name, "${it.size}${if (en) "tracks" else "треков"}", it) }
                is LibDrillDown.AlbumView -> st.allTracks.filter { it.album.trim().equals(curDrill.title, true) }.let { Triple(curDrill.title.ifBlank { if (en) "Single" else "Без альбома" }, curDrill.artist.ifBlank { "${it.size}${if (en) "tracks" else "треков"}" }, it) }
                is LibDrillDown.FolderView -> st.allTracks.filter { it.folderPath == curDrill.path }.let { Triple(curDrill.path.substringAfterLast('/'), "${it.size}${if (en) "tracks" else "треков"}", it) }
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(34.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.08f)).clickable { drill = null }, contentAlignment = Alignment.Center) { IconBack(Color.White, 18.dp) }
                if (curDrill is LibDrillDown.ArtistView) ArtistAvatarThumb(curDrill.name, list.firstOrNull(), accent, 40.dp)
                Column(Modifier.weight(1f)) {
                    Text(hdrTitle, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(hdrSub, color = Color.White.copy(alpha = 0.56f), fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { DjEngine.playCollection(list, shuffle = false); onOpenPlayer() }, enabled = list.isNotEmpty(), modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = accent)) { Text(if (en) "Play" else "Играть", color = Color(0xFF0A0B0F), fontWeight = FontWeight.Bold) }
                OutlinedButton(onClick = { DjEngine.playCollection(list, shuffle = true); onOpenPlayer() }, enabled = list.isNotEmpty(), modifier = Modifier.weight(1f)) { IconShuffle(Color.White, 15.dp); Spacer(Modifier.width(6.dp)); Text(if (en) "Shuffle" else "Микс", color = Color.White, fontWeight = FontWeight.SemiBold) }
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f), state = rememberSessionLazyListState("lib_drill_$curDrill"), contentPadding = PaddingValues(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                itemsIndexed(list, key = { _, tr -> tr.id }, contentType = { _, _ -> "track" }) { idx, tr ->
                    TrackListRow(tr, st.current?.id == tr.id, tr.id in favIds, accent, { openTrack(list, idx, tr) }, { FavoritesStore.toggle(tr.id) }, { menuTrack = tr })
                }
            }
        } else {
            when (cat) {
                LibCategory.TRACKS -> {
                    val sortedTracks = remember(st.allTracks, sortBy, sortAsc) {
                        val base = when (sortBy) {
                            TrackSort.TITLE -> st.allTracks.sortedBy { it.title.lowercase() }
                            TrackSort.ARTIST -> st.allTracks.sortedWith(compareBy({ splitTrackArtists(it.artist).first().lowercase() }, { it.title.lowercase() }))
                            TrackSort.BPM -> if (sortAsc) st.allTracks.sortedWith(compareBy<Track> { it.bpm <= 0f }.thenBy { it.bpm }) else st.allTracks.sortedByDescending { it.bpm }
                            TrackSort.ENERGY -> st.allTracks.sortedBy { it.energy }
                            TrackSort.DURATION -> st.allTracks.sortedBy { it.durationMs }
                        }
                        if (sortBy == TrackSort.BPM || sortAsc) base else base.reversed()
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                        items(TrackSort.entries) { opt ->
                            val sel = sortBy == opt
                            Box(Modifier.clip(RoundedCornerShape(50)).background(if (sel) accent else Color.White.copy(alpha = 0.09f)).clickable { if (sortBy == opt) sortAsc = !sortAsc else { sortBy = opt; sortAsc = opt != TrackSort.BPM && opt != TrackSort.ENERGY } }.padding(horizontal = 12.dp, vertical = 6.dp)) {
                                Text("${opt.label(s)}${if (sel) (if (sortAsc) " ↑" else " ↓") else ""}", color = if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.84f), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    LazyColumn(Modifier.fillMaxWidth().weight(1f), state = rememberSessionLazyListState("lib_tracks"), contentPadding = PaddingValues(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        itemsIndexed(sortedTracks, key = { _, tr -> tr.id }, contentType = { _, _ -> "track" }) { idx, tr ->
                            TrackListRow(tr, st.current?.id == tr.id, tr.id in favIds, accent, { openTrack(sortedTracks, idx, tr) }, { FavoritesStore.toggle(tr.id) }, { menuTrack = tr })
                        }
                    }
                }
                LibCategory.PLAYLISTS -> {
                    Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = onAddPlaylistFolder, colors = ButtonDefaults.buttonColors(containerColor = accent), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp), modifier = Modifier.weight(1f).height(36.dp)) { Text(if (en) "+ .m3u8 Folder" else "+ Папка .m3u8", color = Color(0xFF0A0B0F), fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1) }
                        OutlinedButton(onClick = onAddPlaylistFile, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp), modifier = Modifier.height(36.dp)) { Text(if (en) "+ File" else "+ Файл", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                        Box(Modifier.size(36.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.08f)).clickable { PlaylistStore.refresh(ctx, st.allTracks) }, contentAlignment = Alignment.Center) { IconRefresh(Color.White.copy(alpha = 0.85f), 16.dp) }
                    }
                    if (playlists.isEmpty()) {
                        Box(Modifier.fillMaxSize().padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                            Text(if (en) "Pick your .m3u8 folder to load Spotify playlists in their exact track order" else "Выбери папку с .m3u8, чтобы загрузить плейлисты (например, «Любимые песни») в точном порядке треков", color = Color.White.copy(alpha = 0.56f), fontSize = 13.sp)
                        }
                    } else {
                        val groups = playlists.map { pl -> GroupCardInfo(pl.id, pl.name, (if (pl.totalEntries > pl.tracks.size) "${pl.tracks.size}/${pl.totalEntries}" else "${pl.tracks.size}") + " ${if (en) "tracks" else "треков"} · ${pl.sourceLabel}", pl.tracks) }
                        Column(Modifier.fillMaxSize()) {
                            Box(Modifier.weight(1f)) { GroupList(groups, accent, "lib_playlists") { drill = LibDrillDown.PlaylistView(it.key) } }
                            if (customPlCnt > 0) TextButton(onClick = { PlaylistStore.clearCustomSources(ctx, st.allTracks) }, modifier = Modifier.align(Alignment.End)) { Text(if (en) "Reset linked .m3u8 folders" else "Сбросить привязанные .m3u8", color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp) }
                        }
                    }
                }
                LibCategory.ARTISTS -> GroupList(remember(st.allTracks, en) {
                    val byKey = LinkedHashMap<String, MutableList<Track>>(); val names = HashMap<String, String>()
                    for (tr in st.allTracks) for (art in splitTrackArtists(tr.artist)) { val k = art.lowercase(); names.putIfAbsent(k, art); byKey.getOrPut(k) { ArrayList() }.add(tr) }
                    byKey.map { (k, l) -> val n = names[k] ?: k; GroupCardInfo(n, n, "${l.size}${if (en) "tracks" else "треков"}", l) }.sortedWith(compareByDescending<GroupCardInfo> { it.tracks.size }.thenBy { it.title.lowercase() })
                }, accent, "lib_artists", isArtist = true) { drill = LibDrillDown.ArtistView(it.key) }
                LibCategory.ALBUMS -> GroupList(remember(st.allTracks, en) {
                    val noAlb = if (en) "Single" else "Без альбома"; val byKey = LinkedHashMap<String, MutableList<Track>>(); val names = HashMap<String, String>()
                    for (tr in st.allTracks) { val raw = tr.album.trim(); val k = raw.lowercase(); if (raw.isNotEmpty()) names.putIfAbsent(k, raw); byKey.getOrPut(k) { ArrayList() }.add(tr) }
                    byKey.map { (k, l) ->
                        val title = if (k.isEmpty()) noAlb else (names[k] ?: k)
                        val arts = l.flatMap { splitTrackArtists(it.artist) }.distinctBy { it.lowercase() }
                        val artStr = if (arts.size <= 3) arts.joinToString(", ") else arts.take(2).joinToString(", ") + " +${arts.size - 2}"
                        GroupCardInfo(if (k.isEmpty()) "" else title, title, if (k.isEmpty()) "${l.size} ${if (en) "tracks" else "треков"}" else "$artStr · ${l.size}${if (en) "tracks" else "треков"}", l)
                    }.sortedBy { it.title.lowercase() }
                }, accent, "lib_albums") { g -> drill = LibDrillDown.AlbumView(g.key, g.subtitle) }
                LibCategory.FOLDERS -> GroupList(remember(st.allTracks) { st.allTracks.groupBy { it.folderPath.ifBlank { s.internalStorage } }.map { (p, l) -> GroupCardInfo(p, p.substringAfterLast('/'), "${l.size} ${if (en) "tracks" else "треков"} · $p", l) }.sortedByDescending { it.tracks.size } }, accent, "lib_folders") { drill = LibDrillDown.FolderView(it.key) }
                LibCategory.FAVORITES -> {
                    val favList = remember(st.allTracks, favIds) { st.allTracks.filter { it.id in favIds } }
                    if (favList.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(if (en) "Tap the heart on any track to save it here" else "Нажми сердечко на треке, чтобы добавить сюда", color = Color.White.copy(alpha = 0.55f), fontSize = 13.sp) }
                    else LazyColumn(Modifier.fillMaxWidth().weight(1f), state = rememberSessionLazyListState("lib_favs"), contentPadding = PaddingValues(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        itemsIndexed(favList, key = { _, tr -> tr.id }, contentType = { _, _ -> "track" }) { idx, tr ->
                            TrackListRow(tr, st.current?.id == tr.id, true, accent, { openTrack(favList, idx, tr) }, { FavoritesStore.toggle(tr.id) }, { menuTrack = tr })
                        }
                    }
                }
            }
        }
    }

    menuTrack?.let { tr ->
        ModalBottomSheet(onDismissRequest = { menuTrack = null }, containerColor = Color(0xFF141824), contentColor = Color.White) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(tr.title, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(tr.artist + if (tr.bpm > 0f) " · ${tr.bpm.toInt()} BPM" else "", fontSize = 12.sp, color = Color.White.copy(alpha = 0.6f))
                Spacer(Modifier.height(6.dp))
                SheetActionItem(if (en) "Play next" else "Играть следующим", accent) { onEnqueueNext(tr); menuTrack = null }
                SheetActionItem(if (tr.id in favIds) (if (en) "Remove from Favorites" else "Убрать из избранного") else (if (en) "Add to Favorites" else "В избранное"), Color(0xFFF43F5E)) { FavoritesStore.toggle(tr.id); menuTrack = null }
                splitTrackArtists(tr.artist).filterNot { it.equals("Unknown", true) }.forEach { artName ->
                    SheetActionItem(if (en) "Go to artist: $artName" else "К артисту: $artName", Color.White) { cat = LibCategory.ARTISTS; drill = LibDrillDown.ArtistView(artName); menuTrack = null }
                }
                if (tr.album.isNotBlank()) SheetActionItem(if (en) "Go to album: ${tr.album}" else "К альбому: ${tr.album}", Color.White) { cat = LibCategory.ALBUMS; drill = LibDrillDown.AlbumView(tr.album.trim(), ""); menuTrack = null }
            }
        }
    }
}

@Composable
private fun SheetActionItem(label: String, tint: Color, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).background(Color.White.copy(alpha = 0.05f)).clickable { onClick() }.padding(horizontal = 14.dp, vertical = 12.dp)) {
        Text(label, color = tint, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun GroupList(groups: List<GroupCardInfo>, accent: Color, stateKey: String, isArtist: Boolean = false, onClick: (GroupCardInfo) -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), state = rememberSessionLazyListState(stateKey), contentPadding = PaddingValues(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        items(groups, key = { it.key }) { g ->
            val first = g.tracks.firstOrNull()
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.045f)).clickable { onClick(g) }.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (isArtist) ArtistAvatarThumb(g.title, first, accent, 44.dp)
                else if (first != null) TrackThumb(first, accent, 44.dp)
                else Box(Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(accent.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) { IconMusicNote(accent, 18.dp) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(g.title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(g.subtitle, color = Color.White.copy(alpha = 0.56f), fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconChevronRight(Color.White.copy(alpha = 0.45f), 16.dp)
            }
        }
    }
}

@Composable
private fun TrackListRow(tr: Track, isCur: Boolean, isFav: Boolean, accent: Color, onPlay: () -> Unit, onToggleFav: () -> Unit, onMore: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (isCur) accent.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.04f)).clickable { onPlay() }.padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        TrackThumb(tr, accent, 44.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f).padding(end = 4.dp)) {
            Text(tr.title, color = if (isCur) accent else Color.White, fontSize = 14.sp, fontWeight = if (isCur) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(trackSubLine(tr), color = Color.White.copy(alpha = 0.58f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.size(34.dp).clip(CircleShape).clickable { onToggleFav() }, contentAlignment = Alignment.Center) { IconHeart(if (isFav) Color(0xFFF43F5E) else Color.White.copy(alpha = 0.55f), filled = isFav, size = 17.dp) }
        Box(Modifier.size(34.dp).clip(CircleShape).clickable { onMore() }, contentAlignment = Alignment.Center) { IconMoreVert(Color.White.copy(alpha = 0.72f), 17.dp) }
    }
}

@Composable
fun SearchScreenContent(
    allTracks: List<Track>, currentId: Long?, accent: Color,
    onPlayTrack: (Track) -> Unit, onEnqueueNext: (Track) -> Unit, onOpenPlayer: () -> Unit
) {
    val s = LocalStrings.current; val en = s.isEn
    val th by ThemeStore.config.collectAsState()
    val favIds by FavoritesStore.ids.collectAsState()
    var query by UiSessionState.searchQueryState
    var smartFilter by UiSessionState.searchFilterState
    val focusReq = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (query.isEmpty()) { delay(140); runCatching { focusReq.requestFocus() } } }

    val q = query.trim()
    val filteredTracks = remember(q, smartFilter, allTracks, favIds) {
        allTracks.filter { t ->
            val matchChip = when (smartFilter) { "fav" -> t.id in favIds; "dnb" -> t.bpm >= 160f; "chill" -> t.energy < 0.45f; "drive" -> t.energy >= 0.68f; else -> true }
            val matchQ = q.isEmpty() || t.title.contains(q, true) || t.artist.contains(q, true) || t.album.contains(q, true) || t.fileName.contains(q, true) || (t.key.isNotEmpty() && t.key.contains(q, true)) || (t.bpm > 0f && t.bpm.toInt().toString().contains(q))
            matchChip && matchQ
        }
    }
    val matchedArtists = remember(q, allTracks) {
        if (q.length < 2) emptyList()
        else {
            val map = LinkedHashMap<String, Pair<String, Track>>()
            for (t in allTracks) for (art in splitTrackArtists(t.artist)) if (art.contains(q, true)) map.putIfAbsent(art.lowercase(), art to t)
            map.values.take(8)
        }
    }
    val matchedAlbums = remember(q, allTracks) { if (q.length < 2) emptyList() else allTracks.filter { it.album.isNotBlank() && it.album.contains(q, true) }.groupBy { it.album }.entries.take(8).map { it.key to it.value.first() } }

    Column(Modifier.fillMaxSize().background(Color(0xFF0A0D14).copy(alpha = if (th.bottomGradStrength > 0 && th.bottomGradForLists) 0.46f else 0.74f)).statusBarsPadding().padding(horizontal = 16.dp).padding(top = 12.dp, bottom = 6.dp)) {
        OutlinedTextField(
            value = query, onValueChange = { query = it },
            placeholder = { Text(s.searchPlaceholder, color = Color.White.copy(alpha = 0.45f), fontSize = 14.sp) },
            singleLine = true, shape = RoundedCornerShape(14.dp),
            trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { IconClose(Color.White.copy(alpha = 0.7f), 16.dp) } },
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = accent, unfocusedBorderColor = Color.White.copy(alpha = 0.2f), focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = accent, focusedContainerColor = Color.White.copy(alpha = 0.07f), unfocusedContainerColor = Color.White.copy(alpha = 0.05f)),
            modifier = Modifier.fillMaxWidth().focusRequester(focusReq)
        )
        Spacer(Modifier.height(8.dp))
        val chips = listOf("fav" to (if (en) "Favorites" else "Избранное"), "dnb" to "160+ BPM", "chill" to (if (en) "Chill" else "Чилл"), "drive" to (if (en) "High Energy" else "Драйв"))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
            items(chips) { (code, lbl) ->
                val sel = smartFilter == code
                Box(Modifier.clip(RoundedCornerShape(50)).background(if (sel) accent else Color.White.copy(alpha = 0.08f)).clickable { smartFilter = if (sel) null else code }.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Text(lbl, color = if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.85f), fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f).imePadding(), state = rememberSessionLazyListState("search_list"), contentPadding = PaddingValues(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (matchedArtists.isNotEmpty()) {
                item(key = "hdr_art") { Text(if (en) "Artists" else "Артисты", color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 4.dp)) }
                item(key = "row_art") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                        items(matchedArtists, key = { "a_${it.first}" }) { (artName, sample) ->
                            Row(Modifier.clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.06f)).clickable { query = artName }.padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ArtistAvatarThumb(artName, sample, accent, 30.dp); Text(artName, color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                        }
                    }
                }
            }
            if (matchedAlbums.isNotEmpty()) {
                item(key = "hdr_alb") { Text(if (en) "Albums" else "Альбомы", color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 4.dp)) }
                item(key = "row_alb") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                        items(matchedAlbums, key = { "al_${it.first}" }) { (albName, sample) ->
                            Row(Modifier.clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.06f)).clickable { query = albName }.padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TrackThumb(sample, accent, 30.dp); Text(albName, color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                        }
                    }
                }
            }
            item(key = "cnt_hdr") { Text(if (q.isBlank() && smartFilter == null) String.format(s.quickPickTotal, allTracks.size) else String.format(s.foundCount, filteredTracks.size), color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp, modifier = Modifier.padding(vertical = 2.dp)) }
            val shownList = if (q.isBlank() && smartFilter == null) filteredTracks.take(80) else filteredTracks
            items(shownList, key = { it.id }, contentType = { "track" }) { tr ->
                val isCur = tr.id == currentId
                TrackListRow(tr, isCur, tr.id in favIds, accent, { if (isCur) onOpenPlayer() else onPlayTrack(tr) }, { FavoritesStore.toggle(tr.id) }, { onEnqueueNext(tr) })
            }
        }
    }
}
