package com.aidj.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal enum class TrackSort {
    TITLE, ARTIST, BPM, ENERGY, DURATION, DATE_ADDED;
    fun label(s: Strings): String = when (this) {
        TITLE -> s.sortTitle
        ARTIST -> s.sortArtist
        BPM -> "BPM"
        ENERGY -> s.sortEnergy
        DURATION -> s.sortDuration
        DATE_ADDED -> if (s.isEn) "Added" else "Новые"
    }
}

internal enum class LibCategory(val ru: String, val en: String) {
    HOME("Главная", "Home"),
    TRACKS("Треки", "Tracks"),
    PLAYLISTS("Плейлисты", "Playlists"),
    ARTISTS("Артисты", "Artists"),
    ALBUMS("Альбомы", "Albums"),
    GENRES("Жанры", "Genres"),
    FOLDERS("Папки", "Folders"),
    FAVORITES("Избранное", "Favorites"),
    STATS("Статистика", "Stats")
}

internal enum class TracksSmartKind(val ru: String, val en: String) {
    ALL("Все треки", "Tracks"),
    NEW("Новые треки", "New tracks"),
    RECENTLY_PLAYED("Недавно прослушанные", "Recently played"),
    NOT_PLAYED("Ещё не слушал", "Not yet played"),
    FORGOTTEN("Забытые треки", "Forgotten tracks"),
    TOP_100("Топ 100", "Top 100")
}

internal sealed class LibDrillDown {
    data class TracksHubView(val kind: TracksSmartKind) : LibDrillDown()
    data class PlaylistView(val id: String) : LibDrillDown()
    data class ArtistView(val name: String) : LibDrillDown()
    data class AlbumView(val title: String, val artist: String) : LibDrillDown()
    data class GenreView(val name: String) : LibDrillDown()
    data class FolderView(val path: String) : LibDrillDown()
    data class MoodView(val tag: String) : LibDrillDown()
    object DaylistView : LibDrillDown()
}

@Immutable
private data class GroupCardInfo(val key: String, val title: String, val subtitle: String, val tracks: List<Track>)

private object LibraryTabCache {
    @Volatile var sortedKey: String = ""
    @Volatile var sortedTracks: List<Track> = emptyList()
    @Volatile var artistsKey: String = ""
    @Volatile var artists: List<GroupCardInfo> = emptyList()
    @Volatile var albumsKey: String = ""
    @Volatile var albums: List<GroupCardInfo> = emptyList()
    @Volatile var genresKey: String = ""
    @Volatile var genres: List<GroupCardInfo> = emptyList()
    @Volatile var foldersKey: String = ""
    @Volatile var folders: List<GroupCardInfo> = emptyList()
}

@Composable
fun TrackThumb(track: Track, accent: Color, size: Dp = 44.dp) {
    val rc = LocalResonaColors.current
    val ctx = LocalContext.current
    val artRev by TrackMetaStore.artworkRevision.collectAsState()
    var bmp by remember(track.id, artRev) { mutableStateOf(ArtworkLoader.getCachedThumb(track.id)) }
    LaunchedEffect(track.id, artRev) { if (bmp == null) { delay(28L); bmp = ArtworkLoader.loadThumb(ctx, track) } }
    Box(Modifier.size(size).clip(RoundedCornerShape(10.dp)).background(accent.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(b, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Text(track.title.take(1).uppercase(), color = accent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun ArtistAvatarThumb(
    artistName: String,
    fallbackTrack: Track?,
    accent: Color,
    size: Dp = 44.dp,
    cornerRadius: Dp = 10.dp
) {
    val rc = LocalResonaColors.current
    val ctx = LocalContext.current
    var avatar by remember(artistName) { mutableStateOf(ArtistAvatarLoader.getCached(artistName)) }
    var fb by remember(fallbackTrack?.id) { mutableStateOf(fallbackTrack?.let { ArtworkLoader.getCachedThumb(it.id) }) }
    LaunchedEffect(artistName) { if (avatar == null) avatar = ArtistAvatarLoader.load(ctx, artistName) }
    LaunchedEffect(fallbackTrack?.id) { if (fb == null && fallbackTrack != null) { delay(28L); fb = ArtworkLoader.loadThumb(ctx, fallbackTrack) } }
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        Modifier
            .size(size)
            .clip(shape)
            .background(accent.copy(alpha = 0.16f))
            .then(if (cornerRadius > 0.dp) Modifier.border(0.6.dp, rc.ink.copy(alpha = 0.12f), shape) else Modifier),
        contentAlignment = Alignment.Center
    ) {
        val img = avatar ?: fb
        if (img != null) Image(img, artistName, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Text(artistName.take(1).uppercase(), color = accent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}

private val artistSplitRx = Regex("""\s*(?:,(?!\s*(?:The\s+Creator|Jr\.?)\b)|;|\s/\s|\s×\s|[\(\[]?\b(?:feat\.?|ft\.?|featuring)\b)\s*""", RegexOption.IGNORE_CASE)
private val artistSplitCache = android.util.LruCache<String, List<String>>(2048)

internal fun splitTrackArtists(raw: String): List<String> {
    val clean = raw.trim()
    if (clean.isEmpty()) return listOf("Unknown")
    artistSplitCache.get(clean)?.let { return it }
    val seen = HashSet<String>()
    val res = artistSplitRx.split(clean).mapNotNull { seg ->
        var s = seg.trim()
        if (s.endsWith(")") && !s.contains("(")) s = s.dropLast(1).trim()
        if (s.endsWith("]") && !s.contains("[")) s = s.dropLast(1).trim()
        if (s.startsWith("(") && !s.contains(")")) s = s.drop(1).trim()
        if (s.startsWith("[") && !s.contains("]")) s = s.drop(1).trim()
        s.takeIf { it.isNotEmpty() && seen.add(it.lowercase()) }
    }.ifEmpty { listOf(clean) }
    artistSplitCache.put(clean, res)
    return res
}

internal fun fastScrollLetter(raw: String): String {
    val ch = raw.trim().firstOrNull { it.isLetterOrDigit() } ?: return "#"
    return if (ch.isDigit()) "#" else ch.uppercase()
}

private val RU_MONTHS_SHORT = arrayOf("Янв", "Фев", "Мар", "Апр", "Май", "Июн", "Июл", "Авг", "Сен", "Окт", "Ноя", "Дек")
private val EN_MONTHS_SHORT = arrayOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

private val fastScrollCal = ThreadLocal.withInitial { java.util.Calendar.getInstance() }

internal fun fastScrollMonthYear(sec: Long, en: Boolean): String {
    if (sec <= 0L) return "—"
    val cal = fastScrollCal.get() ?: java.util.Calendar.getInstance()
    cal.timeInMillis = sec * 1000L
    val m = cal.get(java.util.Calendar.MONTH).coerceIn(0, 11)
    val y = cal.get(java.util.Calendar.YEAR) % 100
    val name = if (en) EN_MONTHS_SHORT[m] else RU_MONTHS_SHORT[m]
    return "$name %02d".format(y)
}

internal fun trackSubLine(tr: Track): String = buildString {
    append(tr.artist); append(" · "); append(fmtTime(tr.durationMs))
    if (tr.bpm > 0f) append(" · ${tr.bpm.toInt()} BPM")
    if (tr.key.isNotEmpty()) append(" · ${tr.key}")
}

internal fun smartTracksCount(
    kind: TracksSmartKind,
    allTracks: List<Track>,
    stats: Map<Long, TrackPlayStat>
): Int {
    val nowMs = System.currentTimeMillis()
    val thirtyDaysAgoSec = (nowMs / 1000L) - 30L * 86400L
    val sevenDaysAgoMs = nowMs - 7L * 86400_000L
    return when (kind) {
        TracksSmartKind.ALL -> allTracks.size
        TracksSmartKind.NEW -> {
            val cnt = allTracks.count { it.dateAddedSec >= thirtyDaysAgoSec }
            if (cnt > 0) cnt else minOf(100, allTracks.size)
        }
        TracksSmartKind.RECENTLY_PLAYED -> allTracks.count { (stats[it.id]?.lastPlayedMs ?: 0L) > 0L }.coerceAtMost(100)
        TracksSmartKind.NOT_PLAYED -> allTracks.count { (stats[it.id]?.playCount ?: 0) == 0 && (stats[it.id]?.lastPlayedMs ?: 0L) == 0L }
        TracksSmartKind.FORGOTTEN -> allTracks.count { val lp = stats[it.id]?.lastPlayedMs ?: 0L; lp in 1L..sevenDaysAgoMs }
        TracksSmartKind.TOP_100 -> allTracks.count { (stats[it.id]?.playCount ?: 0) > 0 }.coerceAtMost(100)
    }
}

internal fun smartTracksList(
    kind: TracksSmartKind,
    allTracks: List<Track>,
    stats: Map<Long, TrackPlayStat>,
    sortBy: TrackSort,
    sortAsc: Boolean
): List<Track> {
    val nowMs = System.currentTimeMillis()
    val thirtyDaysAgoSec = (nowMs / 1000L) - 30L * 86400L
    val sevenDaysAgoMs = nowMs - 7L * 86400_000L
    return when (kind) {
        TracksSmartKind.ALL -> {
            val base = when (sortBy) {
                TrackSort.TITLE -> allTracks.sortedBy { it.title.lowercase() }
                TrackSort.ARTIST -> allTracks.sortedWith(compareBy({ splitTrackArtists(it.artist).first().lowercase() }, { it.title.lowercase() }))
                TrackSort.BPM -> if (sortAsc) allTracks.sortedWith(compareBy<Track> { it.bpm <= 0f }.thenBy { it.bpm }) else allTracks.sortedByDescending { it.bpm }
                TrackSort.ENERGY -> allTracks.sortedBy { it.energy }
                TrackSort.DURATION -> allTracks.sortedBy { it.durationMs }
                TrackSort.DATE_ADDED -> allTracks.sortedBy { it.dateAddedSec }
            }
            if (sortBy == TrackSort.BPM || sortAsc) base else base.reversed()
        }
        TracksSmartKind.NEW -> {
            val recent = allTracks.filter { it.dateAddedSec >= thirtyDaysAgoSec }.sortedByDescending { it.dateAddedSec }
            if (recent.isNotEmpty()) recent else allTracks.sortedByDescending { it.dateAddedSec }.take(100)
        }
        TracksSmartKind.RECENTLY_PLAYED ->
            allTracks.filter { (stats[it.id]?.lastPlayedMs ?: 0L) > 0L }
                .sortedByDescending { stats[it.id]?.lastPlayedMs ?: 0L }
                .take(100)
        TracksSmartKind.NOT_PLAYED ->
            allTracks.filter { (stats[it.id]?.playCount ?: 0) == 0 && (stats[it.id]?.lastPlayedMs ?: 0L) == 0L }
                .sortedBy { it.title.lowercase() }
        TracksSmartKind.FORGOTTEN ->
            allTracks.filter { val lp = stats[it.id]?.lastPlayedMs ?: 0L; lp in 1L..sevenDaysAgoMs }
                .sortedBy { stats[it.id]?.lastPlayedMs ?: Long.MAX_VALUE }
        TracksSmartKind.TOP_100 ->
            allTracks.filter { (stats[it.id]?.playCount ?: 0) > 0 }
                .sortedWith(compareByDescending<Track> { stats[it.id]?.playCount ?: 0 }.thenByDescending { stats[it.id]?.lastPlayedMs ?: 0L })
                .take(100)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreenContent(
    st: DjUiState, accent: Color, tab: Int, onTabChange: (Int) -> Unit,
    onJumpQueue: (Int) -> Unit, onRemoveQueue: (Int) -> Unit, onPlayTrack: (Track) -> Unit,
    onPlayFromList: (List<Track>, Int, String) -> Unit,
    onEnqueueNext: (Track) -> Unit, onVibe: () -> Unit, onRegenQueue: () -> Unit,
    onAddPlaylistFolder: () -> Unit, onAddPlaylistFile: () -> Unit, onOpenPlayer: () -> Unit,
    onBackToSearch: () -> Unit = {},
    onNavigateBack: () -> Unit = {},
    onOpenTrackModal: (Track, TrackModalKind) -> Unit = { _, _ -> },
    onOpenTrackMenu: (Track, UserPlaylist?) -> Unit = { tr, _ -> onOpenTrackModal(tr, TrackModalKind.MENU) }
) {
    val rc = LocalResonaColors.current
    val s = LocalStrings.current; val en = s.isEn; val ctx = LocalContext.current; val view = LocalView.current
    val th by ThemeStore.config.collectAsState()
    val favIds by FavoritesStore.ids.collectAsState()
    val playlists by PlaylistStore.playlists.collectAsState()
    val customPlCnt by PlaylistStore.customCount.collectAsState()
    val genreMap by GenreStore.artistGenres.collectAsState()
    val genreScan by GenreStore.scanState.collectAsState()
    val moodMap by TrackMoodStore.trackMoods.collectAsState()
    var cat by UiSessionState.libCategoryState
    var drill by UiSessionState.libDrillState
    var sortBy by UiSessionState.libSortByState
    var sortAsc by UiSessionState.libSortAscState

    var showCreatePlaylist by remember { mutableStateOf(false) }
    var showM3uMenu by remember { mutableStateOf(false) }
    var showPlaylistActions by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<UserPlaylist?>(null) }
    var deleteTarget by remember { mutableStateOf<UserPlaylist?>(null) }
    var pickTracksForPlaylist by remember { mutableStateOf<UserPlaylist?>(null) }

    fun pushLibNav() {
        UiSessionState.clearLibReturn()
        UiSessionState.pushLibNav(cat, drill)
    }

    fun openTrack(list: List<Track>, idx: Int, tr: Track, ctxLabel: String) {
        if (st.current?.id == tr.id) { PlaybackRouter.syncPlayContext(list, ctxLabel); onOpenPlayer() }
        else onPlayFromList(list, idx, ctxLabel)
    }

    val tracksWord = if (en) "tracks" else "треков"
    val miniPad = LocalMiniPlayerBottomInset.current


    Column(Modifier.fillMaxSize().background(rc.surface.copy(alpha = if (rc.isLight) (if (th.bottomGradStrength > 0 && th.bottomGradForLists) 0.76f else 0.92f) else if (th.bottomGradStrength > 0 && th.bottomGradForLists) 0.44f else 0.72f)).statusBarsPadding().padding(horizontal = 16.dp).padding(top = 12.dp, bottom = 6.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
            items(LibCategory.entries, key = { it.name }) { c ->
                val sel = drill == null && cat == c
                val suf = when (c) {
                    LibCategory.FAVORITES -> if (favIds.isNotEmpty()) " (${favIds.size})" else ""
                    LibCategory.PLAYLISTS -> if (playlists.isNotEmpty()) " (${playlists.size})" else ""
                    else -> ""
                }
                val chipBg by animateColorAsState(if (sel) accent else rc.ink.copy(alpha = 0.08f), tween(180), label = "libChipBg")
                val chipTxt by animateColorAsState(if (sel) onAccentColor(accent) else rc.ink.copy(alpha = 0.86f), tween(180), label = "libChipTxt")
                Box(Modifier.clip(RoundedCornerShape(50)).background(chipBg).clickable { Haptics.tick(ctx, view); if (drill != null || cat != c) { pushLibNav(); UiSessionState.libReturnToSearch = false; drill = null; cat = c } }.padding(horizontal = 13.dp, vertical = 7.dp)) {
                    Text((if (en) c.en else c.ru) + suf, color = chipTxt, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Spacer(Modifier.height(10.dp))

        AnimatedContent(
            targetState = cat to drill,
            transitionSpec = {
                val (_, fromDrill) = initialState
                val (_, toDrill) = targetState
                when {
                    fromDrill == null && toDrill != null -> {
                        (slideInHorizontally(tween(175, easing = FastOutSlowInEasing)) { it / 7 } + fadeIn(tween(150))) togetherWith fadeOut(tween(80))
                    }
                    fromDrill != null && toDrill == null -> {
                        fadeIn(tween(150)) togetherWith (slideOutHorizontally(tween(145, easing = FastOutSlowInEasing)) { it / 7 } + fadeOut(tween(90)))
                    }
                    else -> {
                        fadeIn(tween(115)) togetherWith fadeOut(tween(75))
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().weight(1f),
            label = "libContentNav"
        ) { (curCat, curDrill) ->
            Column(Modifier.fillMaxSize()) {
            if (curDrill != null) {
                val activeCustomPlaylist = remember(curDrill, playlists) {
                    (curDrill as? LibDrillDown.PlaylistView)?.let { pv -> playlists.firstOrNull { it.id == pv.id && it.isCustom } }
                }
            val drillStats = if (curDrill is LibDrillDown.TracksHubView || curDrill is LibDrillDown.DaylistView) PlaybackStatsStore.stats.collectAsState().value else emptyMap()
            val drillDaylist = if (curDrill is LibDrillDown.DaylistView) {
                val daylistEvs by LocalStatsStore.events.collectAsState()
                val dlState by produceState(
                    initialValue = DaylistEngine.peekCached(),
                    keys = arrayOf(st.allTracks, daylistEvs, drillStats, genreMap, moodMap, favIds, en)
                ) {
                    value = withContext(Dispatchers.Default) {
                        DaylistEngine.getOrBuild(ctx, st.allTracks, daylistEvs, drillStats, genreMap, moodMap, favIds, en)
                    }
                }
                dlState
            } else null
            val (hdrTitle, hdrSub, list) = remember(curDrill, st.allTracks, playlists, drillStats, genreMap, moodMap, drillDaylist, sortBy, sortAsc, en) {
                when (curDrill) {
                    is LibDrillDown.TracksHubView -> {
                        val items = smartTracksList(curDrill.kind, st.allTracks, drillStats, sortBy, sortAsc)
                        Triple(if (en) curDrill.kind.en else curDrill.kind.ru, "${items.size} $tracksWord", items)
                    }
                    is LibDrillDown.PlaylistView -> {
                        val pl = playlists.firstOrNull { it.id == curDrill.id }; val items = pl?.tracks ?: emptyList()
                        val sub = if (pl != null && pl.totalEntries > items.size) "${items.size} / ${pl.totalEntries} $tracksWord" else "${items.size} $tracksWord"
                        Triple(pl?.name ?: "Playlist", sub, items)
                    }
                    is LibDrillDown.ArtistView -> st.allTracks.filter { tr -> splitTrackArtists(tr.artist).any { it.equals(curDrill.name, true) } }.let { Triple(curDrill.name, "${it.size} $tracksWord", it) }
                    is LibDrillDown.AlbumView -> st.allTracks.filter { it.album.trim().equals(curDrill.title, true) }.let { Triple(curDrill.title.ifBlank { if (en) "Single" else "Без альбома" }, curDrill.artist.ifBlank { "${it.size} $tracksWord" }, it) }
                    is LibDrillDown.GenreView -> {
                        val untagged = if (en) "Untagged" else "Без жанра"
                        val items = st.allTracks.filter { tr ->
                            val g = GenreStore.genreFor(tr, genreMap)
                            if (curDrill.name.isEmpty()) g.isEmpty() else g.equals(curDrill.name, true)
                        }
                        val title = if (curDrill.name.isBlank()) untagged else GenreStore.displayGenre(curDrill.name, en)
                        Triple(title, "${items.size} $tracksWord", items)
                    }
                    is LibDrillDown.FolderView -> st.allTracks.filter { it.folderPath == curDrill.path }.let { Triple(curDrill.path.ifBlank { s.internalStorage }.substringAfterLast('/'), "${it.size} $tracksWord", it) }
                    is LibDrillDown.MoodView -> {
                        val items = st.allTracks.filter { tr ->
                            TrackMoodStore.moodFor(tr, moodMap)?.tags?.contains(curDrill.tag) == true
                        }.sortedBy { TrackMoodStore.moodFor(it, moodMap)?.valence ?: 0.5f }
                        Triple(TrackMoodStore.displayMood(curDrill.tag, en), "${items.size} $tracksWord", items)
                    }
                    is LibDrillDown.DaylistView -> {
                        val dl = drillDaylist
                        Triple(dl?.title ?: "Daylist", dl?.subtitle ?: "Daylist", dl?.tracks ?: emptyList())
                    }
                }
            }
            val drillCtxLabel = if (curDrill is LibDrillDown.TracksHubView && curDrill.kind == TracksSmartKind.ALL) "" else hdrTitle

            val isLandDrill = isLandscapeLayout()
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    Modifier.size(34.dp).clip(CircleShape).background(rc.ink.copy(alpha = 0.08f)).clickable {
                        Haptics.tick(ctx, view)
                        onNavigateBack()
                    },
                    contentAlignment = Alignment.Center
                ) { IconBack(rc.ink, 18.dp) }
                if (curDrill is LibDrillDown.ArtistView) ArtistAvatarThumb(curDrill.name, list.firstOrNull(), accent, 38.dp)
                if (curDrill is LibDrillDown.DaylistView && drillDaylist != null) DaylistMosaicCover(drillDaylist.covers, accent, size = 38.dp, corner = 9.dp)
                Column(Modifier.weight(1f)) {
                    Text(hdrTitle, color = rc.ink, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(hdrSub, color = rc.ink.copy(alpha = 0.56f), fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (isLandDrill && list.isNotEmpty()) {
                    Button(
                        onClick = { PlaybackRouter.playCollection(list, shuffle = false, label = drillCtxLabel); onOpenPlayer() },
                        colors = ButtonDefaults.buttonColors(containerColor = accent),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                        modifier = Modifier.height(34.dp)
                    ) { Text(if (en) "Play" else "Играть", color = onAccentColor(accent), fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                    OutlinedButton(
                        onClick = { PlaybackRouter.playCollection(list, shuffle = true, label = drillCtxLabel); onOpenPlayer() },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        modifier = Modifier.height(34.dp)
                    ) { IconShuffle(rc.ink, 14.dp); Spacer(Modifier.width(5.dp)); Text(if (en) "Shuffle" else "Микс", color = rc.ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                }
                if (curDrill is LibDrillDown.DaylistView && drillDaylist != null) {
                    Box(
                        Modifier.size(34.dp).clip(CircleShape).background(accent.copy(alpha = 0.18f))
                            .border(0.6.dp, accent.copy(alpha = 0.45f), CircleShape)
                            .clickable(enabled = drillDaylist.tracks.isNotEmpty()) {
                                Haptics.snap(ctx, view)
                                val plName = "Daylist · ${drillDaylist.title}".take(48)
                                val saved = PlaylistStore.createCustomPlaylist(ctx, plName, drillDaylist.tracks, st.allTracks)
                                if (saved != null) AppToast.show(if (en) "Saved «${saved.name}»" else "Сохранено в «${saved.name}»")
                            },
                        contentAlignment = Alignment.Center
                    ) { IconPlus(accent, 17.dp) }

                }
                if (activeCustomPlaylist != null) {
                    Box(
                        Modifier.size(34.dp).clip(CircleShape).background(accent.copy(alpha = 0.18f))
                            .border(0.6.dp, accent.copy(alpha = 0.45f), CircleShape)
                            .clickable { Haptics.tick(ctx, view); pickTracksForPlaylist = activeCustomPlaylist },
                        contentAlignment = Alignment.Center
                    ) { IconPlus(accent, 17.dp) }
                    Box {
                        Box(
                            Modifier.size(34.dp).clip(CircleShape).background(rc.ink.copy(alpha = 0.08f))
                                .clickable { Haptics.tick(ctx, view); showPlaylistActions = true },
                            contentAlignment = Alignment.Center
                        ) { IconMoreVert(rc.ink, 17.dp) }
                        DropdownMenu(expanded = showPlaylistActions, onDismissRequest = { showPlaylistActions = false }, containerColor = rc.menuBg, shape = RoundedCornerShape(14.dp)) {
                            DropdownMenuItem(
                                text = { Text(if (en) "Add tracks" else "Добавить треки", color = accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) },
                                onClick = { showPlaylistActions = false; pickTracksForPlaylist = activeCustomPlaylist }
                            )
                            DropdownMenuItem(
                                text = { Text(if (en) "Rename" else "Переименовать", color = rc.ink, fontSize = 13.sp) },
                                onClick = { showPlaylistActions = false; renameTarget = activeCustomPlaylist }
                            )
                            DropdownMenuItem(
                                text = { Text(if (en) "Delete playlist" else "Удалить плейлист", color = Color(0xFFF87171), fontSize = 13.sp, fontWeight = FontWeight.SemiBold) },
                                onClick = { showPlaylistActions = false; deleteTarget = activeCustomPlaylist }
                            )
                        }
                    }
                }
            }
            if (curDrill is LibDrillDown.TracksHubView && curDrill.kind == TracksSmartKind.ALL) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    items(TrackSort.entries, key = { it.name }) { opt ->
                        val sel = sortBy == opt
                        Box(Modifier.clip(RoundedCornerShape(50)).background(if (sel) accent else rc.ink.copy(alpha = 0.09f)).clickable {
                            if (sortBy == opt) sortAsc = !sortAsc
                            else { sortBy = opt; sortAsc = opt != TrackSort.BPM && opt != TrackSort.ENERGY && opt != TrackSort.DATE_ADDED }
                        }.padding(horizontal = 12.dp, vertical = 6.dp)) {
                            Text("${opt.label(s)}${if (sel) (if (sortAsc) " ↑" else " ↓") else ""}", color = if (sel) onAccentColor(accent) else rc.ink.copy(alpha = 0.84f), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
            if (!isLandDrill) {
                Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = { PlaybackRouter.playCollection(list, shuffle = false, label = drillCtxLabel); onOpenPlayer() }, enabled = list.isNotEmpty(), modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = accent)) { Text(if (en) "Play" else "Играть", color = onAccentColor(accent), fontWeight = FontWeight.Bold) }
                    OutlinedButton(onClick = { PlaybackRouter.playCollection(list, shuffle = true, label = drillCtxLabel); onOpenPlayer() }, enabled = list.isNotEmpty(), modifier = Modifier.weight(1f)) { IconShuffle(rc.ink, 15.dp); Spacer(Modifier.width(6.dp)); Text(if (en) "Shuffle" else "Микс", color = rc.ink, fontWeight = FontWeight.SemiBold) }
                }
            }
            if (list.isEmpty()) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(if (en) "No tracks in this list yet" else "В этом разделе пока пусто", color = rc.ink.copy(alpha = 0.52f), fontSize = 13.sp)
                        if (activeCustomPlaylist != null) {
                            Button(
                                onClick = { Haptics.tick(ctx, view); pickTracksForPlaylist = activeCustomPlaylist },
                                colors = ButtonDefaults.buttonColors(containerColor = accent)
                            ) { Text(if (en) "+ Add tracks" else "+ Добавить треки", color = onAccentColor(accent), fontWeight = FontWeight.Bold) }
                        }
                    }
                }
            } else {
                val isTop100 = curDrill is LibDrillDown.TracksHubView && curDrill.kind == TracksSmartKind.TOP_100
                ZoomableTracksList(
                    tracks = list,
                    currentId = st.current?.id,
                    favIds = favIds,
                    accent = accent,
                    stateKey = "lib_drill_$curDrill",
                    miniPad = miniPad,
                    labelForTrackIndex = { idx ->
                        val tr = list.getOrNull(idx)
                        if (tr == null) ""
                        else if (curDrill is LibDrillDown.TracksHubView) {
                            when (curDrill.kind) {
                                TracksSmartKind.ALL -> when (sortBy) {
                                    TrackSort.TITLE -> fastScrollLetter(tr.title)
                                    TrackSort.ARTIST -> fastScrollLetter(splitTrackArtists(tr.artist).first())
                                    TrackSort.BPM -> if (tr.bpm > 0f) "${tr.bpm.toInt()} BPM" else "—"
                                    TrackSort.ENERGY -> "${(tr.energy * 100).toInt()}%"
                                    TrackSort.DURATION -> fmtTime(tr.durationMs)
                                    TrackSort.DATE_ADDED -> fastScrollMonthYear(tr.dateAddedSec, en)
                                }
                                TracksSmartKind.NOT_PLAYED -> fastScrollLetter(tr.title)
                                TracksSmartKind.NEW -> fastScrollMonthYear(tr.dateAddedSec, en)
                                else -> "#${idx + 1}"
                            }
                        } else "#${idx + 1}"
                    },
                    onOpenTrack = { idx, tr -> openTrack(list, idx, tr, drillCtxLabel) },
                    onToggleFav = { FavoritesStore.toggle(it) },
                    onMore = { tr -> Haptics.tick(ctx, view); onOpenTrackMenu(tr, activeCustomPlaylist) },
                    playCountFor = { tr -> if (isTop100) (drillStats[tr.id]?.playCount ?: 0) else 0 },
                    modifier = Modifier.fillMaxWidth().weight(1f)
                )
            }
        } else {
            when (curCat) {
                LibCategory.HOME -> LibraryHomeContent(
                    st = st,
                    accent = accent,
                    favIds = favIds,
                    playlists = playlists,
                    moodMap = moodMap,
                    miniPad = miniPad,
                    onSelectCategory = { nextCat -> if (drill != null || cat != nextCat) { pushLibNav(); drill = null; cat = nextCat } },
                    onOpenDrill = { nextDrill -> if (drill != nextDrill) { pushLibNav(); drill = nextDrill } },
                    onPlayTrack = onPlayTrack,
                    onVibe = onVibe,
                    onOpenPlayer = onOpenPlayer
                )
                LibCategory.TRACKS -> {
                    val sortedAll by produceState(
                        initialValue = LibraryTabCache.sortedTracks.ifEmpty { st.allTracks },
                        keys = arrayOf(st.allTracks, sortBy, sortAsc)
                    ) {
                        val k = "${st.allTracks.size}|${st.allTracks.firstOrNull()?.id}|${st.allTracks.lastOrNull()?.id}|$sortBy|$sortAsc"
                        if (LibraryTabCache.sortedKey == k && LibraryTabCache.sortedTracks.isNotEmpty()) {
                            value = LibraryTabCache.sortedTracks
                        } else {
                            val res = withContext(Dispatchers.Default) {
                                smartTracksList(TracksSmartKind.ALL, st.allTracks, emptyMap(), sortBy, sortAsc)
                            }
                            LibraryTabCache.sortedKey = k
                            LibraryTabCache.sortedTracks = res
                            value = res
                        }
                    }
                    val zoomLevel by TrackZoomStore.levelState
                    LaunchedEffect(Unit) { TrackZoomStore.ensureInit(ctx) }
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 8.dp).tourTarget("lib_tracks_bar"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            items(TrackSort.entries, key = { it.name }) { opt ->
                                val sel = sortBy == opt
                                Box(
                                    Modifier.clip(RoundedCornerShape(50))
                                        .background(if (sel) accent else rc.ink.copy(alpha = 0.09f))
                                        .clickable {
                                            Haptics.tick(ctx, view)
                                            if (sortBy == opt) sortAsc = !sortAsc
                                            else { sortBy = opt; sortAsc = opt != TrackSort.BPM && opt != TrackSort.ENERGY && opt != TrackSort.DATE_ADDED }
                                        }
                                        .padding(horizontal = 11.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        "${opt.label(s)}${if (sel) (if (sortAsc) " ↑" else " ↓") else ""}",
                                        color = if (sel) onAccentColor(accent) else rc.ink.copy(alpha = 0.84f),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                        Box(
                            Modifier
                                .height(30.dp)
                                .clip(RoundedCornerShape(50))
                                .background(rc.ink.copy(alpha = 0.09f))
                                .border(0.6.dp, rc.cardBorder, RoundedCornerShape(50))
                                .clickable {
                                    Haptics.tick(ctx, view)
                                    val next = (zoomLevel + 1) % (TrackZoomStore.MAX_LEVEL + 1)
                                    TrackZoomStore.setLevel(ctx, next)
                                    AppToast.show(TrackZoomStore.label(next, en))
                                }
                                .padding(horizontal = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                IconGrid(accent, 13.dp)
                                Text(TrackZoomStore.shortBadge(zoomLevel), color = rc.ink.copy(alpha = 0.86f), fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Box(
                            Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(accent.copy(alpha = 0.18f))
                                .clickable(enabled = sortedAll.isNotEmpty()) {
                                    Haptics.snap(ctx, view)
                                    PlaybackRouter.playCollection(sortedAll, shuffle = true, label = "")
                                    onOpenPlayer()
                                },
                            contentAlignment = Alignment.Center
                        ) { IconShuffle(accent, 14.dp) }
                    }
                    if (sortedAll.isEmpty()) {
                        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                            Text(if (en) "No tracks found" else "Треки не найдены", color = rc.ink.copy(alpha = 0.52f), fontSize = 13.sp)
                        }
                    } else {
                        ZoomableTracksList(
                            tracks = sortedAll,
                            currentId = st.current?.id,
                            favIds = favIds,
                            accent = accent,
                            stateKey = "lib_all_tracks",
                            miniPad = miniPad,
                            labelForTrackIndex = { idx ->
                                val tr = sortedAll.getOrNull(idx)
                                if (tr == null) ""
                                else when (sortBy) {
                                    TrackSort.TITLE -> fastScrollLetter(tr.title)
                                    TrackSort.ARTIST -> fastScrollLetter(splitTrackArtists(tr.artist).first())
                                    TrackSort.BPM -> if (tr.bpm > 0f) "${tr.bpm.toInt()} BPM" else "—"
                                    TrackSort.ENERGY -> "${(tr.energy * 100).toInt()}%"
                                    TrackSort.DURATION -> fmtTime(tr.durationMs)
                                    TrackSort.DATE_ADDED -> fastScrollMonthYear(tr.dateAddedSec, en)
                                }
                            },
                            onOpenTrack = { idx, tr -> openTrack(sortedAll, idx, tr, "") },
                            onToggleFav = { FavoritesStore.toggle(it) },
                            onMore = { tr -> Haptics.tick(ctx, view); onOpenTrackMenu(tr, null) },
                            modifier = Modifier.fillMaxWidth().weight(1f)
                        )
                    }
                }
                LibCategory.PLAYLISTS -> {
                    Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = { Haptics.tick(ctx, view); showCreatePlaylist = true },
                            colors = ButtonDefaults.buttonColors(containerColor = accent),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.weight(1f).height(36.dp)
                        ) { Text(if (en) "+ New Playlist" else "+ Создать", color = onAccentColor(accent), fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1) }

                        Box {
                            OutlinedButton(
                                onClick = { Haptics.tick(ctx, view); showM3uMenu = true },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.height(36.dp)
                            ) { Text("+ .m3u8", color = rc.ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                            DropdownMenu(expanded = showM3uMenu, onDismissRequest = { showM3uMenu = false }, containerColor = rc.menuBg, shape = RoundedCornerShape(14.dp)) {
                                DropdownMenuItem(
                                    text = { Text(if (en) "Add .m3u8 folder" else "Подключить папку .m3u8", color = rc.ink, fontSize = 13.sp) },
                                    onClick = { showM3uMenu = false; onAddPlaylistFolder() }
                                )
                                DropdownMenuItem(
                                    text = { Text(if (en) "Add .m3u8 file" else "Добавить файл .m3u8", color = rc.ink, fontSize = 13.sp) },
                                    onClick = { showM3uMenu = false; onAddPlaylistFile() }
                                )
                                if (customPlCnt > 0) {
                                    DropdownMenuItem(
                                        text = { Text(if (en) "Reset linked .m3u8" else "Сбросить привязанные .m3u8", color = Color(0xFFF87171), fontSize = 12.5.sp) },
                                        onClick = {
                                            showM3uMenu = false
                                            PlaylistStore.clearCustomSources(ctx, st.allTracks)
                                            AppToast.show(if (en) "Linked .m3u8 cleared" else "Привязанные .m3u8 сброшены")
                                        }
                                    )
                                }
                            }
                        }

                        Box(Modifier.size(36.dp).clip(CircleShape).background(rc.ink.copy(alpha = 0.08f)).clickable { Haptics.tick(ctx, view); PlaylistStore.refresh(ctx, st.allTracks) }, contentAlignment = Alignment.Center) { IconRefresh(rc.ink.copy(alpha = 0.88f), 18.dp) }
                    }
                    val importerPl = remember { PluginManager.isMediaImporterInstalled() }
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 10.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(if (importerPl) accent.copy(alpha = 0.12f) else rc.cardBg)
                            .border(0.6.dp, if (importerPl) accent.copy(alpha = 0.40f) else rc.cardBorder, RoundedCornerShape(11.dp))
                            .clickable {
                                Haptics.tick(ctx, view)
                                val argb = android.graphics.Color.argb((accent.alpha * 255).toInt(), (accent.red * 255).toInt(), (accent.green * 255).toInt(), (accent.blue * 255).toInt())
                                PluginManager.launchMediaImporter(ctx, argb, rc.isLight, en)
                            }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (en) "Import playlist from streaming" else "Импорт плейлиста из сервисов",
                                color = if (importerPl) accent else rc.ink,
                                fontSize = 12.5.sp, fontWeight = FontWeight.Bold
                            )
                            Text(
                                if (importerPl) (if (en) "Spotify, YT Music, Deezer, SoundCloud, .csv" else "Spotify, YT Music, Deezer, SoundCloud, .csv")
                                else (if (en) "Requires Resona Library Importer plugin" else "Нужен плагин Resona Library Importer"),
                                color = rc.ink.copy(alpha = 0.56f), fontSize = 10.5.sp
                            )
                        }
                        Text("→", color = accent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    }
                    if (playlists.isEmpty()) {
                        Box(Modifier.fillMaxSize().padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                            Text(if (en) "Create your own playlist or import .m3u8 playlists" else "Создай свой плейлист кнопкой выше или импортируй .m3u8", color = rc.ink.copy(alpha = 0.56f), fontSize = 13.sp)
                        }
                    } else {
                        val groups = remember(playlists, tracksWord) {
                            playlists.map { pl ->
                                val cnt = if (!pl.isCustom && pl.totalEntries > pl.tracks.size) "${pl.tracks.size}/${pl.totalEntries}" else "${pl.tracks.size}"
                                GroupCardInfo(pl.id, pl.name, "$cnt $tracksWord · ${pl.sourceLabel}", pl.tracks)
                            }
                        }
                        GroupList(groups, accent, "lib_playlists") { pushLibNav(); drill = LibDrillDown.PlaylistView(it.key) }
                    }
                }
                LibCategory.ARTISTS -> {
                    val artGroups by produceState(initialValue = LibraryTabCache.artists, keys = arrayOf(st.allTracks, en)) {
                        val k = "${st.allTracks.size}|${st.allTracks.firstOrNull()?.id}|$en"
                        if (LibraryTabCache.artistsKey == k && LibraryTabCache.artists.isNotEmpty()) {
                            value = LibraryTabCache.artists
                        } else {
                            val res = withContext(Dispatchers.Default) {
                                val byKey = LinkedHashMap<String, MutableList<Track>>(); val names = HashMap<String, String>()
                                for (tr in st.allTracks) for (art in splitTrackArtists(tr.artist)) { val ak = art.lowercase(); names.putIfAbsent(ak, art); byKey.getOrPut(ak) { ArrayList() }.add(tr) }
                                byKey.map { (ak, l) -> val n = names[ak] ?: ak; GroupCardInfo(n, n, "${l.size} $tracksWord", l) }.sortedWith(compareByDescending<GroupCardInfo> { it.tracks.size }.thenBy { it.title.lowercase() })
                            }
                            LibraryTabCache.artistsKey = k; LibraryTabCache.artists = res; value = res
                        }
                    }
                    GroupList(artGroups, accent, "lib_artists", isArtist = true) { pushLibNav(); drill = LibDrillDown.ArtistView(it.key) }
                }
                LibCategory.ALBUMS -> {
                    val albGroups by produceState(initialValue = LibraryTabCache.albums, keys = arrayOf(st.allTracks, en)) {
                        val k = "${st.allTracks.size}|${st.allTracks.firstOrNull()?.id}|$en"
                        if (LibraryTabCache.albumsKey == k && LibraryTabCache.albums.isNotEmpty()) {
                            value = LibraryTabCache.albums
                        } else {
                            val res = withContext(Dispatchers.Default) {
                                val noAlb = if (en) "Single" else "Без альбома"; val byKey = LinkedHashMap<String, MutableList<Track>>(); val names = HashMap<String, String>()
                                for (tr in st.allTracks) { val raw = tr.album.trim(); val ak = raw.lowercase(); if (raw.isNotEmpty()) names.putIfAbsent(ak, raw); byKey.getOrPut(ak) { ArrayList() }.add(tr) }
                                byKey.map { (ak, l) ->
                                    val title = if (ak.isEmpty()) noAlb else (names[ak] ?: ak)
                                    val seenA = HashSet<String>(4); val topA = ArrayList<String>(4); var extraA = 0
                                    for (t in l) for (a in splitTrackArtists(t.artist)) {
                                        if (seenA.add(a.lowercase())) { if (topA.size < 3) topA.add(a) else extraA++ }
                                    }
                                    val artStr = if (extraA == 0) topA.joinToString(", ") else "${topA[0]}, ${topA[1]} +${extraA + 1}"
                                    GroupCardInfo(if (ak.isEmpty()) "" else title, title, if (ak.isEmpty()) "${l.size} $tracksWord" else "$artStr · ${l.size} $tracksWord", l)
                                }.sortedBy { it.title.lowercase() }
                            }
                            LibraryTabCache.albumsKey = k; LibraryTabCache.albums = res; value = res
                        }
                    }
                    GroupList(albGroups, accent, "lib_albums") { g -> pushLibNav(); drill = LibDrillDown.AlbumView(g.key, g.subtitle) }
                }
                LibCategory.GENRES -> {
                    LaunchedEffect(st.allTracks) { if (st.allTracks.isNotEmpty()) GenreStore.ensureResolved(ctx, st.allTracks) }
                    val untagged = if (en) "Untagged" else "Без жанра"
                    val groups by produceState(initialValue = LibraryTabCache.genres, keys = arrayOf(st.allTracks, genreMap, en)) {
                        val k = "${st.allTracks.size}|${genreMap.size}|$en"
                        if (LibraryTabCache.genresKey == k && LibraryTabCache.genres.isNotEmpty()) {
                            value = LibraryTabCache.genres
                        } else {
                            val res = withContext(Dispatchers.Default) {
                                val map = LinkedHashMap<String, MutableList<Track>>()
                                for (tr in st.allTracks) {
                                    val g = GenreStore.genreFor(tr, genreMap)
                                    map.getOrPut(g) { ArrayList() }.add(tr)
                                }
                                map.entries.map { (g, l) ->
                                    GroupCardInfo(g, if (g.isBlank()) untagged else GenreStore.displayGenre(g, en), "${l.size} $tracksWord", l)
                                }.sortedWith(compareBy<GroupCardInfo> { it.key.isEmpty() }.thenByDescending { it.tracks.size }.thenBy { it.title.lowercase() })
                            }
                            LibraryTabCache.genresKey = k; LibraryTabCache.genres = res; value = res
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (genreScan.isScanning) {
                                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = accent)
                                    val stg = genreScan.stage.takeIf { it.isNotBlank() }?.let { " (" + it + ")" }.orEmpty()
                                    Text(
                                        (if (en) "Detecting genres" else "Определяю жанры") + stg + ": " + genreScan.done + "/" + genreScan.total,
                                        color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis
                                    )
                                } else {
                                    IconGenreTag(accent, 15.dp)
                                    Text(
                                        groups.count { it.key.isNotEmpty() }.toString() + (if (en) " genres · Tags, MusicBrainz & AI" else " жанров · Теги, MusicBrainz и AI"),
                                        color = rc.ink.copy(alpha = 0.62f), fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (genreScan.lastError.isNotBlank()) {
                                Text(genreScan.lastError, color = Color(0xFFF87171), fontSize = 10.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Box(
                            Modifier.size(34.dp).clip(CircleShape).background(rc.ink.copy(alpha = 0.08f)).clickable {
                                Haptics.tick(ctx, view)
                                if (genreScan.isScanning) GenreStore.stopScan()
                                else GenreStore.ensureResolved(ctx, st.allTracks, force = true)
                            },
                            contentAlignment = Alignment.Center
                        ) {
                            if (genreScan.isScanning) IconClose(Color(0xFFF87171), 14.dp)
                            else IconRefresh(rc.ink.copy(alpha = 0.88f), 17.dp)
                        }
                    }
                    GroupList(groups, accent, "lib_genres") { pushLibNav(); drill = LibDrillDown.GenreView(it.key) }
                }
                LibCategory.FOLDERS -> {
                    val fldGroups by produceState(initialValue = LibraryTabCache.folders, keys = arrayOf(st.allTracks, s.internalStorage, tracksWord)) {
                        val k = "${st.allTracks.size}|${s.internalStorage}|$tracksWord"
                        if (LibraryTabCache.foldersKey == k && LibraryTabCache.folders.isNotEmpty()) {
                            value = LibraryTabCache.folders
                        } else {
                            val res = withContext(Dispatchers.Default) {
                                st.allTracks.groupBy { it.folderPath }.map { (fp, l) ->
                                    val title = fp.ifBlank { s.internalStorage }.substringAfterLast('/')
                                    val sub = if (fp.isBlank()) "${l.size} $tracksWord" else "${l.size} $tracksWord · $fp"
                                    GroupCardInfo(fp, title, sub, l)
                                }.sortedByDescending { it.tracks.size }
                            }
                            LibraryTabCache.foldersKey = k; LibraryTabCache.folders = res; value = res
                        }
                    }
                    GroupList(fldGroups, accent, "lib_folders") { pushLibNav(); drill = LibDrillDown.FolderView(it.key) }
                }
                LibCategory.FAVORITES -> {
                    val favList = remember(st.allTracks, favIds) { st.allTracks.filter { it.id in favIds } }
                    val favCtx = if (en) "Favorites" else "Избранное"
                    if (favList.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(if (en) "Tap the heart on any track to save it here" else "Нажми сердечко на треке, чтобы добавить сюда", color = rc.ink.copy(alpha = 0.55f), fontSize = 13.sp) }
                    else {
                        ZoomableTracksList(
                            tracks = favList,
                            currentId = st.current?.id,
                            favIds = favIds,
                            accent = accent,
                            stateKey = "lib_favs",
                            miniPad = miniPad,
                            labelForTrackIndex = { idx -> "#${idx + 1}" },
                            onOpenTrack = { idx, tr -> openTrack(favList, idx, tr, favCtx) },
                            onToggleFav = { FavoritesStore.toggle(it) },
                            onMore = { tr -> Haptics.tick(ctx, view); onOpenTrackMenu(tr, null) },
                            modifier = Modifier.fillMaxWidth().weight(1f)
                        )
                    }
                }
                LibCategory.STATS -> LocalStatsScreenContent(
                    st = st,
                    accent = accent,
                    scrollable = true,
                    onPlayTrack = { tr -> onPlayTrack(tr); onOpenPlayer() }
                )
            }
            }
            }
        }
    }

    if (showCreatePlaylist) {
        PlaylistNameDialog(
            title = if (en) "New Playlist" else "Новый плейлист",
            initialName = "",
            confirmLabel = if (en) "Create" else "Создать",
            accent = accent,
            onConfirm = { name ->
                val created = PlaylistStore.createCustomPlaylist(ctx, name, emptyList(), st.allTracks)
                showCreatePlaylist = false
                if (created != null) {
                    AppToast.show(if (en) "Created «${created.name}»" else "Создан «${created.name}»")
                    pushLibNav()
                    cat = LibCategory.PLAYLISTS
                    drill = LibDrillDown.PlaylistView(created.id)
                }
            },
            onDismiss = { showCreatePlaylist = false }
        )
    }

    renameTarget?.let { pl ->
        PlaylistNameDialog(
            title = if (en) "Rename Playlist" else "Переименовать",
            initialName = pl.name,
            confirmLabel = if (en) "Save" else "Сохранить",
            accent = accent,
            onConfirm = { newName ->
                if (PlaylistStore.renameCustomPlaylist(ctx, pl.id, newName, st.allTracks)) {
                    AppToast.show(if (en) "Renamed to «$newName»" else "Переименовано в «$newName»")
                }
                renameTarget = null
            },
            onDismiss = { renameTarget = null }
        )
    }

    deleteTarget?.let { pl ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            containerColor = rc.dialogBg,
            titleContentColor = rc.ink,
            textContentColor = rc.ink.copy(alpha = 0.8f),
            title = { Text(if (en) "Delete playlist?" else "Удалить плейлист?", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
            text = { Text("«${pl.name}»") },
            confirmButton = {
                TextButton(onClick = {
                    Haptics.snap(ctx, view)
                    PlaylistStore.deleteCustomPlaylist(ctx, pl.id, st.allTracks)
                    if ((drill as? LibDrillDown.PlaylistView)?.id == pl.id) drill = null
                    AppToast.show(if (en) "Deleted «${pl.name}»" else "Удалён «${pl.name}»")
                    deleteTarget = null
                }) { Text(if (en) "Delete" else "Удалить", color = Color(0xFFF87171), fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text(if (en) "Cancel" else "Отмена", color = rc.ink.copy(alpha = 0.7f)) }
            }
        )
    }

    pickTracksForPlaylist?.let { pl ->
        PickTracksForPlaylistSheet(
            playlist = pl,
            allTracks = st.allTracks,
            accent = accent,
            onAddSelected = { selected ->
                val added = PlaylistStore.addTracksToCustomPlaylist(ctx, pl.id, selected, st.allTracks)
                if (added > 0) AppToast.show(if (en) "Added $added tracks" else "Добавлено треков: $added")
                pickTracksForPlaylist = null
            },
            onDismiss = { pickTracksForPlaylist = null }
        )
    }
}

@Composable
internal fun PlaylistNameDialog(
    title: String,
    initialName: String,
    confirmLabel: String,
    accent: Color,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    var name by remember(initialName) { mutableStateOf(initialName) }
    val focusReq = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(80); runCatching { focusReq.requestFocus() } }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = rc.dialogBg,
        titleContentColor = rc.ink,
        textContentColor = rc.ink,
        title = { Text(title, fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { if (it.length <= 48) name = it },
                placeholder = { Text(if (en) "Playlist name..." else "Название плейлиста...", color = rc.ink.copy(alpha = 0.4f)) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = accent, unfocusedBorderColor = rc.ink.copy(alpha = 0.22f),
                    focusedTextColor = rc.ink, unfocusedTextColor = rc.ink, cursorColor = accent
                ),
                modifier = Modifier.fillMaxWidth().focusRequester(focusReq)
            )
        },
        confirmButton = {
            Button(
                onClick = { if (name.isNotBlank()) { Haptics.snap(ctx, view); onConfirm(name.trim()) } },
                enabled = name.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = accent)
            ) { Text(confirmLabel, color = onAccentColor(accent), fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(if (en) "Cancel" else "Отмена", color = rc.ink.copy(alpha = 0.7f)) }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToPlaylistSheet(
    track: Track,
    allTracks: List<Track>,
    accent: Color,
    onDismiss: () -> Unit
) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val playlists by PlaylistStore.playlists.collectAsState()
    val customOnly = remember(playlists) { playlists.filter { it.isCustom } }
    var showCreate by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = rc.dialogBg,
        contentColor = rc.ink
    ) {
        BindWindowVolumeKeys(accent = accent)
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 22.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (en) "Add to playlist" else "Добавить в плейлист", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Text("${track.artist} — ${track.title}", color = rc.ink.copy(alpha = 0.58f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)

            Button(
                onClick = { Haptics.tick(ctx, view); showCreate = true },
                colors = ButtonDefaults.buttonColors(containerColor = accent),
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (en) "+ Create new playlist" else "+ Новый плейлист", color = onAccentColor(accent), fontWeight = FontWeight.Bold) }

            if (customOnly.isEmpty()) {
                Text(
                    if (en) "No custom playlists yet — create one above" else "Своих плейлистов пока нет — создай выше",
                    color = rc.ink.copy(alpha = 0.50f), fontSize = 12.5.sp, modifier = Modifier.padding(vertical = 8.dp)
                )
            } else {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(customOnly, key = { it.id }) { pl ->
                        val hasTrack = pl.tracks.any { it.id == track.id }
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                .background(if (hasTrack) accent.copy(alpha = 0.16f) else rc.ink.copy(alpha = 0.05f))
                                .border(0.6.dp, if (hasTrack) accent.copy(alpha = 0.45f) else rc.ink.copy(alpha = 0.09f), RoundedCornerShape(12.dp))
                                .clickable {
                                    Haptics.tick(ctx, view)
                                    if (hasTrack) {
                                        PlaylistStore.removeTrackFromCustomPlaylist(ctx, pl.id, track.id, allTracks)
                                        AppToast.show(if (en) "Removed from «${pl.name}»" else "Убрано из «${pl.name}»")
                                    } else {
                                        PlaylistStore.addTrackToCustomPlaylist(ctx, pl.id, track, allTracks)
                                        AppToast.show(if (en) "Added to «${pl.name}»" else "Добавлено в «${pl.name}»")
                                        onDismiss()
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val first = pl.tracks.firstOrNull()
                            if (first != null) TrackThumb(first, accent, 38.dp)
                            else Box(Modifier.size(38.dp).clip(RoundedCornerShape(9.dp)).background(accent.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) { IconMusicNote(accent, 16.dp) }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(pl.name, color = rc.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${pl.tracks.size} ${if (en) "tracks" else "треков"}", color = rc.ink.copy(alpha = 0.55f), fontSize = 11.5.sp)
                            }
                            if (hasTrack) IconCheck(accent, 16.dp)
                        }
                    }
                }
            }
        }
    }

    if (showCreate) {
        PlaylistNameDialog(
            title = if (en) "New Playlist" else "Новый плейлист",
            initialName = "",
            confirmLabel = if (en) "Create & Add" else "Создать",
            accent = accent,
            onConfirm = { name ->
                val created = PlaylistStore.createCustomPlaylist(ctx, name, listOf(track), allTracks)
                showCreate = false
                if (created != null) {
                    AppToast.show(if (en) "Added to «${created.name}»" else "Добавлено в «${created.name}»")
                    onDismiss()
                }
            },
            onDismiss = { showCreate = false }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PickTracksForPlaylistSheet(
    playlist: UserPlaylist,
    allTracks: List<Track>,
    accent: Color,
    onAddSelected: (List<Track>) -> Unit,
    onDismiss: () -> Unit
) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    var q by remember { mutableStateOf("") }
    val existingIds = remember(playlist.tracks) { playlist.tracks.mapTo(HashSet()) { it.id } }
    var selectedIds by remember { mutableStateOf(setOf<Long>()) }
    val available = remember(allTracks, existingIds, q) {
        val clean = q.trim()
        allTracks.filter { t ->
            t.id !in existingIds && (clean.isEmpty() || t.title.contains(clean, true) || t.artist.contains(clean, true) || t.album.contains(clean, true))
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = rc.sheetBg,
        contentColor = rc.ink
    ) {
        BindWindowVolumeKeys(accent = accent)
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.84f).navigationBarsPadding().padding(horizontal = 18.dp).padding(bottom = 16.dp)) {
            Text(if (en) "Add tracks to «${playlist.name}»" else "Добавить в «${playlist.name}»", fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = q, onValueChange = { q = it },
                placeholder = { Text(if (en) "Search track, artist or album..." else "Поиск трека, артиста, альбома...", color = rc.ink.copy(alpha = 0.45f), fontSize = 13.5.sp) },
                singleLine = true, shape = RoundedCornerShape(12.dp),
                trailingIcon = { if (q.isNotEmpty()) IconButton(onClick = { q = "" }) { IconClose(rc.ink.copy(alpha = 0.7f), 15.dp) } },
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = accent, unfocusedBorderColor = rc.ink.copy(alpha = 0.18f), focusedTextColor = rc.ink, unfocusedTextColor = rc.ink, cursorColor = accent),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(10.dp))
            val pickListState = rememberLazyListState()
            Box(Modifier.fillMaxWidth().weight(1f)) {
            LazyColumn(Modifier.fillMaxSize().padding(end = 9.dp), state = pickListState, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(available, key = { it.id }) { tr ->
                    val checked = tr.id in selectedIds
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp))
                            .background(if (checked) accent.copy(alpha = 0.15f) else rc.ink.copy(alpha = 0.04f))
                            .clickable {
                                Haptics.tick(ctx, view)
                                selectedIds = if (checked) selectedIds - tr.id else selectedIds + tr.id
                            }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = checked, onCheckedChange = null,
                            colors = CheckboxDefaults.colors(checkedColor = accent, checkmarkColor = onAccentColor(accent), uncheckedColor = rc.ink.copy(alpha = 0.45f))
                        )
                        Spacer(Modifier.width(8.dp))
                        TrackThumb(tr, accent, 38.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(tr.title, color = rc.ink, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(tr.artist, color = rc.ink.copy(alpha = 0.56f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            LazyListFastScrollbar(
                state = pickListState,
                itemCount = available.size,
                accent = accent,
                labelForIndex = { idx -> available.getOrNull(idx)?.let { fastScrollLetter(it.title) } ?: "" }
            )
            }
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = {
                    Haptics.snap(ctx, view)
                    val picked = allTracks.filter { it.id in selectedIds }
                    onAddSelected(picked)
                },
                enabled = selectedIds.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = accent),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    if (en) "Add (${selectedIds.size})" else "Добавить (${selectedIds.size})",
                    color = onAccentColor(accent), fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun LibraryGroupRowCard(g: GroupCardInfo, isArtist: Boolean, accent: Color, modifier: Modifier, onClick: (GroupCardInfo) -> Unit) {
    val rc = LocalResonaColors.current
    val first = g.tracks.firstOrNull()
    Row(modifier.clip(RoundedCornerShape(12.dp)).background(rc.cardBg).border(0.5.dp, rc.cardBorder, RoundedCornerShape(12.dp)).clickable { onClick(g) }.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (isArtist) ArtistAvatarThumb(g.title, first, accent, 44.dp)
        else if (first != null) TrackThumb(first, accent, 44.dp)
        else Box(Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(accent.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) { IconMusicNote(accent, 18.dp) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(g.title, color = rc.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(g.subtitle, color = rc.ink.copy(alpha = 0.56f), fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconChevronRight(rc.ink.copy(alpha = 0.45f), 16.dp)
    }
}

@Composable
private fun GroupList(groups: List<GroupCardInfo>, accent: Color, stateKey: String, isArtist: Boolean = false, onClick: (GroupCardInfo) -> Unit) {
    val rc = LocalResonaColors.current
    val isLand = isLandscapeLayout()
    val groupListState = rememberSessionLazyListState(stateKey)
    val miniPad = LocalMiniPlayerBottomInset.current
    val rowCount = if (isLand) (groups.size + 1) / 2 else groups.size
    val chunkedGroups = remember(groups) { groups.chunked(2) }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().padding(end = 9.dp), state = groupListState, contentPadding = PaddingValues(bottom = 10.dp + miniPad), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (isLand) {
                items(chunkedGroups, key = { it.first().key }, contentType = { "group_pair" }) { pair ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        LibraryGroupRowCard(pair[0], isArtist, accent, Modifier.weight(1f), onClick)
                        if (pair.size > 1) LibraryGroupRowCard(pair[1], isArtist, accent, Modifier.weight(1f), onClick)
                        else Spacer(Modifier.weight(1f))
                    }
                }
            } else {
                items(groups, key = { it.key }, contentType = { "group" }) { g ->
                    LibraryGroupRowCard(g, isArtist, accent, Modifier.fillMaxWidth(), onClick)
                }
            }
        }
        LazyListFastScrollbar(
            state = groupListState,
            itemCount = rowCount,
            accent = accent,
            modifier = Modifier.padding(bottom = miniPad),
            labelForIndex = { rowIdx ->
                val gIdx = if (isLand) (rowIdx * 2).coerceAtMost((groups.size - 1).coerceAtLeast(0)) else rowIdx
                val g = groups.getOrNull(gIdx)
                if (g == null) ""
                else if (stateKey == "lib_albums") fastScrollLetter(g.title)
                else if (stateKey == "lib_artists" || stateKey == "lib_genres" || stateKey == "lib_folders") "${g.tracks.size}"
                else "#${gIdx + 1}"
            }
        )
    }
}

@Composable
internal fun TrackListRow(tr: Track, isCur: Boolean, isFav: Boolean, accent: Color, onPlay: () -> Unit, onToggleFav: () -> Unit, onMore: () -> Unit, playCount: Int = 0) {
    val rc = LocalResonaColors.current
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (isCur) accent.copy(alpha = 0.16f) else rc.cardBg).clickable { onPlay() }.padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        TrackThumb(tr, accent, 44.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f).padding(end = 4.dp)) {
            Text(tr.title, color = if (isCur) accent else rc.ink, fontSize = 14.sp, fontWeight = if (isCur) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val subLine = remember(tr.artist, tr.durationMs, tr.bpm, tr.key) { trackSubLine(tr) }
            Text(subLine, color = rc.ink.copy(alpha = 0.58f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (playCount > 0) {
            Row(
                modifier = Modifier
                    .padding(end = 4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(accent.copy(alpha = 0.14f))
                    .border(0.6.dp, accent.copy(alpha = 0.34f), RoundedCornerShape(50))
                    .padding(horizontal = 7.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                IconPlay(accent, 9.dp)
                Text("$playCount", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
        Box(Modifier.size(34.dp).clip(CircleShape).clickable { onToggleFav() }, contentAlignment = Alignment.Center) { IconHeart(if (isFav) Color(0xFFF43F5E) else rc.ink.copy(alpha = 0.55f), filled = isFav, size = 17.dp) }
        Box(Modifier.size(34.dp).clip(CircleShape).clickable { onMore() }, contentAlignment = Alignment.Center) { IconMoreVert(rc.ink.copy(alpha = 0.72f), 17.dp) }
    }
}

@Composable
fun SearchScreenContent(
    allTracks: List<Track>, currentId: Long?, accent: Color,
    onPlayTrack: (Track) -> Unit, onEnqueueNext: (Track) -> Unit, onOpenPlayer: () -> Unit,
    onOpenArtist: (String) -> Unit = {},
    onOpenAlbum: (String, String) -> Unit = { _, _ -> },
    onOpenTrackMenu: (Track) -> Unit = {}
) {
    val rc = LocalResonaColors.current
    val s = LocalStrings.current; val en = s.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    val keyboard = LocalSoftwareKeyboardController.current
    val th by ThemeStore.config.collectAsState()
    val favIds by FavoritesStore.ids.collectAsState()
    val genreMap by GenreStore.artistGenres.collectAsState()
    var query by UiSessionState.searchQueryState
    var smartFilter by UiSessionState.searchFilterState
    val focusReq = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (query.isEmpty()) { delay(140); runCatching { focusReq.requestFocus() } } }

    var listBottomInRoot by remember { mutableFloatStateOf(0f) }
    val imeBottomPx = WindowInsets.ime.getBottom(density)
    val extraImePadDp = if (imeBottomPx <= 0 || listBottomInRoot <= 0f) 0.dp else {
        val belowListPx = (view.height - listBottomInRoot).coerceAtLeast(0f)
        val overlapPx = (imeBottomPx - belowListPx).coerceAtLeast(0f)
        with(density) { overlapPx.toDp() }
    }

    var debouncedQuery by remember { mutableStateOf(query.trim()) }
    LaunchedEffect(query) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) debouncedQuery = ""
        else {
            delay(90L)
            debouncedQuery = trimmed
        }
    }
    val q = debouncedQuery
    val tracksWord = if (en) "tracks" else "треков"
    val searchState by produceState(
        initialValue = Triple(
            if (q.isEmpty() && smartFilter == null) allTracks.take(80) else emptyList<Track>(),
            emptyList<Triple<String, Track, Int>>(),
            emptyList<Triple<String, String, Track>>()
        ),
        keys = arrayOf(q, smartFilter, allTracks, favIds, genreMap, en)
    ) {
        value = withContext(Dispatchers.Default) {
            val fTracks = allTracks.filter { t ->
                val matchChip = when (smartFilter) { "fav" -> t.id in favIds; "dnb" -> t.bpm >= 160f; "chill" -> t.energy < 0.45f; "drive" -> t.energy >= 0.68f; else -> true }
                val g = GenreStore.genreFor(t, genreMap)
                val gDisp = if (g.isNotEmpty()) GenreStore.displayGenre(g, en) else ""
                val matchQ = q.isEmpty() || t.title.contains(q, true) || t.artist.contains(q, true) || t.album.contains(q, true) || t.fileName.contains(q, true) || (g.isNotEmpty() && (g.contains(q, true) || gDisp.contains(q, true))) || (t.key.isNotEmpty() && t.key.contains(q, true)) || (t.bpm > 0f && t.bpm.toInt().toString().contains(q))
                matchChip && matchQ
            }
            val mArtists = if (q.isEmpty()) emptyList() else {
                val map = LinkedHashMap<String, Triple<String, Track, Int>>()
                for (t in allTracks) {
                    for (art in splitTrackArtists(t.artist)) {
                        if (art.equals("Unknown", true)) continue
                        val match = if (q.length >= 2) art.contains(q, true) else art.equals(q, true)
                        if (!match) continue
                        val k = art.lowercase()
                        val prev = map[k]
                        map[k] = if (prev == null) Triple(art, t, 1) else prev.copy(third = prev.third + 1)
                    }
                }
                map.values.sortedWith(compareByDescending<Triple<String, Track, Int>> { it.first.equals(q, true) }.thenByDescending { it.third }).take(10)
            }
            val mAlbums = if (q.length < 2) emptyList() else {
                val map = LinkedHashMap<String, MutableList<Track>>()
                val canon = HashMap<String, String>()
                for (t in allTracks) {
                    val raw = t.album.trim()
                    if (raw.isEmpty() || !raw.contains(q, true)) continue
                    val k = raw.lowercase()
                    canon.putIfAbsent(k, raw)
                    map.getOrPut(k) { ArrayList() }.add(t)
                }
                map.entries.take(10).map { (k, list) ->
                    val name = canon[k] ?: k
                    val arts = list.flatMap { splitTrackArtists(it.artist) }.distinctBy { it.lowercase() }
                    val artStr = if (arts.size <= 2) arts.joinToString(", ") else arts.take(2).joinToString(", ") + " +${arts.size - 2}"
                    Triple(name, "$artStr · ${list.size} $tracksWord", list.first())
                }
            }
            Triple(fTracks, mArtists, mAlbums)
        }
    }
    val (filteredTracks, matchedArtists, matchedAlbums) = searchState

    Column(Modifier.fillMaxSize().background(rc.surface.copy(alpha = if (rc.isLight) (if (th.bottomGradStrength > 0 && th.bottomGradForLists) 0.78f else 0.93f) else if (th.bottomGradStrength > 0 && th.bottomGradForLists) 0.46f else 0.74f)).statusBarsPadding().padding(horizontal = 16.dp).padding(top = 12.dp, bottom = 6.dp)) {
        OutlinedTextField(
            value = query, onValueChange = { query = it },
            placeholder = { Text(s.searchPlaceholder, color = rc.ink.copy(alpha = 0.45f), fontSize = 14.sp) },
            singleLine = true, shape = RoundedCornerShape(14.dp),
            trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { IconClose(rc.ink.copy(alpha = 0.7f), 16.dp) } },
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = accent, unfocusedBorderColor = rc.ink.copy(alpha = 0.2f), focusedTextColor = rc.ink, unfocusedTextColor = rc.ink, cursorColor = accent, focusedContainerColor = rc.ink.copy(alpha = 0.07f), unfocusedContainerColor = rc.ink.copy(alpha = 0.05f)),
            modifier = Modifier.fillMaxWidth().focusRequester(focusReq)
        )
        Spacer(Modifier.height(8.dp))
        val chips = listOf("fav" to (if (en) "Favorites" else "Избранное"), "dnb" to "160+ BPM", "chill" to (if (en) "Chill" else "Чилл"), "drive" to (if (en) "High Energy" else "Драйв"))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
            items(chips, key = { it.first }) { (code, lbl) ->
                val sel = smartFilter == code
                Box(Modifier.clip(RoundedCornerShape(50)).background(if (sel) accent else rc.ink.copy(alpha = 0.08f)).clickable { smartFilter = if (sel) null else code }.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Text(lbl, color = if (sel) onAccentColor(accent) else rc.ink.copy(alpha = 0.85f), fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        val searchListState = rememberSessionLazyListState("search_list")
        val miniPad = LocalMiniPlayerBottomInset.current
        val shownList = if (q.isBlank() && smartFilter == null) filteredTracks.take(80) else filteredTracks
        val searchHeaderCount = (if (matchedArtists.isNotEmpty()) 2 else 0) + (if (matchedAlbums.isNotEmpty()) 2 else 0) + 1
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .onGloballyPositioned { coords ->
                    if (coords.isAttached) listBottomInRoot = coords.boundsInRoot().bottom
                }
        ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(end = 9.dp),
            state = searchListState,
            contentPadding = PaddingValues(bottom = 10.dp + extraImePadDp + miniPad),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (matchedArtists.isNotEmpty()) {
                item(key = "hdr_art") { Text(if (en) "Artists" else "Артисты", color = rc.ink.copy(alpha = 0.55f), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 4.dp)) }
                item(key = "row_art") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                        items(matchedArtists, key = { "a_${it.first}" }) { (artName, sample, cnt) ->
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(rc.ink.copy(alpha = 0.06f))
                                    .border(0.6.dp, rc.ink.copy(alpha = 0.10f), RoundedCornerShape(12.dp))
                                    .clickable {
                                        Haptics.tick(ctx, view)
                                        keyboard?.hide()
                                        onOpenArtist(artName)
                                    }
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                ArtistAvatarThumb(artName, sample, accent, 32.dp)
                                Column {
                                    Text(artName, color = rc.ink, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                    Text("$cnt $tracksWord", color = rc.ink.copy(alpha = 0.52f), fontSize = 10.sp, maxLines = 1)
                                }
                                IconChevronRight(rc.ink.copy(alpha = 0.45f), 13.dp)
                            }
                        }
                    }
                }
            }
            if (matchedAlbums.isNotEmpty()) {
                item(key = "hdr_alb") { Text(if (en) "Albums" else "Альбомы", color = rc.ink.copy(alpha = 0.55f), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 4.dp)) }
                item(key = "row_alb") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                        items(matchedAlbums, key = { "al_${it.first}" }) { (albName, albSub, sample) ->
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(rc.ink.copy(alpha = 0.06f))
                                    .border(0.6.dp, rc.ink.copy(alpha = 0.10f), RoundedCornerShape(12.dp))
                                    .clickable {
                                        Haptics.tick(ctx, view)
                                        keyboard?.hide()
                                        onOpenAlbum(albName, albSub)
                                    }
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                TrackThumb(sample, accent, 32.dp)
                                Column(Modifier.widthIn(max = 170.dp)) {
                                    Text(albName, color = rc.ink, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(albSub, color = rc.ink.copy(alpha = 0.52f), fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                IconChevronRight(rc.ink.copy(alpha = 0.45f), 13.dp)
                            }
                        }
                    }
                }
            }
            item(key = "cnt_hdr") { Text(if (q.isBlank() && smartFilter == null) String.format(s.quickPickTotal, allTracks.size) else String.format(s.foundCount, filteredTracks.size), color = rc.ink.copy(alpha = 0.55f), fontSize = 11.sp, modifier = Modifier.padding(vertical = 2.dp)) }
            items(shownList, key = { it.id }, contentType = { "track" }) { tr ->
                val isCur = tr.id == currentId
                TrackListRow(
                    tr, isCur, tr.id in favIds, accent,
                    { keyboard?.hide(); if (isCur) onOpenPlayer() else onPlayTrack(tr) },
                    { FavoritesStore.toggle(tr.id) },
                    { Haptics.tick(ctx, view); keyboard?.hide(); onOpenTrackMenu(tr) }
                )
            }
        }
        LazyListFastScrollbar(
            state = searchListState,
            itemCount = searchHeaderCount + shownList.size,
            accent = accent,
            modifier = Modifier.padding(bottom = miniPad),
            labelForIndex = { idx ->
                val ti = idx - searchHeaderCount
                if (ti in shownList.indices) "#${ti + 1}" else ""
            }
        )
        }
    }
}
