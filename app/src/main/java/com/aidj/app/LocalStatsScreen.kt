package com.aidj.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private enum class LocalChartModal { ARTISTS, ALBUMS, TRACKS }

@Composable
fun LocalStatsScreenContent(
    st: DjUiState,
    accent: Color,
    scrollable: Boolean = true,
    onPlayTrack: (Track) -> Unit
) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val allEvents by LocalStatsStore.events.collectAsState()
    val genreMap by GenreStore.artistGenres.collectAsState()

    var range by remember { mutableStateOf(LocalStatsRange.MONTH) }
    var activeTab by remember { mutableIntStateOf(0) } // 0 = Overview, 1 = Chronology
    var modalKind by remember { mutableStateOf<LocalChartModal?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    val lookup = remember(st.allTracks) { LocalLibLookup(st.allTracks) }
    val byId = remember(st.allTracks) { st.allTracks.associateBy { it.id } }
    val emptySnap = remember(range) {
        LocalStatsSnapshot(
            range = range, events = emptyList(), totalPlays = 0, totalListenedMs = 0L,
            uniqueTracks = 0, uniqueArtists = 0, uniqueAlbums = 0,
            topArtists = emptyList(), topAlbums = emptyList(), topTracks = emptyList(),
            activity = emptyList(), genres = emptyList(), avgBpm = 0f, favBpmRange = "—",
            bpmZones = emptyList(), hourlyCounts = List(24) { 0 }, peakHour = 0,
            chronotypeRu = "—", chronotypeEn = "—", topKeys = emptyList()
        )
    }
    val snap by produceState(
        initialValue = emptySnap,
        keys = arrayOf(allEvents, range, st.allTracks, genreMap, en)
    ) {
        value = withContext(Dispatchers.Default) {
            LocalStatsStore.computeSnapshot(allEvents, range, st.allTracks, genreMap, en)
        }
    }
    val recap by produceState<MonthlyRecap?>(
        initialValue = null,
        keys = arrayOf(allEvents, st.allTracks, genreMap, en)
    ) {
        value = withContext(Dispatchers.Default) {
            LocalStatsStore.computeMonthlyRecap(allEvents, st.allTracks, genreMap, en)
        }
    }

    val containerMod = if (scrollable) {
        Modifier.fillMaxSize().verticalScroll(rememberSessionScrollState("local_stats"))
            .padding(bottom = 16.dp + LocalMiniPlayerBottomInset.current)
    } else {
        Modifier.fillMaxWidth()
    }

    Column(containerMod, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Period filter chips
        LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
            items(LocalStatsRange.entries, key = { it.name }) { r ->
                val sel = range == r
                Box(
                    Modifier.clip(RoundedCornerShape(50))
                        .background(if (sel) accent else Color.White.copy(alpha = 0.07f))
                        .border(0.6.dp, if (sel) accent else Color.White.copy(alpha = 0.12f), RoundedCornerShape(50))
                        .clickable { Haptics.tick(ctx, view); range = r }
                        .padding(horizontal = 13.dp, vertical = 7.dp)
                ) {
                    Text(
                        if (en) r.en else r.ru,
                        color = if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.88f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // Overview vs Chronology switcher
        SegmentedChoice(
            options = listOf(
                0 to (if (en) "Overview & Charts" else "Обзор и графики"),
                1 to (if (en) "History (${snap.totalPlays})" else "Хронология (${snap.totalPlays})")
            ),
            selected = activeTab,
            accent = accent
        ) { p -> Haptics.tick(ctx, view); activeTab = p }

        if (allEvents.isEmpty()) {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(Color.White.copy(alpha = 0.045f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 18.dp, vertical = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconEqBars(accent, 28.dp)
                Text(
                    if (en) "Offline stats are ready" else "Локальная статистика готова",
                    color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold
                )
                Text(
                    if (en) "Listen to tracks in Resona — history, charts, BPM zones, peak hours and monthly recaps are saved locally with no internet or tokens."
                    else "Просто слушай музыку в Resona — хронология, чарты, любимый BPM, пиковые часы и итоги месяца копятся локально без токенов и интернета.",
                    color = Color.White.copy(alpha = 0.60f), fontSize = 12.5.sp, lineHeight = 18.sp
                )
            }
        } else {
            AnimatedContent(
                targetState = activeTab,
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                label = "localStatsTab"
            ) { tab ->
                if (tab == 0) {
                    LocalStatsOverview(
                        snap = snap,
                        recap = recap,
                        byId = byId,
                        lookup = lookup,
                        accent = accent,
                        onOpenModal = { modalKind = it },
                        onPlayTrack = onPlayTrack,
                        onRequestClear = { confirmClear = true }
                    )
                } else {
                    LocalStatsHistoryTab(
                        events = snap.events,
                        byId = byId,
                        lookup = lookup,
                        accent = accent,
                        onPlayTrack = onPlayTrack
                    )
                }
            }
        }
    }

    modalKind?.let { kind ->
        LocalFullChartDialog(
            kind = kind,
            snap = snap,
            byId = byId,
            lookup = lookup,
            accent = accent,
            onPlayTrack = onPlayTrack,
            onDismiss = { modalKind = null }
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = Color(0xFF141824),
            titleContentColor = Color.White,
            textContentColor = Color.White.copy(alpha = 0.8f),
            title = { Text(if (en) "Clear local history?" else "Очистить историю?", fontWeight = FontWeight.Bold) },
            text = { Text(if (en) "All local listening history entries will be removed." else "Все записи локального журнала прослушиваний будут удалены.") },
            confirmButton = {
                TextButton(onClick = {
                    Haptics.snap(ctx, view)
                    LocalStatsStore.clearHistory(ctx)
                    confirmClear = false
                    AppToast.show(if (en) "History cleared" else "История очищена")
                }) { Text(if (en) "Clear" else "Очистить", color = Color(0xFFF87171), fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text(if (en) "Cancel" else "Отмена", color = Color.White.copy(alpha = 0.7f)) }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocalStatsOverview(
    snap: LocalStatsSnapshot,
    recap: MonthlyRecap?,
    byId: Map<Long, Track>,
    lookup: LocalLibLookup,
    accent: Color,
    onOpenModal: (LocalChartModal) -> Unit,
    onPlayTrack: (Track) -> Unit,
    onRequestClear: () -> Unit
) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val isLand = isLandscapeLayout()
    val playsWord = if (en) "plays" else "раз"

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 1. KPI Summary Row
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KpiStatCard(
                value = formatHoursShort(snap.totalListenedMs, en),
                label = if (en) "Listened" else "Время",
                accent = accent,
                modifier = Modifier.weight(1f)
            )
            KpiStatCard(
                value = "${snap.totalPlays}",
                label = if (en) "Plays" else "Прослуш.",
                accent = accent,
                modifier = Modifier.weight(1f)
            )
            KpiStatCard(
                value = "${snap.uniqueArtists}",
                label = if (en) "Artists" else "Артистов",
                accent = accent,
                modifier = Modifier.weight(1f)
            )
        }

        // 2. Monthly Recap Highlight Card
        if (recap != null) {
            MonthlyRecapCard(recap = recap, lookup = lookup, accent = accent)
        }

        // 3. Unique Local Metrics: Peak Hours (Owl vs Lark) + BPM & Camelot DNA
        val peakHoursCard: @Composable (Modifier) -> Unit = { mod ->
            Column(
                mod.clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.045f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        IconClock(accent, 15.dp)
                        Text(if (en) "Peak Hours" else "Пиковые часы", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(accent.copy(alpha = 0.16f))
                            .padding(horizontal = 9.dp, vertical = 3.dp)
                    ) {
                        Text(
                            if (en) snap.chronotypeEn else snap.chronotypeRu,
                            color = accent, fontSize = 10.5.sp, fontWeight = FontWeight.Bold
                        )
                    }
                }
                HourlyBarsCanvas(counts = snap.hourlyCounts, peakHour = snap.peakHour, accent = accent)
                Text(
                    if (snap.totalPlays > 0) {
                        if (en) "Most active around %02d:00–%02d:00".format(snap.peakHour, (snap.peakHour + 1) % 24)
                        else "Пик активности: %02d:00–%02d:00".format(snap.peakHour, (snap.peakHour + 1) % 24)
                    } else "—",
                    color = Color.White.copy(alpha = 0.56f), fontSize = 11.sp
                )
            }
        }

        val djDnaCard: @Composable (Modifier) -> Unit = { mod ->
            Column(
                mod.clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.045f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        IconSparkle(accent, 15.dp)
                        Text(if (en) "BPM & Camelot DNA" else "Ритм BPM и Camelot", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                    Text(snap.favBpmRange, color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold)
                }

                // BPM zone bars
                val maxZ = snap.bpmZones.maxOfOrNull { it.count }?.coerceAtLeast(1) ?: 1
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.Bottom) {
                    snap.bpmZones.forEach { z ->
                        val frac = (z.count.toFloat() / maxZ).coerceIn(0f, 1f)
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Box(Modifier.fillMaxWidth().height(42.dp), contentAlignment = Alignment.BottomCenter) {
                                Box(
                                    Modifier.fillMaxWidth(0.76f)
                                        .fillMaxHeight(if (z.count > 0) frac.coerceAtLeast(0.14f) else 0.08f)
                                        .clip(RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp))
                                        .background(if (z.count > 0) accent.copy(alpha = 0.35f + 0.60f * frac) else Color.White.copy(alpha = 0.10f))
                                )
                            }
                            Text(z.label, color = Color.White.copy(alpha = 0.56f), fontSize = 8.5.sp, maxLines = 1)
                        }
                    }
                }

                if (snap.avgBpm > 0f) {
                    Text(
                        if (en) "Average tempo: ${snap.avgBpm.roundToInt()} BPM" else "Средний темп: ${snap.avgBpm.roundToInt()} BPM",
                        color = Color.White.copy(alpha = 0.62f), fontSize = 11.sp
                    )
                }

                if (snap.topKeys.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        snap.topKeys.forEachIndexed { idx, (k, cnt) ->
                            Box(
                                Modifier.clip(RoundedCornerShape(8.dp))
                                    .background(if (idx == 0) accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.07f))
                                    .border(0.6.dp, if (idx == 0) accent.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.10f), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text("$k · $cnt", color = if (idx == 0) accent else Color.White.copy(alpha = 0.85f), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }

        if (isLand) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                peakHoursCard(Modifier.weight(1f))
                djDnaCard(Modifier.weight(1f))
            }
        } else {
            peakHoursCard(Modifier.fillMaxWidth())
            djDnaCard(Modifier.fillMaxWidth())
        }

        // 4. Activity Bar Chart
        LocalSectionHeader(if (en) "Listening Activity" else "Активность по дням", accent, { IconEqBars(accent, 15.dp) }, null)
        LocalActivityChart(buckets = snap.activity, accent = accent)

        // 5. Top Artists
        LocalSectionHeader(
            "${snap.uniqueArtists} ${if (en) "artists" else "артистов"}",
            accent,
            { IconMic(accent, 15.dp) },
            if (snap.topArtists.isNotEmpty()) ({ Haptics.tick(ctx, view); onOpenModal(LocalChartModal.ARTISTS) }) else null
        )
        if (snap.topArtists.isNotEmpty()) {
            val maxA = snap.topArtists.first().plays.coerceAtLeast(1).toFloat()
            val topArtists12 = remember(snap.topArtists) { snap.topArtists.take(12) }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                itemsIndexed(topArtists12, key = { i, a -> "la_${i}_${a.name}" }, contentType = { _, _ -> "card" }) { idx, a ->
                    val fbTrack = remember(a.name, lookup) { lookup.findArtist(a.name) }
                    LocalChartCard(
                        rank = idx + 1,
                        title = a.name,
                        subtitle = formatHoursShort(a.listenedMs, en),
                        playsText = "${a.plays} $playsWord",
                        ratio = a.plays / maxA,
                        accent = accent
                    ) {
                        ArtistAvatarThumb(a.name, fbTrack, accent, 124.dp)
                    }
                }
            }
        }

        // 6. Top Albums
        if (snap.topAlbums.isNotEmpty()) {
            LocalSectionHeader(
                "${snap.uniqueAlbums} ${if (en) "albums" else "альбомов"}",
                accent,
                { IconAlbum(accent, 15.dp) },
                { Haptics.tick(ctx, view); onOpenModal(LocalChartModal.ALBUMS) }
            )
            val maxAl = snap.topAlbums.first().plays.coerceAtLeast(1).toFloat()
            val topAlbums12 = remember(snap.topAlbums) { snap.topAlbums.take(12) }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                itemsIndexed(topAlbums12, key = { i, al -> "lal_${i}_${al.artist}_${al.album}" }, contentType = { _, _ -> "card" }) { idx, al ->
                    val match = remember(al.artist, al.album, lookup) { lookup.findAlbum(al.artist, al.album) }
                    LocalChartCard(
                        rank = idx + 1,
                        title = al.album,
                        subtitle = al.artist,
                        playsText = "${al.plays} $playsWord",
                        ratio = al.plays / maxAl,
                        accent = accent
                    ) {
                        if (match != null) TrackThumb(match, accent, 124.dp)
                        else Box(Modifier.size(124.dp).background(Color.White.copy(alpha = 0.06f)), contentAlignment = Alignment.Center) { IconAlbum(accent.copy(alpha = 0.5f), 36.dp) }
                    }
                }
            }
        }

        // 7. Top Tracks
        if (snap.topTracks.isNotEmpty()) {
            LocalSectionHeader(
                "${snap.uniqueTracks} ${if (en) "tracks" else "треков"}",
                accent,
                { IconMusicNote(accent, 15.dp) },
                { Haptics.tick(ctx, view); onOpenModal(LocalChartModal.TRACKS) }
            )
            val maxT = snap.topTracks.first().plays.coerceAtLeast(1).toFloat()
            val topTracks12 = remember(snap.topTracks) { snap.topTracks.take(12) }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                itemsIndexed(topTracks12, key = { i, t -> "lt_${i}_${t.trackId}_${t.title}" }, contentType = { _, _ -> "card" }) { idx, t ->
                    val match = remember(t.trackId, t.artist, t.title, byId, lookup) {
                        byId[t.trackId] ?: lookup.findTrack(t.artist, t.title)
                    }
                    LocalChartCard(
                        rank = idx + 1,
                        title = t.title,
                        subtitle = t.artist,
                        playsText = "${t.plays} $playsWord",
                        ratio = t.plays / maxT,
                        accent = accent,
                        onClick = if (match != null) ({ Haptics.tick(ctx, view); onPlayTrack(match) }) else null
                    ) {
                        if (match != null) TrackThumb(match, accent, 124.dp)
                        else Box(Modifier.size(124.dp).background(Color.White.copy(alpha = 0.06f)), contentAlignment = Alignment.Center) { IconMusicNote(accent.copy(alpha = 0.5f), 36.dp) }
                    }
                }
            }
        }

        // 8. Genre Cloud
        if (snap.genres.isNotEmpty()) {
            LocalSectionHeader(if (en) "Genre Cloud" else "Облако жанров", accent, { Text("#", color = accent, fontSize = 15.sp, fontWeight = FontWeight.Black) }, null)
            LocalGenreCloud(genres = snap.genres, accent = accent)
        }

        // Footer clear history
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { Haptics.tick(ctx, view); onRequestClear() }) {
                Text(if (en) "Clear history" else "Очистить журнал", color = Color.White.copy(alpha = 0.45f), fontSize = 11.5.sp)
            }
        }
    }
}

@Composable
private fun MonthlyRecapCard(recap: MonthlyRecap, lookup: LocalLibLookup, accent: Color) {
    val en = LocalStrings.current.isEn
    val topArtTrack = remember(recap.topArtist, lookup) { lookup.findArtist(recap.topArtist) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(
                Brush.linearGradient(
                    listOf(accent.copy(alpha = 0.22f), Color(0xFF151926), Color(0xFF10131D))
                )
            )
            .border(0.9.dp, accent.copy(alpha = 0.48f), RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column {
                Text(
                    if (en) "MONTHLY RECAP" else "ИТОГИ МЕСЯЦА",
                    color = accent, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.1.sp
                )
                Text(recap.monthLabel, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Black)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(formatHoursShort(recap.listenedMs, en), color = accent, fontSize = 17.sp, fontWeight = FontWeight.Black)
                Text(
                    if (en) "${recap.plays} plays · ${recap.activeDays}d" else "${recap.plays} просл. · ${recap.activeDays} дн.",
                    color = Color.White.copy(alpha = 0.65f), fontSize = 11.sp
                )
            }
        }

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            ArtistAvatarThumb(recap.topArtist, topArtTrack, accent, 46.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    (if (en) "#1 Artist: " else "#1 Артист: ") + recap.topArtist,
                    color = Color.White, fontSize = 13.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Text(
                    (if (en) "#1 Track: " else "#1 Трек: ") + recap.topTrackTitle + if (recap.topTrackArtist.isNotBlank()) " — ${recap.topTrackArtist}" else "",
                    color = Color.White.copy(alpha = 0.78f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                recap.topGenre,
                recap.favBpmRange,
                if (recap.topKey != "—") "Key ${recap.topKey}" else "",
                if (en) recap.chronotypeEn else recap.chronotypeRu
            ).filter { it.isNotBlank() && it != "—" }.take(4).forEach { pill ->
                Box(
                    Modifier.clip(RoundedCornerShape(50))
                        .background(Color.White.copy(alpha = 0.09f))
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                ) {
                    Text(pill, color = Color.White.copy(alpha = 0.90f), fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun LocalStatsHistoryTab(
    events: List<ListenEvent>,
    byId: Map<Long, Track>,
    lookup: LocalLibLookup,
    accent: Color,
    onPlayTrack: (Track) -> Unit
) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    var visibleCount by remember(events.size) { mutableIntStateOf(40) }

    val loc = remember(en) { if (en) Locale.US else Locale("ru") }
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val dayKeyFmt = remember { SimpleDateFormat("yyyyMMdd", Locale.US) }
    val dayLabelFmt = remember(loc) { SimpleDateFormat("d MMMM, EEE", loc) }
    val todayKey = remember { dayKeyFmt.format(Date()) }
    val yestKey = remember {
        dayKeyFmt.format(Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }.time)
    }

    if (events.isEmpty()) {
        Box(Modifier.fillMaxWidth().padding(vertical = 32.dp), contentAlignment = Alignment.Center) {
            Text(
                if (en) "No listens in this period" else "За этот период прослушиваний нет",
                color = Color.White.copy(alpha = 0.52f), fontSize = 13.sp
            )
        }
        return
    }

    val preparedRows = remember(events, visibleCount, byId, lookup, en) {
        val shown = events.take(visibleCount)
        var lastDk = ""
        ArrayList<Array<Any?>>(shown.size).apply {
            for (ev in shown) {
                val dt = Date(ev.tsMs)
                val dk = dayKeyFmt.format(dt)
                val dayTitle = if (dk != lastDk) {
                    lastDk = dk
                    when (dk) {
                        todayKey -> if (en) "Today" else "Сегодня"
                        yestKey -> if (en) "Yesterday" else "Вчера"
                        else -> dayLabelFmt.format(dt).replaceFirstChar { it.uppercase(loc) }
                    }
                } else null
                val match = byId[ev.trackId] ?: lookup.findTrack(ev.artist, ev.title)
                val metaLine = buildString {
                    append(ev.artist)
                    if (ev.listenedMs >= 10_000L) append(" · ${fmtTime(ev.listenedMs)}")
                    if (ev.bpm > 0f) append(" · ${ev.bpm.toInt()} BPM")
                    if (ev.key.isNotEmpty()) append(" · ${ev.key}")
                }
                add(arrayOf(dayTitle, timeFmt.format(dt), metaLine, match, ev))
            }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        preparedRows.forEach { row ->
            val dayTitle = row[0] as String?
            val timeStr = row[1] as String
            val metaLine = row[2] as String
            val match = row[3] as Track?
            val ev = row[4] as ListenEvent

            if (dayTitle != null) {
                Text(
                    dayTitle,
                    color = accent,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 6.dp, bottom = 2.dp, start = 4.dp)
                )
            }

            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.042f))
                    .clickable(enabled = match != null) {
                        match?.let { Haptics.tick(ctx, view); onPlayTrack(it) }
                    }
                    .padding(horizontal = 9.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (match != null) {
                    TrackThumb(match, accent, 42.dp)
                } else {
                    Box(Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.07f)), contentAlignment = Alignment.Center) {
                        IconMusicNote(Color.White.copy(alpha = 0.45f), 17.dp)
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(ev.title, color = Color.White, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 6.dp))
                        Text(timeStr, color = Color.White.copy(alpha = 0.56f), fontSize = 10.5.sp, fontFamily = FontFamily.Monospace)
                    }
                    Text(metaLine, color = Color.White.copy(alpha = 0.62f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        if (events.size > visibleCount) {
            Spacer(Modifier.height(4.dp))
            OutlinedButton(
                onClick = { Haptics.tick(ctx, view); visibleCount += 50 },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    if (en) "Show more (${events.size - visibleCount})" else "Показать ещё (${events.size - visibleCount})",
                    color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun KpiStatCard(value: String, label: String, accent: Color, modifier: Modifier = Modifier) {
    Column(
        modifier.clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.048f))
            .border(0.6.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
            .padding(horizontal = 10.dp, vertical = 11.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(value, color = accent, fontSize = 17.sp, fontWeight = FontWeight.Black, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(label, color = Color.White.copy(alpha = 0.60f), fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun HourlyBarsCanvas(counts: List<Int>, peakHour: Int, accent: Color) {
    val maxV = counts.maxOrNull()?.coerceAtLeast(1) ?: 1
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(Modifier.fillMaxWidth().height(54.dp)) {
            val n = 24
            val slot = size.width / n
            val bw = (slot * 0.66f).coerceAtLeast(2.dp.toPx())
            val rad = CornerRadius(bw / 2f, bw / 2f)
            for (h in 0 until n) {
                val c = counts.getOrElse(h) { 0 }
                val frac = (c.toFloat() / maxV).coerceIn(0f, 1f)
                val barH = if (c > 0) (frac * size.height).coerceAtLeast(4.dp.toPx()) else 2.dp.toPx()
                val col = when {
                    c == 0 -> Color.White.copy(alpha = 0.10f)
                    h == peakHour -> accent
                    else -> accent.copy(alpha = 0.34f + 0.50f * frac)
                }
                val x = h * slot + (slot - bw) / 2f
                drawRoundRect(col, Offset(x, size.height - barH), Size(bw, barH), rad)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf("00", "06", "12", "18", "23").forEach { lbl ->
                Text(lbl, color = Color.White.copy(alpha = 0.44f), fontSize = 9.5.sp, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

@Composable
private fun LocalActivityChart(buckets: List<LocalActivityBucket>, accent: Color) {
    val en = LocalStrings.current.isEn
    val textMeasurer = rememberTextMeasurer()
    if (buckets.isEmpty()) {
        Text(
            if (en) "No activity data yet" else "Данных активности пока нет",
            color = Color.White.copy(alpha = 0.48f), fontSize = 12.sp, modifier = Modifier.padding(horizontal = 6.dp)
        )
        return
    }
    val maxVal = buckets.maxOf { it.count }.coerceAtLeast(1)
    val gridTop = when {
        maxVal <= 5 -> 5
        maxVal <= 20 -> ((maxVal + 4) / 5) * 5
        maxVal <= 100 -> ((maxVal + 19) / 20) * 20
        else -> ((maxVal + 49) / 50) * 50
    }
    val numStyle = remember { TextStyle(color = Color.White.copy(alpha = 0.86f), fontSize = 10.sp, fontWeight = FontWeight.SemiBold) }
    val axisStyle = remember { TextStyle(color = Color.White.copy(alpha = 0.54f), fontSize = 9.5.sp, fontWeight = FontWeight.Medium) }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.04f))
            .border(0.6.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
            .padding(horizontal = 10.dp, vertical = 12.dp)
    ) {
        Canvas(Modifier.fillMaxWidth().height(166.dp)) {
            val leftPad = 26.dp.toPx(); val topPad = 16.dp.toPx(); val botPad = 20.dp.toPx()
            val chartW = (size.width - leftPad - 4.dp.toPx()).coerceAtLeast(10f)
            val chartH = (size.height - topPad - botPad).coerceAtLeast(10f)
            val baseY = topPad + chartH

            listOf(0, gridTop / 2, gridTop).forEach { v ->
                val y = baseY - (v.toFloat() / gridTop) * chartH
                drawLine(Color.White.copy(alpha = if (v == 0) 0.16f else 0.07f), Offset(leftPad, y), Offset(size.width, y), 1.dp.toPx())
                val lm = textMeasurer.measure(v.toString(), axisStyle)
                drawText(lm, topLeft = Offset((leftPad - lm.size.width - 4.dp.toPx()).coerceAtLeast(0f), (y - lm.size.height / 2f).coerceIn(0f, size.height - lm.size.height)))
            }

            val slotW = chartW / buckets.size.coerceAtLeast(1)
            val barW = (slotW * 0.64f).coerceIn(7.dp.toPx(), 34.dp.toPx())
            val rad = CornerRadius(5.dp.toPx(), 5.dp.toPx())

            buckets.forEachIndexed { idx, b ->
                val cx = leftPad + slotW * (idx + 0.5f)
                val frac = (b.count.toFloat() / gridTop).coerceIn(0f, 1f)
                val h = if (b.count > 0) (frac * chartH).coerceAtLeast(4.dp.toPx()) else 2.dp.toPx()
                val topY = baseY - h
                val alpha = if (b.count == 0) 0.14f else (0.38f + (b.count.toFloat() / maxVal) * 0.58f).coerceIn(0.38f, 0.96f)
                drawRoundRect(accent.copy(alpha = alpha), Offset(cx - barW / 2f, topY), Size(barW, h), rad)
                if (b.count > 0) {
                    val cm = textMeasurer.measure(b.count.toString(), numStyle)
                    drawText(cm, topLeft = Offset((cx - cm.size.width / 2f).coerceIn(leftPad, size.width - cm.size.width), (topY - cm.size.height - 2.dp.toPx()).coerceAtLeast(0f)))
                }
                val xm = textMeasurer.measure(b.label, axisStyle)
                drawText(xm, topLeft = Offset((cx - xm.size.width / 2f).coerceIn(0f, size.width - xm.size.width), (baseY + 4.dp.toPx()).coerceAtMost(size.height - xm.size.height)))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocalGenreCloud(genres: List<Pair<String, Int>>, accent: Color) {
    val en = LocalStrings.current.isEn
    val ordered = remember(genres) {
        val out = ArrayList<Pair<String, Int>>(genres.size)
        genres.forEachIndexed { idx, p -> if (idx % 2 == 0) out.add(p) else out.add(0, p) }
        out
    }
    val maxW = ordered.maxOf { it.second }.coerceAtLeast(1).toFloat()
    val minW = ordered.minOf { it.second }.toFloat()
    val span = (maxW - minW).coerceAtLeast(1f)
    val loc = if (en) Locale.US else Locale("ru")

    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.04f))
            .border(0.6.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
            .padding(14.dp),
        contentAlignment = Alignment.Center
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            ordered.forEach { (g, w) ->
                val norm = ((w - minW) / span).coerceIn(0f, 1f)
                val sizeSp = (12f + norm * 12f).roundToInt()
                val col = if (norm >= 0.78f) accent else Color.White.copy(alpha = 0.56f + norm * 0.40f)
                Text(
                    GenreStore.displayGenre(g, en).lowercase(loc),
                    color = col,
                    fontSize = sizeSp.sp,
                    fontWeight = if (norm >= 0.65f) FontWeight.ExtraBold else if (norm >= 0.35f) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun LocalSectionHeader(title: String, accent: Color, icon: @Composable () -> Unit, onOpenAll: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.055f))
            .then(if (onOpenAll != null) Modifier.clickable { onOpenAll() } else Modifier)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            icon()
            Text(title, color = Color.White.copy(alpha = 0.94f), fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
        }
        if (onOpenAll != null) IconChevronRight(accent, 15.dp)
    }
}

@Composable
private fun LocalChartCard(
    rank: Int,
    title: String,
    subtitle: String,
    playsText: String,
    ratio: Float,
    accent: Color,
    onClick: (() -> Unit)? = null,
    artwork: @Composable () -> Unit
) {
    Column(
        Modifier.width(124.dp).clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .border(0.6.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
    ) {
        Box(Modifier.size(124.dp), contentAlignment = Alignment.Center) { artwork() }
        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp)) {
            Text("$rank. $title", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) {
                Text(subtitle, color = Color.White.copy(alpha = 0.66f), fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(3.dp))
            Text(playsText, color = accent, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Spacer(Modifier.height(5.dp))
            Box(Modifier.fillMaxWidth().height(2.5.dp).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.12f))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(ratio.coerceIn(0.06f, 1f)).clip(RoundedCornerShape(50)).background(accent))
            }
        }
    }
}

@Composable
private fun LocalFullChartDialog(
    kind: LocalChartModal,
    snap: LocalStatsSnapshot,
    byId: Map<Long, Track>,
    lookup: LocalLibLookup,
    accent: Color,
    onPlayTrack: (Track) -> Unit,
    onDismiss: () -> Unit
) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val heading = when (kind) {
        LocalChartModal.ARTISTS -> if (en) "Top Artists" else "Топ артистов"
        LocalChartModal.ALBUMS -> if (en) "Top Albums" else "Топ альбомов"
        LocalChartModal.TRACKS -> if (en) "Top Tracks" else "Топ треков"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF141824),
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = { Text("$heading · ${if (en) snap.range.en else snap.range.ru}", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                when (kind) {
                    LocalChartModal.ARTISTS -> {
                        val m = snap.topArtists.firstOrNull()?.plays?.coerceAtLeast(1)?.toFloat() ?: 1f
                        itemsIndexed(snap.topArtists, key = { i, a -> "fa_${i}_${a.name}" }, contentType = { _, _ -> "rank" }) { i, a ->
                            val tr = remember(a.name, lookup) { lookup.findArtist(a.name) }
                            LocalRankRow(i + 1, a.name, "${a.plays} · ${formatHoursShort(a.listenedMs, en)}", a.plays / m, accent, { ArtistAvatarThumb(a.name, tr, accent, 40.dp) }, null)
                        }
                    }
                    LocalChartModal.ALBUMS -> {
                        val m = snap.topAlbums.firstOrNull()?.plays?.coerceAtLeast(1)?.toFloat() ?: 1f
                        itemsIndexed(snap.topAlbums, key = { i, al -> "fal_${i}_${al.artist}_${al.album}" }, contentType = { _, _ -> "rank" }) { i, al ->
                            val tr = remember(al.artist, al.album, lookup) { lookup.findAlbum(al.artist, al.album) }
                            LocalRankRow(i + 1, al.album, "${al.artist} · ${al.plays}", al.plays / m, accent, {
                                if (tr != null) TrackThumb(tr, accent, 40.dp)
                                else Box(Modifier.size(40.dp).clip(RoundedCornerShape(9.dp)).background(Color.White.copy(alpha = 0.08f)), contentAlignment = Alignment.Center) { IconAlbum(accent, 18.dp) }
                            }, null)
                        }
                    }
                    LocalChartModal.TRACKS -> {
                        val m = snap.topTracks.firstOrNull()?.plays?.coerceAtLeast(1)?.toFloat() ?: 1f
                        itemsIndexed(snap.topTracks, key = { i, t -> "ft_${i}_${t.trackId}_${t.title}" }, contentType = { _, _ -> "rank" }) { i, t ->
                            val tr = remember(t.trackId, t.artist, t.title, byId, lookup) { byId[t.trackId] ?: lookup.findTrack(t.artist, t.title) }
                            LocalRankRow(i + 1, t.title, "${t.artist} · ${t.plays} · ${formatHoursShort(t.listenedMs, en)}", t.plays / m, accent, {
                                if (tr != null) TrackThumb(tr, accent, 40.dp)
                                else Box(Modifier.size(40.dp).clip(RoundedCornerShape(9.dp)).background(Color.White.copy(alpha = 0.08f)), contentAlignment = Alignment.Center) { IconMusicNote(accent, 18.dp) }
                            }, if (tr != null) ({ Haptics.tick(ctx, view); onPlayTrack(tr); onDismiss() }) else null)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(if (en) "Close" else "Закрыть", color = accent, fontWeight = FontWeight.Bold) } }
    )
}

@Composable
private fun LocalRankRow(
    rank: Int,
    title: String,
    sub: String,
    ratio: Float,
    accent: Color,
    thumb: @Composable () -> Unit,
    onClick: (() -> Unit)?
) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.045f))
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        thumb()
        Column(Modifier.weight(1f)) {
            Text("$rank. $title", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sub, color = Color.White.copy(alpha = 0.58f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Box(Modifier.fillMaxWidth().height(2.5.dp).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.10f))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(ratio.coerceIn(0.05f, 1f)).clip(RoundedCornerShape(50)).background(accent))
            }
        }
    }
}

private fun formatHoursShort(ms: Long, en: Boolean): String {
    val totalMin = (ms / 60_000L).coerceAtLeast(0L)
    return when {
        totalMin < 1L -> if (en) "<1m" else "<1 м"
        totalMin < 60L -> if (en) "${totalMin}m" else "${totalMin} мин"
        totalMin < 600L -> {
            val h = totalMin / 60L; val m = totalMin % 60L
            if (m == 0L) (if (en) "${h}h" else "${h} ч") else (if (en) "${h}h ${m}m" else "${h}ч ${m}м")
        }
        else -> {
            val hrs = totalMin / 60.0
            if (en) String.format(Locale.US, "%.1fh", hrs) else String.format(Locale.US, "%.1f ч", hrs)
        }
    }
}
