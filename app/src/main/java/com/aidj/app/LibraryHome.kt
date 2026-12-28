package com.aidj.app

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Locale
import kotlin.math.hypot

object TrackZoomStore {
    const val MIN_LEVEL = 0
    const val MAX_LEVEL = 5

    private var prefs: SharedPreferences? = null
    private var loaded = false
    val levelState = mutableIntStateOf(2)

    fun ensureInit(ctx: Context) {
        if (loaded) return
        val p = ctx.applicationContext.getSharedPreferences("ai_dj_ui", Context.MODE_PRIVATE)
        prefs = p
        levelState.intValue = p.getInt("lib_track_zoom", 2).coerceIn(MIN_LEVEL, MAX_LEVEL)
        loaded = true
    }

    fun setLevel(ctx: Context, level: Int) {
        ensureInit(ctx)
        val clamped = level.coerceIn(MIN_LEVEL, MAX_LEVEL)
        if (levelState.intValue != clamped) {
            levelState.intValue = clamped
            prefs?.edit()?.putInt("lib_track_zoom", clamped)?.apply()
        }
    }

    fun label(level: Int, en: Boolean): String = when (level) {
        0 -> if (en) "Compact 2×" else "Компактно 2×"
        1 -> if (en) "Compact list" else "Компактный список"
        2 -> if (en) "List" else "Обычный список"
        3 -> if (en) "Large list" else "Крупный список"
        4 -> if (en) "Grid 3×" else "Сетка 3×"
        else -> if (en) "Large grid 2×" else "Крупная сетка 2×"
    }

    fun shortBadge(level: Int): String = when (level) {
        0 -> "2×"
        1 -> "S"
        2 -> "M"
        3 -> "L"
        4 -> "3×"
        else -> "2×+"
    }

    fun columnsFor(level: Int, isLand: Boolean): Int {
        val base = when (level) {
            0 -> 2
            4 -> 3
            5 -> 2
            else -> 1
        }
        return if (isLand && base > 1) base + 1 else base
    }
}

@Composable
internal fun TrackArtSquare(
    track: Track,
    accent: Color,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 10.dp
) {
    val ctx = LocalContext.current
    val artRev by TrackMetaStore.artworkRevision.collectAsState()
    var bmp by remember(track.id, artRev) { mutableStateOf(ArtworkLoader.getCachedThumb(track.id)) }
    LaunchedEffect(track.id, artRev) { if (bmp == null) bmp = ArtworkLoader.loadThumb(ctx, track) }
    Box(
        modifier
            .clip(RoundedCornerShape(cornerRadius))
            .background(accent.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center
    ) {
        val b = bmp
        if (b != null) {
            Image(b, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Text(
                track.title.take(1).uppercase(),
                color = accent,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
internal fun ZoomableTracksList(
    tracks: List<Track>,
    currentId: Long?,
    favIds: Set<Long>,
    accent: Color,
    stateKey: String,
    miniPad: Dp,
    labelForTrackIndex: (Int) -> String,
    onOpenTrack: (Int, Track) -> Unit,
    onToggleFav: (Long) -> Unit,
    onMore: (Track) -> Unit,
    playCountFor: (Track) -> Int = { 0 },
    modifier: Modifier = Modifier
) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val isLand = isLandscapeLayout()

    LaunchedEffect(Unit) { TrackZoomStore.ensureInit(ctx) }
    val zoomLevel by TrackZoomStore.levelState
    val cols = TrackZoomStore.columnsFor(zoomLevel, isLand)
    val listState = rememberSessionLazyListState(stateKey)

    var badgeSeq by remember { mutableIntStateOf(0) }
    var showZoomBadge by remember { mutableStateOf(false) }
    LaunchedEffect(badgeSeq) {
        if (badgeSeq > 0) {
            showZoomBadge = true
            delay(1050L)
            showZoomBadge = false
        }
    }

    val curLevelRef by rememberUpdatedState(zoomLevel)
    val curTracksSize by rememberUpdatedState(tracks.size)
    val curLandRef by rememberUpdatedState(isLand)

    fun stepZoom(delta: Int) {
        val prev = curLevelRef
        val next = (prev + delta).coerceIn(TrackZoomStore.MIN_LEVEL, TrackZoomStore.MAX_LEVEL)
        if (next == prev) return
        val oldCols = TrackZoomStore.columnsFor(prev, curLandRef)
        val newCols = TrackZoomStore.columnsFor(next, curLandRef)
        val anchorIdx = (listState.firstVisibleItemIndex * oldCols).coerceIn(0, (curTracksSize - 1).coerceAtLeast(0))
        TrackZoomStore.setLevel(ctx, next)
        Haptics.tick(ctx, view)
        badgeSeq++
        scope.launch {
            delay(16L)
            val targetRow = if (newCols > 1) anchorIdx / newCols else anchorIdx
            runCatching { listState.scrollToItem(targetRow) }
        }
    }

    val rows = remember(tracks, cols) {
        if (cols > 1) tracks.chunked(cols) else emptyList()
    }
    val itemCount = if (cols > 1) rows.size else tracks.size

    Box(
        modifier
            .pointerInput(Unit) {
                awaitEachGesture {
                    var prevDist = 0f
                    var accum = 1f
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break
                        if (pressed.size >= 2) {
                            val p0 = pressed[0].position
                            val p1 = pressed[1].position
                            val dist = hypot((p1.x - p0.x).toDouble(), (p1.y - p0.y).toDouble()).toFloat()
                            if (prevDist > 18f && dist > 18f) {
                                accum *= (dist / prevDist)
                                if (accum >= 1.24f) {
                                    stepZoom(+1)
                                    accum = 1f
                                } else if (accum <= 0.80f) {
                                    stepZoom(-1)
                                    accum = 1f
                                }
                            }
                            prevDist = dist
                            event.changes.forEach { it.consume() }
                        } else {
                            prevDist = 0f
                            accum = 1f
                        }
                    }
                }
            }
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(end = 9.dp),
            state = listState,
            contentPadding = PaddingValues(bottom = 10.dp + miniPad),
            verticalArrangement = Arrangement.spacedBy(if (zoomLevel >= 4) 8.dp else if (zoomLevel == 0) 4.dp else 5.dp)
        ) {
            if (cols == 1) {
                itemsIndexed(
                    tracks,
                    key = { _, tr -> tr.id },
                    contentType = { _, _ -> "lvl_$zoomLevel" }
                ) { idx, tr ->
                    val isCur = tr.id == currentId
                    val isFav = tr.id in favIds
                    val plays = playCountFor(tr)
                    when (zoomLevel) {
                        1 -> CompactTrackRow(
                            tr = tr, isCur = isCur, isFav = isFav, accent = accent, playCount = plays,
                            onPlay = { onOpenTrack(idx, tr) },
                            onToggleFav = { onToggleFav(tr.id) },
                            onMore = { onMore(tr) }
                        )
                        3 -> LargeTrackRow(
                            tr = tr, isCur = isCur, isFav = isFav, accent = accent, playCount = plays,
                            onPlay = { onOpenTrack(idx, tr) },
                            onToggleFav = { onToggleFav(tr.id) },
                            onMore = { onMore(tr) }
                        )
                        else -> TrackListRow(
                            tr = tr, isCur = isCur, isFav = isFav, accent = accent,
                            onPlay = { onOpenTrack(idx, tr) },
                            onToggleFav = { onToggleFav(tr.id) },
                            onMore = { onMore(tr) },
                            playCount = plays
                        )
                    }
                }
            } else {
                itemsIndexed(
                    rows,
                    key = { rIdx, row -> "r${cols}_${rIdx}_${row.first().id}" },
                    contentType = { _, _ -> "lvl_$zoomLevel" }
                ) { rIdx, row ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(if (zoomLevel == 0) 5.dp else 8.dp)
                    ) {
                        for (c in 0 until cols) {
                            val tr = row.getOrNull(c)
                            if (tr == null) {
                                Spacer(Modifier.weight(1f))
                            } else {
                                val realIdx = rIdx * cols + c
                                val isCur = tr.id == currentId
                                val isFav = tr.id in favIds
                                when (zoomLevel) {
                                    0 -> UltraCompactTrackCell(
                                        tr = tr, isCur = isCur, accent = accent,
                                        modifier = Modifier.weight(1f),
                                        onPlay = { onOpenTrack(realIdx, tr) }
                                    )
                                    else -> GridTrackCard(
                                        tr = tr, isCur = isCur, isFav = isFav, accent = accent,
                                        large = zoomLevel >= 5,
                                        modifier = Modifier.weight(1f),
                                        onPlay = { onOpenTrack(realIdx, tr) },
                                        onToggleFav = { onToggleFav(tr.id) },
                                        onMore = { onMore(tr) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        LazyListFastScrollbar(
            state = listState,
            itemCount = itemCount,
            accent = accent,
            modifier = Modifier.padding(bottom = miniPad),
            labelForIndex = { rowIdx ->
                val tIdx = if (cols > 1) (rowIdx * cols).coerceAtMost((tracks.size - 1).coerceAtLeast(0)) else rowIdx
                labelForTrackIndex(tIdx)
            }
        )

        AnimatedVisibility(
            visible = showZoomBadge,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp)
        ) {
            Row(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(rc.menuBg.copy(alpha = 0.94f))
                    .border(0.8.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(50))
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                IconGrid(accent, 14.dp)
                Text(
                    TrackZoomStore.label(zoomLevel, en),
                    color = rc.ink,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun UltraCompactTrackCell(
    tr: Track,
    isCur: Boolean,
    accent: Color,
    modifier: Modifier,
    onPlay: () -> Unit
) {
    val rc = LocalResonaColors.current
    Row(
        modifier
            .clip(RoundedCornerShape(9.dp))
            .background(if (isCur) accent.copy(alpha = 0.18f) else rc.cardBg)
            .border(0.5.dp, if (isCur) accent.copy(alpha = 0.45f) else rc.cardBorder, RoundedCornerShape(9.dp))
            .clickable { onPlay() }
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isCur) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(accent))
            Spacer(Modifier.width(6.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                tr.title,
                color = if (isCur) accent else rc.ink,
                fontSize = 12.sp,
                fontWeight = if (isCur) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                tr.artist,
                color = rc.ink.copy(alpha = 0.54f),
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun CompactTrackRow(
    tr: Track,
    isCur: Boolean,
    isFav: Boolean,
    accent: Color,
    playCount: Int,
    onPlay: () -> Unit,
    onToggleFav: () -> Unit,
    onMore: () -> Unit
) {
    val rc = LocalResonaColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (isCur) accent.copy(alpha = 0.16f) else rc.cardBg)
            .clickable { onPlay() }
            .padding(start = 11.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isCur) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(accent))
            Spacer(Modifier.width(8.dp))
        }
        Column(Modifier.weight(1f).padding(end = 6.dp)) {
            Text(
                tr.title,
                color = if (isCur) accent else rc.ink,
                fontSize = 13.5.sp,
                fontWeight = if (isCur) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                "${tr.artist} ·${fmtTime(tr.durationMs)}",
                color = rc.ink.copy(alpha = 0.56f),
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (playCount > 0) {
            Text(
                "×$playCount",
                color = accent,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(end = 4.dp)
            )
        }
        Box(Modifier.size(30.dp).clip(CircleShape).clickable { onToggleFav() }, contentAlignment = Alignment.Center) {
            IconHeart(if (isFav) Color(0xFFF43F5E) else rc.ink.copy(alpha = 0.45f), filled = isFav, size = 15.dp)
        }
        Box(Modifier.size(30.dp).clip(CircleShape).clickable { onMore() }, contentAlignment = Alignment.Center) {
            IconMoreVert(rc.ink.copy(alpha = 0.68f), 15.dp)
        }
    }
}

@Composable
private fun LargeTrackRow(
    tr: Track,
    isCur: Boolean,
    isFav: Boolean,
    accent: Color,
    playCount: Int,
    onPlay: () -> Unit,
    onToggleFav: () -> Unit,
    onMore: () -> Unit
) {
    val rc = LocalResonaColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (isCur) accent.copy(alpha = 0.16f) else rc.cardBg)
            .border(0.6.dp, if (isCur) accent.copy(alpha = 0.42f) else rc.cardBorder, RoundedCornerShape(14.dp))
            .clickable { onPlay() }
            .padding(start = 10.dp, end = 6.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TrackThumb(tr, accent, 62.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).padding(end = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                tr.title,
                color = if (isCur) accent else rc.ink,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                tr.artist + (tr.album.trim().takeIf { it.isNotEmpty() }?.let { " · $it" }.orEmpty()),
                color = rc.ink.copy(alpha = 0.72f),
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val meta = buildString {
                append(fmtTime(tr.durationMs))
                if (tr.bpm > 0f) append(" · ${tr.bpm.toInt()} BPM")
                if (tr.key.isNotEmpty()) append(" · ${tr.key}")
                if (playCount > 0) append(" · ▶ $playCount")
            }
            Text(meta, color = rc.ink.copy(alpha = 0.48f), fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(32.dp).clip(CircleShape).clickable { onToggleFav() }, contentAlignment = Alignment.Center) {
                IconHeart(if (isFav) Color(0xFFF43F5E) else rc.ink.copy(alpha = 0.55f), filled = isFav, size = 16.dp)
            }
            Box(Modifier.size(32.dp).clip(CircleShape).clickable { onMore() }, contentAlignment = Alignment.Center) {
                IconMoreVert(rc.ink.copy(alpha = 0.72f), 16.dp)
            }
        }
    }
}

@Composable
private fun GridTrackCard(
    tr: Track,
    isCur: Boolean,
    isFav: Boolean,
    accent: Color,
    large: Boolean,
    modifier: Modifier,
    onPlay: () -> Unit,
    onToggleFav: () -> Unit,
    onMore: () -> Unit
) {
    val rc = LocalResonaColors.current
    Column(
        modifier
            .clip(RoundedCornerShape(if (large) 14.dp else 11.dp))
            .background(if (isCur) accent.copy(alpha = 0.16f) else rc.cardBg)
            .border(
                if (isCur) 1.dp else 0.5.dp,
                if (isCur) accent.copy(alpha = 0.65f) else rc.cardBorder,
                RoundedCornerShape(if (large) 14.dp else 11.dp)
            )
            .clickable { onPlay() }
            .padding(if (large) 8.dp else 6.dp),
        verticalArrangement = Arrangement.spacedBy(if (large) 6.dp else 4.dp)
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
            TrackArtSquare(tr, accent, Modifier.fillMaxSize(), cornerRadius = if (large) 10.dp else 8.dp)
            if (large) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.48f))
                        .clickable { onToggleFav() },
                    contentAlignment = Alignment.Center
                ) {
                    IconHeart(if (isFav) Color(0xFFF43F5E) else Color.White.copy(alpha = 0.88f), filled = isFav, size = 14.dp)
                }
                if (tr.bpm > 0f) {
                    Box(
                        Modifier
                            .align(Alignment.BottomStart)
                            .padding(5.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color.Black.copy(alpha = 0.56f))
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    ) {
                        Text("${tr.bpm.toInt()} BPM", color = Color.White, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
            } else if (isCur) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(accent),
                    contentAlignment = Alignment.Center
                ) { IconPlay(onAccentColor(accent), 11.dp) }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    tr.title,
                    color = if (isCur) accent else rc.ink,
                    fontSize = if (large) 13.sp else 11.5.sp,
                    fontWeight = if (isCur || large) FontWeight.Bold else FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    tr.artist,
                    color = rc.ink.copy(alpha = 0.58f),
                    fontSize = if (large) 11.sp else 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (large) {
                Box(Modifier.size(26.dp).clip(CircleShape).clickable { onMore() }, contentAlignment = Alignment.Center) {
                    IconMoreVert(rc.ink.copy(alpha = 0.65f), 15.dp)
                }
            }
        }
    }
}

private sealed class HomeQuickTile {
    abstract val key: String
    abstract val title: String
    abstract val subtitle: String

    data class Smart(
        override val key: String,
        override val title: String,
        override val subtitle: String,
        val kind: TracksSmartKind?,
        val isFavorites: Boolean = false,
        val sampleTrack: Track? = null
    ) : HomeQuickTile()

    data class PlaylistTile(
        override val key: String,
        override val title: String,
        override val subtitle: String,
        val playlistId: String,
        val sampleTrack: Track?
    ) : HomeQuickTile()

    data class ArtistTile(
        override val key: String,
        override val title: String,
        override val subtitle: String,
        val artistName: String,
        val sampleTrack: Track?
    ) : HomeQuickTile()
}

private data class HomeArtistEntry(val name: String, val trackCount: Int, val plays: Int, val sample: Track)
private data class HomeAlbumEntry(val title: String, val artist: String, val count: Int, val sample: Track, val lastPlayed: Long)

@Composable
internal fun LibraryHomeContent(
    st: DjUiState,
    accent: Color,
    favIds: Set<Long>,
    playlists: List<UserPlaylist>,
    moodMap: Map<String, TrackMood>,
    miniPad: Dp,
    onSelectCategory: (LibCategory) -> Unit,
    onOpenDrill: (LibDrillDown) -> Unit,
    onPlayTrack: (Track) -> Unit,
    onVibe: () -> Unit,
    onOpenPlayer: () -> Unit
) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val stats by PlaybackStatsStore.stats.collectAsState()
    val events by LocalStatsStore.events.collectAsState()
    val genreMap by GenreStore.artistGenres.collectAsState()
    val daylistSeed by DaylistEngine.refreshSeed.collectAsState()
    val daylist = remember(st.allTracks, events, stats, genreMap, moodMap, favIds, daylistSeed, en) {
        DaylistEngine.getOrBuild(st.allTracks, events, stats, genreMap, moodMap, favIds, en, daylistSeed)
    }
    val tracksWord = if (en) "tracks" else "треков"

    val quickTiles = remember(st.allTracks, favIds, playlists, stats, en) {
        val out = ArrayList<HomeQuickTile>(8)
        val favSample = st.allTracks.firstOrNull { it.id in favIds }
        out.add(
            HomeQuickTile.Smart(
                key = "q_fav",
                title = if (en) "Favorites" else "Избранное",
                subtitle = "${favIds.size}",
                kind = null,
                isFavorites = true,
                sampleTrack = favSample
            )
        )

        val top100 = smartTracksList(TracksSmartKind.TOP_100, st.allTracks, stats, TrackSort.TITLE, true)
        out.add(
            HomeQuickTile.Smart(
                key = "q_top",
                title = if (en) "Top 100" else "Топ 100",
                subtitle = "${top100.size}",
                kind = TracksSmartKind.TOP_100,
                sampleTrack = top100.firstOrNull()
            )
        )

        val newList = smartTracksList(TracksSmartKind.NEW, st.allTracks, stats, TrackSort.DATE_ADDED, false)
        out.add(
            HomeQuickTile.Smart(
                key = "q_new",
                title = if (en) "New tracks" else "Новые треки",
                subtitle = "${newList.size}",
                kind = TracksSmartKind.NEW,
                sampleTrack = newList.firstOrNull()
            )
        )

        val forgCnt = smartTracksCount(TracksSmartKind.FORGOTTEN, st.allTracks, stats)
        val forgSample = if (forgCnt > 0) smartTracksList(TracksSmartKind.FORGOTTEN, st.allTracks, stats, TrackSort.TITLE, true).firstOrNull() else null
        out.add(
            HomeQuickTile.Smart(
                key = "q_forg",
                title = if (en) "Forgotten" else "Забытые",
                subtitle = "$forgCnt",
                kind = TracksSmartKind.FORGOTTEN,
                sampleTrack = forgSample
            )
        )

        val unplayedCnt = smartTracksCount(TracksSmartKind.NOT_PLAYED, st.allTracks, stats)
        if (unplayedCnt > 0) {
            val unpSample = smartTracksList(TracksSmartKind.NOT_PLAYED, st.allTracks, stats, TrackSort.TITLE, true).firstOrNull()
            out.add(
                HomeQuickTile.Smart(
                    key = "q_unp",
                    title = if (en) "Unplayed" else "Не слушал",
                    subtitle = "$unplayedCnt",
                    kind = TracksSmartKind.NOT_PLAYED,
                    sampleTrack = unpSample
                )
            )
        }

        for (pl in playlists.filter { it.tracks.isNotEmpty() }.take(2)) {
            if (out.size >= 8) break
            out.add(
                HomeQuickTile.PlaylistTile(
                    key = "q_pl_${pl.id}",
                    title = pl.name,
                    subtitle = "${pl.tracks.size}",
                    playlistId = pl.id,
                    sampleTrack = pl.tracks.firstOrNull()
                )
            )
        }

        if (out.size < 8 && st.allTracks.isNotEmpty()) {
            val artPlays = HashMap<String, Int>()
            val artCanon = HashMap<String, String>()
            val artSample = HashMap<String, Track>()
            for (tr in st.allTracks) {
                val p = splitTrackArtists(tr.artist).firstOrNull()?.trim().orEmpty()
                if (p.isEmpty() || p.equals("Unknown", true)) continue
                val k = p.lowercase(Locale.ROOT)
                artCanon.putIfAbsent(k, p)
                val cnt = (stats[tr.id]?.playCount ?: 0)
                artPlays[k] = (artPlays[k] ?: 0) + cnt + 1
                if (k !in artSample || cnt > (stats[artSample[k]?.id]?.playCount ?: 0)) {
                    artSample[k] = tr
                }
            }
            val topArts = artPlays.entries.sortedByDescending { it.value }.take(4)
            for ((k, _) in topArts) {
                if (out.size >= 8) break
                val name = artCanon[k] ?: continue
                out.add(
                    HomeQuickTile.ArtistTile(
                        key = "q_art_$k",
                        title = name,
                        subtitle = if (en) "Artist" else "Артист",
                        artistName = name,
                        sampleTrack = artSample[k]
                    )
                )
            }
        }

        if (out.size % 2 == 1 && out.size > 4) out.removeAt(out.lastIndex)
        out
    }

    val recentTracks = remember(st.allTracks, stats) {
        smartTracksList(TracksSmartKind.RECENTLY_PLAYED, st.allTracks, stats, TrackSort.TITLE, true).take(16)
    }

    val topMoodChips = remember(st.allTracks, moodMap) {
        if (moodMap.isEmpty()) emptyList()
        else {
            val counts = LinkedHashMap<String, Int>()
            for (tr in st.allTracks) {
                TrackMoodStore.moodFor(tr, moodMap)?.tags?.forEach { tag ->
                    counts[tag] = (counts[tag] ?: 0) + 1
                }
            }
            counts.entries.filter { it.value >= 3 }.sortedByDescending { it.value }.take(14).map { it.key to it.value }
        }
    }

    val topArtists = remember(st.allTracks, stats) {
        val map = LinkedHashMap<String, MutableList<Track>>()
        val names = HashMap<String, String>()
        for (tr in st.allTracks) {
            for (a in splitTrackArtists(tr.artist)) {
                if (a.equals("Unknown", true)) continue
                val k = a.lowercase(Locale.ROOT)
                names.putIfAbsent(k, a)
                map.getOrPut(k) { ArrayList() }.add(tr)
            }
        }
        map.entries.map { (k, list) ->
            val plays = list.sumOf { stats[it.id]?.playCount ?: 0 }
            val bestSample = list.maxByOrNull { stats[it.id]?.playCount ?: 0 } ?: list.first()
            HomeArtistEntry(names[k] ?: k, list.size, plays, bestSample)
        }.sortedWith(compareByDescending<HomeArtistEntry> { it.plays }.thenByDescending { it.trackCount }).take(14)
    }

    val topAlbums = remember(st.allTracks, stats) {
        val map = LinkedHashMap<String, MutableList<Track>>()
        val names = HashMap<String, String>()
        for (tr in st.allTracks) {
            val raw = tr.album.trim()
            if (raw.isEmpty()) continue
            val k = raw.lowercase(Locale.ROOT)
            names.putIfAbsent(k, raw)
            map.getOrPut(k) { ArrayList() }.add(tr)
        }
        map.entries.filter { it.value.size >= 2 }.map { (k, list) ->
            val lastTs = list.maxOf { stats[it.id]?.lastPlayedMs ?: 0L }
            val leadArt = splitTrackArtists(list.first().artist).firstOrNull().orEmpty()
            HomeAlbumEntry(names[k] ?: k, leadArt, list.size, list.first(), lastTs)
        }.sortedWith(compareByDescending<HomeAlbumEntry> { it.lastPlayed > 0L }.thenByDescending { it.lastPlayed }.thenByDescending { it.count }).take(14)
    }

    val quickRows = remember(quickTiles) { quickTiles.chunked(2) }
    val homeListState = rememberSessionLazyListState("lib_home_hub")

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = homeListState,
        contentPadding = PaddingValues(bottom = 18.dp + miniPad),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item(key = "home_quick_grid") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                quickRows.forEach { pair ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        HomeQuickTileCard(pair[0], accent, Modifier.weight(1f)) {
                            Haptics.tick(ctx, view)
                            when (val t = pair[0]) {
                                is HomeQuickTile.Smart -> {
                                    if (t.isFavorites) onSelectCategory(LibCategory.FAVORITES)
                                    else if (t.kind != null) onOpenDrill(LibDrillDown.TracksHubView(t.kind))
                                }
                                is HomeQuickTile.PlaylistTile -> onOpenDrill(LibDrillDown.PlaylistView(t.playlistId))
                                is HomeQuickTile.ArtistTile -> onOpenDrill(LibDrillDown.ArtistView(t.artistName))
                            }
                        }
                        if (pair.size > 1) {
                            HomeQuickTileCard(pair[1], accent, Modifier.weight(1f)) {
                                Haptics.tick(ctx, view)
                                when (val t = pair[1]) {
                                    is HomeQuickTile.Smart -> {
                                        if (t.isFavorites) onSelectCategory(LibCategory.FAVORITES)
                                        else if (t.kind != null) onOpenDrill(LibDrillDown.TracksHubView(t.kind))
                                    }
                                    is HomeQuickTile.PlaylistTile -> onOpenDrill(LibDrillDown.PlaylistView(t.playlistId))
                                    is HomeQuickTile.ArtistTile -> onOpenDrill(LibDrillDown.ArtistView(t.artistName))
                                }
                            }
                        } else {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        if (daylist.tracks.isNotEmpty()) {
            item(key = "home_daylist") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                "Daylist",
                                color = rc.ink,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                daylist.nextUpdateLabel,
                                color = rc.ink.copy(alpha = 0.50f),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        Box(
                            Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(rc.ink.copy(alpha = 0.08f))
                                .clickable {
                                    Haptics.tick(ctx, view)
                                    DaylistEngine.reroll()
                                    AppToast.show(if (en) "Daylist refreshed" else "Daylist обновлён")
                                },
                            contentAlignment = Alignment.Center
                        ) { IconRefresh(accent, 15.dp) }
                    }
                    HomeDaylistCard(
                        daylist = daylist,
                        accent = accent,
                        en = en,
                        onOpen = {
                            Haptics.tick(ctx, view)
                            onOpenDrill(LibDrillDown.DaylistView)
                        },
                        onPlay = {
                            Haptics.snap(ctx, view)
                            PlaybackRouter.playCollection(daylist.tracks, shuffle = false, label = daylist.title)
                            onOpenPlayer()
                        },
                        onShuffle = {
                            Haptics.tick(ctx, view)
                            PlaybackRouter.playCollection(daylist.tracks, shuffle = true, label = daylist.title)
                            onOpenPlayer()
                        }
                    )
                }
            }
        }

        if (recentTracks.isNotEmpty()) {
            item(key = "home_recents") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            if (en) "Recents" else "Недавно слушал",
                            color = rc.ink,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            if (en) "Show all" else "Показать все",
                            color = accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    Haptics.tick(ctx, view)
                                    onOpenDrill(LibDrillDown.TracksHubView(TracksSmartKind.RECENTLY_PLAYED))
                                }
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(recentTracks, key = { "rec_${it.id}" }) { tr ->
                            val isCur = st.current?.id == tr.id
                            Column(
                                Modifier
                                    .width(120.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        Haptics.tick(ctx, view)
                                        if (isCur) onOpenPlayer()
                                        else { onPlayTrack(tr); onOpenPlayer() }
                                    },
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Box(Modifier.size(120.dp)) {
                                    TrackArtSquare(tr, accent, Modifier.fillMaxSize(), cornerRadius = 12.dp)
                                    if (isCur) {
                                        Box(
                                            Modifier
                                                .align(Alignment.BottomEnd)
                                                .padding(6.dp)
                                                .size(26.dp)
                                                .clip(CircleShape)
                                                .background(accent),
                                            contentAlignment = Alignment.Center
                                        ) { IconPlay(onAccentColor(accent), 12.dp) }
                                    }
                                }
                                Text(
                                    tr.title,
                                    color = if (isCur) accent else rc.ink,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    tr.artist,
                                    color = rc.ink.copy(alpha = 0.56f),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }

        if (topMoodChips.isNotEmpty()) {
            item(key = "home_moods") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (en) "By Mood" else "По настроению",
                        color = rc.ink,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(topMoodChips, key = { "mood_${it.first}" }) { (tag, cnt) ->
                            Row(
                                Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(accent.copy(alpha = 0.14f))
                                    .border(0.7.dp, accent.copy(alpha = 0.36f), RoundedCornerShape(50))
                                    .clickable {
                                        Haptics.tick(ctx, view)
                                        onOpenDrill(LibDrillDown.MoodView(tag))
                                    }
                                    .padding(horizontal = 13.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    TrackMoodStore.displayMood(tag, en),
                                    color = rc.ink,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    "$cnt",
                                    color = accent,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }
        }

        if (topArtists.isNotEmpty()) {
            item(key = "home_artists") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            if (en) "Your artists" else "Твои артисты",
                            color = rc.ink,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            if (en) "All" else "Все",
                            color = accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { Haptics.tick(ctx, view); onSelectCategory(LibCategory.ARTISTS) }
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(topArtists, key = { "hart_${it.name}" }) { art ->
                            Column(
                                Modifier
                                    .width(92.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        Haptics.tick(ctx, view)
                                        onOpenDrill(LibDrillDown.ArtistView(art.name))
                                    },
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                ArtistAvatarThumb(art.name, art.sample, accent, 86.dp)
                                Text(
                                    art.name,
                                    color = rc.ink,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center
                                )
                                Text(
                                    "${art.trackCount} $tracksWord",
                                    color = rc.ink.copy(alpha = 0.50f),
                                    fontSize = 10.sp,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }

        if (topAlbums.isNotEmpty()) {
            item(key = "home_albums") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            if (en) "Albums" else "Альбомы",
                            color = rc.ink,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            if (en) "All" else "Все",
                            color = accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { Haptics.tick(ctx, view); onSelectCategory(LibCategory.ALBUMS) }
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(topAlbums, key = { "halb_${it.title}" }) { alb ->
                            Column(
                                Modifier
                                    .width(124.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        Haptics.tick(ctx, view)
                                        onOpenDrill(LibDrillDown.AlbumView(alb.title, "${alb.artist} · ${alb.count} $tracksWord"))
                                    },
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                TrackArtSquare(alb.sample, accent, Modifier.size(124.dp), cornerRadius = 12.dp)
                                Text(
                                    alb.title,
                                    color = rc.ink,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    alb.artist.ifBlank { "${alb.count} $tracksWord" },
                                    color = rc.ink.copy(alpha = 0.56f),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeQuickTileCard(
    tile: HomeQuickTile,
    accent: Color,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val rc = LocalResonaColors.current
    Row(
        modifier
            .height(54.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(rc.cardBg)
            .border(0.6.dp, rc.cardBorder, RoundedCornerShape(10.dp))
            .clickable { onClick() },
        verticalAlignment = Alignment.CenterVertically
    ) {
        when (tile) {
            is HomeQuickTile.Smart -> {
                if (tile.isFavorites) {
                    Box(
                        Modifier
                            .size(54.dp)
                            .background(Brush.linearGradient(listOf(Color(0xFF5B4BF6), Color(0xFFA78BFA), Color(0xFFE0E7FF)))),
                        contentAlignment = Alignment.Center
                    ) { IconHeart(Color.White, filled = true, size = 22.dp) }
                } else {
                    Box(
                        Modifier
                            .size(54.dp)
                            .background(accent.copy(alpha = 0.18f)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (tile.sampleTrack != null) {
                            TrackArtSquare(tile.sampleTrack, accent, Modifier.fillMaxSize(), cornerRadius = 0.dp)
                            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.30f)))
                        }
                        when (tile.kind) {
                            TracksSmartKind.TOP_100 -> IconStar(Color.White, filled = true, size = 20.dp)
                            TracksSmartKind.NEW -> IconSparkle(Color.White, size = 20.dp)
                            TracksSmartKind.FORGOTTEN -> IconRefresh(Color.White, size = 19.dp)
                            TracksSmartKind.NOT_PLAYED -> IconPlayOutline(Color.White, size = 19.dp)
                            else -> IconMusicNote(Color.White, size = 19.dp)
                        }
                    }
                }
            }
            is HomeQuickTile.PlaylistTile -> {
                if (tile.sampleTrack != null) {
                    TrackArtSquare(tile.sampleTrack, accent, Modifier.size(54.dp), cornerRadius = 0.dp)
                } else {
                    Box(Modifier.size(54.dp).background(accent.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
                        IconMusicNote(accent, 20.dp)
                    }
                }
            }
            is HomeQuickTile.ArtistTile -> {
                Box(Modifier.size(54.dp).background(accent.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                    ArtistAvatarThumb(tile.artistName, tile.sampleTrack, accent, 42.dp)
                }
            }
        }
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(
                tile.title,
                color = rc.ink,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (tile.subtitle.isNotBlank()) {
                Text(
                    tile.subtitle,
                    color = rc.ink.copy(alpha = 0.54f),
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
internal fun DaylistMosaicCover(
    covers: List<Track>,
    accent: Color,
    size: Dp = 96.dp,
    corner: Dp = 14.dp
) {
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(corner))
            .background(Color.Black.copy(alpha = 0.28f))
            .border(0.8.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(corner))
    ) {
        if (covers.size >= 4) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    TrackArtSquare(covers[0], accent, Modifier.weight(1f).fillMaxHeight(), cornerRadius = 0.dp)
                    TrackArtSquare(covers[1], accent, Modifier.weight(1f).fillMaxHeight(), cornerRadius = 0.dp)
                }
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    TrackArtSquare(covers[2], accent, Modifier.weight(1f).fillMaxHeight(), cornerRadius = 0.dp)
                    TrackArtSquare(covers[3], accent, Modifier.weight(1f).fillMaxHeight(), cornerRadius = 0.dp)
                }
            }
        } else if (covers.isNotEmpty()) {
            TrackArtSquare(covers.first(), accent, Modifier.fillMaxSize(), cornerRadius = corner)
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                IconMusicNote(Color.White, 28.dp)
            }
        }
    }
}

@Composable
private fun HomeDaylistCard(
    daylist: DaylistSnapshot,
    accent: Color,
    en: Boolean,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
    onShuffle: () -> Unit
) {
    val slot = daylist.slot
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Brush.linearGradient(listOf(slot.gradStart, slot.gradMid, slot.gradEnd)))
            .border(0.8.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(18.dp))
            .clickable { onOpen() }
            .padding(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(13.dp)
            ) {
                DaylistMosaicCover(daylist.covers, accent, size = 94.dp, corner = 13.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color.Black.copy(alpha = 0.30f))
                            .padding(horizontal = 9.dp, vertical = 3.dp)
                    ) {
                        Text(
                            daylist.badge,
                            color = Color.White.copy(alpha = 0.94f),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        daylist.title,
                        color = Color.White,
                        fontSize = 17.sp,
                        lineHeight = 20.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (daylist.tags.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            daylist.tags.take(3).forEach { tag ->
                                Box(
                                    Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(Color.White.copy(alpha = 0.16f))
                                        .padding(horizontal = 7.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        tag,
                                        color = Color.White.copy(alpha = 0.92f),
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color.White)
                        .clickable { onPlay() }
                        .padding(horizontal = 15.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    IconPlay(slot.gradStart, 14.dp)
                    Text(
                        if (en) "Play" else "Слушать",
                        color = slot.gradStart,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
                Row(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color.Black.copy(alpha = 0.28f))
                        .border(0.6.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(50))
                        .clickable { onShuffle() }
                        .padding(horizontal = 13.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    IconShuffle(Color.White, 13.dp)
                    Text(
                        if (en) "Mix" else "Микс",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(
                    "${daylist.tracks.size} ${if (en) "tracks" else "треков"}",
                    color = Color.White.copy(alpha = 0.80f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
                IconChevronRight(Color.White.copy(alpha = 0.85f), 16.dp)
            }
        }
    }
}
