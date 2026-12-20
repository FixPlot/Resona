package com.aidj.app

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.roundToInt

private enum class LbChartModalKind { ARTISTS, ALBUMS, TRACKS }

@Composable
internal fun LbStatsPage(lfm: LastFmUiState, prof: LastFmProfile, accent: Color) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val djSt by DjEngine.state.collectAsState()
    val genreMap by GenreStore.artistGenres.collectAsState()
    val lookup = remember(djSt.allTracks) { LocalLibLookup(djSt.allTracks) }
    val nf = remember { NumberFormat.getIntegerInstance(Locale.US) }
    var modalKind by remember { mutableStateOf<LbChartModalKind?>(null) }

    LaunchedEffect(prof.username, lfm.selectedRange) {
        if (lfm.periodStats == null || lfm.periodStats.range != lfm.selectedRange) {
            LastFmStore.loadRangeStats(lfm.selectedRange)
        }
    }

    val stats = lfm.periodStats ?: LbPeriodStats(range = lfm.selectedRange)
    val scrWord = if (en) "scrobbles" else "скробблов"

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            item(key = "reload") {
                Box(
                    Modifier.size(34.dp).clip(CircleShape).background(rc.ink.copy(alpha = 0.08f))
                        .border(0.6.dp, rc.cardBorder, CircleShape)
                        .clickable(enabled = !lfm.isStatsLoading) { Haptics.tick(ctx, view); LastFmStore.loadRangeStats(lfm.selectedRange, force = true) },
                    contentAlignment = Alignment.Center
                ) {
                    if (lfm.isStatsLoading) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 1.8.dp, color = accent)
                    else IconRefresh(rc.ink.copy(alpha = 0.85f), 15.dp)
                }
            }
            items(LbStatsRange.entries, key = { it.name }) { r ->
                val sel = lfm.selectedRange == r
                Box(
                    Modifier.clip(RoundedCornerShape(50))
                        .background(if (sel) accent else rc.ink.copy(alpha = 0.06f))
                        .border(0.6.dp, if (sel) accent else rc.ink.copy(alpha = 0.14f), RoundedCornerShape(50))
                        .clickable { Haptics.tick(ctx, view); LastFmStore.loadRangeStats(r) }
                        .padding(horizontal = 13.dp, vertical = 7.dp)
                ) {
                    Text(if (en) r.en else r.ru, color = if (sel) onAccentColor(accent) else rc.ink.copy(alpha = 0.88f), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${nf.format(stats.totalListens)} $scrWord" + if (stats.isLocalEstimate && stats.totalListens > 0L) (if (en) " · live" else " · из недавних") else "",
                color = rc.ink.copy(alpha = 0.78f), fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold
            )
        }

        LbChartHeader("${nf.format(stats.totalArtists)} ${if (en) "artists" else "артистов"}", accent, { IconMic(accent, 16.dp) },
            if (stats.artists.isNotEmpty()) ({ Haptics.tick(ctx, view); modalKind = LbChartModalKind.ARTISTS }) else null)
        if (stats.artists.isEmpty()) LbEmptyHint(if (en) "No artist stats for this period yet" else "Нет данных по артистам за этот период")
        else {
            val maxA = stats.artists.first().plays.coerceAtLeast(1).toFloat()
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                itemsIndexed(stats.artists.take(15), key = { idx, a -> "a_${idx}_${a.name}" }) { idx, a ->
                    val fbTrack = remember(a.name, lookup) { lookup.findArtist(a.name) }
                    LbChartCard(idx + 1, a.name, null, a.plays, a.plays / maxA, accent, scrWord) { LbArtistSquareThumb(a.name, fbTrack, accent, 130.dp) }
                }
            }
        }

        LbChartHeader("${nf.format(stats.totalAlbums)} ${if (en) "albums" else "альбомов"}", accent, { IconAlbum(accent, 16.dp) },
            if (stats.albums.isNotEmpty()) ({ Haptics.tick(ctx, view); modalKind = LbChartModalKind.ALBUMS }) else null)
        if (stats.albums.isEmpty()) LbEmptyHint(if (en) "No album stats for this period yet" else "Нет данных по альбомам за этот период")
        else {
            val maxAl = stats.albums.first().plays.coerceAtLeast(1).toFloat()
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                itemsIndexed(stats.albums.take(15), key = { idx, al -> "al_${idx}_${al.artist}_${al.title}" }) { idx, al ->
                    val match = remember(al.artist, al.title, lookup) { lookup.findAlbum(al.artist, al.title) }
                    LbChartCard(idx + 1, al.title, al.artist, al.plays, al.plays / maxAl, accent, scrWord) { LbMediaThumb(match, al.caaMbid, accent, 130.dp, 0, 0.dp) }
                }
            }
        }

        LbChartHeader("${nf.format(stats.totalTracks)} ${if (en) "tracks" else "треков"}", accent, { IconMusicNote(accent, 16.dp) },
            if (stats.tracks.isNotEmpty()) ({ Haptics.tick(ctx, view); modalKind = LbChartModalKind.TRACKS }) else null)
        if (stats.tracks.isEmpty()) LbEmptyHint(if (en) "No track stats for this period yet" else "Нет данных по трекам за этот период")
        else {
            val maxT = stats.tracks.first().plays.coerceAtLeast(1).toFloat()
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                itemsIndexed(stats.tracks.take(15), key = { idx, t -> "t_${idx}_${t.artist}_${t.title}" }) { idx, t ->
                    val match = remember(t.artist, t.title, lookup) { lookup.findTrack(t.artist, t.title) }
                    LbChartCard(idx + 1, t.title, t.artist, t.plays, t.plays / maxT, accent, scrWord,
                        onClick = if (match != null) ({ Haptics.tick(ctx, view); DjEngine.playTrackFromLibrary(match); AppToast.show("▶ ${match.title}") }) else null
                    ) { LbMediaThumb(match, t.caaMbid, accent, 130.dp, 1, 0.dp) }
                }
            }
        }

        LbChartHeader(if (en) "Listening activity" else "Активность прослушиваний", accent, { IconEqBars(accent, 16.dp) }, null)
        LbActivityChart(buckets = stats.activity, range = stats.range, accent = accent)

        LbChartHeader(if (en) "Tag cloud" else "Облако тегов", accent, { Text("#", color = accent, fontSize = 16.sp, fontWeight = FontWeight.Black) }, null)
        LbTagCloud(artists = stats.artists, allTracks = djSt.allTracks, genreMap = genreMap, accent = accent)
    }

    modalKind?.let { kind -> LbFullChartDialog(kind = kind, stats = stats, lookup = lookup, accent = accent) { modalKind = null } }
}

@Composable
private fun LbChartHeader(title: String, accent: Color, icon: @Composable () -> Unit, onOpenAll: (() -> Unit)?) {
    val rc = LocalResonaColors.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(rc.cardBg)
            .then(if (onOpenAll != null) Modifier.clickable { onOpenAll() } else Modifier)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            icon()
            Text(title, color = rc.ink.copy(alpha = 0.94f), fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
        }
        if (onOpenAll != null) IconChevronRight(accent, 16.dp)
    }
}

@Composable
private fun LbChartCard(
    rank: Int, title: String, subtitle: String?, plays: Int, ratio: Float,
    accent: Color, scrWord: String, onClick: (() -> Unit)? = null, artwork: @Composable () -> Unit
) {
    val rc = LocalResonaColors.current
    Column(
        Modifier.width(130.dp).clip(RoundedCornerShape(14.dp))
            .background(rc.cardBg)
            .border(0.6.dp, rc.cardBorder, RoundedCornerShape(14.dp))
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
    ) {
        Box(Modifier.size(130.dp).background(rc.ink.copy(alpha = 0.06f)), contentAlignment = Alignment.Center) { artwork() }
        Column(Modifier.fillMaxWidth().padding(horizontal = 9.dp, vertical = 8.dp)) {
            Text("$rank. $title", color = rc.ink, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, color = rc.ink.copy(alpha = 0.68f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconSparkle(accent, 10.dp)
                Text("$plays $scrWord", color = rc.ink.copy(alpha = 0.62f), fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(6.dp))
            Box(Modifier.fillMaxWidth().height(2.5.dp).clip(RoundedCornerShape(50)).background(rc.ink.copy(alpha = 0.12f))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(ratio.coerceIn(0.06f, 1f)).clip(RoundedCornerShape(50)).background(accent.copy(alpha = 0.85f)))
            }
        }
    }
}

@Composable
private fun LbEmptyHint(text: String) {
    val rc = LocalResonaColors.current
    Text(text, color = rc.ink.copy(alpha = 0.48f), fontSize = 12.sp, modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp))
}

@Composable
private fun LbFullChartDialog(kind: LbChartModalKind, stats: LbPeriodStats, lookup: LocalLibLookup, accent: Color, onDismiss: () -> Unit) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn; val ctx = LocalContext.current; val view = LocalView.current
    val scrWord = if (en) "scrobbles" else "скробблов"
    val heading = when (kind) {
        LbChartModalKind.ARTISTS -> if (en) "Top Artists" else "Топ артистов"
        LbChartModalKind.ALBUMS -> if (en) "Top Albums" else "Топ альбомов"
        LbChartModalKind.TRACKS -> if (en) "Top Tracks" else "Топ треков"
    }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = rc.dialogBg, titleContentColor = rc.ink, textContentColor = rc.ink,
        title = { Text("$heading · ${if (en) stats.range.en else stats.range.ru}", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                when (kind) {
                    LbChartModalKind.ARTISTS -> {
                        val m = stats.artists.firstOrNull()?.plays?.coerceAtLeast(1)?.toFloat() ?: 1f
                        itemsIndexed(stats.artists, key = { i, a -> "lba_${i}_${a.name}" }, contentType = { _, _ -> "lb_rank" }) { i, a ->
                            val tr = remember(a.name, lookup) { lookup.findArtist(a.name) }
                            LbRankRow(i + 1, a.name, "$scrWord: ${a.plays}", a.plays / m, accent, { LbArtistSquareThumb(a.name, tr, accent, 40.dp) }, null)
                        }
                    }
                    LbChartModalKind.ALBUMS -> {
                        val m = stats.albums.firstOrNull()?.plays?.coerceAtLeast(1)?.toFloat() ?: 1f
                        itemsIndexed(stats.albums, key = { i, al -> "lbal_${i}_${al.artist}_${al.title}" }, contentType = { _, _ -> "lb_rank" }) { i, al ->
                            val tr = remember(al.artist, al.title, lookup) { lookup.findAlbum(al.artist, al.title) }
                            LbRankRow(i + 1, al.title, "${al.artist} · ${al.plays}", al.plays / m, accent, { LbMediaThumb(tr, al.caaMbid, accent, 40.dp, 0) }, null)
                        }
                    }
                    LbChartModalKind.TRACKS -> {
                        val m = stats.tracks.firstOrNull()?.plays?.coerceAtLeast(1)?.toFloat() ?: 1f
                        itemsIndexed(stats.tracks, key = { i, t -> "lbt_${i}_${t.artist}_${t.title}" }, contentType = { _, _ -> "lb_rank" }) { i, t ->
                            val tr = remember(t.artist, t.title, lookup) { lookup.findTrack(t.artist, t.title) }
                            LbRankRow(i + 1, t.title, "${t.artist} · ${t.plays}", t.plays / m, accent, { LbMediaThumb(tr, t.caaMbid, accent, 40.dp, 1) },
                                if (tr != null) ({ Haptics.tick(ctx, view); DjEngine.playTrackFromLibrary(tr); AppToast.show("▶ ${tr.title}"); onDismiss() }) else null)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(if (en) "Close" else "Закрыть", color = accent, fontWeight = FontWeight.Bold) } }
    )
}

@Composable
private fun LbRankRow(rank: Int, title: String, sub: String, ratio: Float, accent: Color, thumb: @Composable () -> Unit, onClick: (() -> Unit)?) {
    val rc = LocalResonaColors.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(rc.cardBg)
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(9.dp)), contentAlignment = Alignment.Center) { thumb() }
        Column(Modifier.weight(1f)) {
            Text("$rank. $title", color = rc.ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sub, color = rc.ink.copy(alpha = 0.58f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Box(Modifier.fillMaxWidth().height(2.5.dp).clip(RoundedCornerShape(50)).background(rc.ink.copy(alpha = 0.10f))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(ratio.coerceIn(0.05f, 1f)).clip(RoundedCornerShape(50)).background(accent))
            }
        }
    }
}

@Composable
private fun LbActivityChart(buckets: List<LbActivityBucket>, range: LbStatsRange, accent: Color) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val textMeasurer = rememberTextMeasurer()
    val loc = remember(en) { if (en) Locale.US else Locale("ru") }
    val labelFmt = remember(range, en, buckets.size) {
        val pat = when {
            range == LbStatsRange.WEEK -> "EEE"
            range == LbStatsRange.ALL_TIME -> "yyyy"
            range == LbStatsRange.MONTH -> if (buckets.size <= 8) "d.MM" else "d"
            else -> "MMM"
        }
        SimpleDateFormat(pat, loc)
    }
    if (buckets.isEmpty()) {
        LbEmptyHint(if (en) "Activity chart will appear after a few listens" else "График активности появится после нескольких прослушиваний")
        return
    }
    val maxVal = buckets.maxOf { it.count }.coerceAtLeast(1)
    val gridTop = when {
        maxVal <= 5 -> 5
        maxVal <= 20 -> ((maxVal + 4) / 5) * 5
        maxVal <= 100 -> ((maxVal + 19) / 20) * 20
        else -> ((maxVal + 49) / 50) * 50
    }
    val numStyle = remember(rc) { TextStyle(color = rc.ink.copy(alpha = 0.86f), fontSize = 10.sp, fontWeight = FontWeight.SemiBold) }
    val axisStyle = remember(rc) { TextStyle(color = rc.ink.copy(alpha = 0.56f), fontSize = 10.sp, fontWeight = FontWeight.Medium) }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(rc.cardBg)
            .border(0.6.dp, rc.cardBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 12.dp)
    ) {
        Canvas(Modifier.fillMaxWidth().height(176.dp)) {
            val leftPad = 28.dp.toPx(); val topPad = 18.dp.toPx(); val botPad = 22.dp.toPx()
            val chartW = (size.width - leftPad - 4.dp.toPx()).coerceAtLeast(10f)
            val chartH = (size.height - topPad - botPad).coerceAtLeast(10f)
            val baseY = topPad + chartH

            listOf(0, gridTop / 2, gridTop).forEach { v ->
                val y = baseY - (v.toFloat() / gridTop) * chartH
                drawLine(rc.ink.copy(alpha = if (v == 0) 0.16f else 0.07f), Offset(leftPad, y), Offset(size.width, y), 1.dp.toPx())
                val lm = textMeasurer.measure(v.toString(), axisStyle)
                drawText(lm, topLeft = Offset((leftPad - lm.size.width - 5.dp.toPx()).coerceAtLeast(0f), (y - lm.size.height / 2f).coerceIn(0f, size.height - lm.size.height)))
            }

            val slotW = chartW / buckets.size.coerceAtLeast(1)
            val barW = (slotW * 0.66f).coerceIn(8.dp.toPx(), 38.dp.toPx())
            val rad = CornerRadius(6.dp.toPx(), 6.dp.toPx())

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
                val xLabel = if (b.fromTs > 0L) labelFmt.format(Date(b.fromTs * 1000L)).replaceFirstChar { it.uppercase(loc) }.take(5) else b.label
                val xm = textMeasurer.measure(xLabel, axisStyle)
                drawText(xm, topLeft = Offset((cx - xm.size.width / 2f).coerceIn(0f, size.width - xm.size.width), (baseY + 5.dp.toPx()).coerceAtMost(size.height - xm.size.height)))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LbTagCloud(artists: List<LastFmArtist>, allTracks: List<Track>, genreMap: Map<String, String>, accent: Color) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val tags = remember(artists, allTracks, genreMap) {
        val weights = LinkedHashMap<String, Int>()
        val localArtGenre = HashMap<String, String>()
        for (t in allTracks) {
            val g = GenreStore.genreFor(t, genreMap)
            if (g.isNotEmpty()) for (a in splitTrackArtists(t.artist)) localArtGenre.putIfAbsent(a.lowercase(Locale.ROOT), g)
        }
        for (a in artists) {
            val k = a.name.lowercase(Locale.ROOT)
            val rawG = genreMap[k] ?: localArtGenre[k] ?: splitTrackArtists(a.name).firstNotNullOfOrNull { genreMap[it.lowercase(Locale.ROOT)] }
            val g = GenreStore.normalizeGenre(rawG)
            if (g.isNotBlank()) weights[g] = (weights[g] ?: 0) + a.plays.coerceAtLeast(1)
        }
        if (weights.size < 4) {
            for (t in allTracks) {
                val g = GenreStore.genreFor(t, genreMap)
                if (g.isNotEmpty()) weights[g] = (weights[g] ?: 0) + 1
            }
        }
        val sorted = weights.entries.sortedByDescending { it.value }.take(20)
        val cloud = ArrayList<Pair<String, Int>>(sorted.size)
        sorted.forEachIndexed { idx, e -> if (idx % 2 == 0) cloud.add(e.key to e.value) else cloud.add(0, e.key to e.value) }
        cloud
    }

    if (tags.isEmpty()) {
        LbEmptyHint(if (en) "Open Library → Genres once to populate the tag cloud" else "Открой Библиотека → Жанры один раз, чтобы заполнить облако тегов")
        return
    }
    val maxW = tags.maxOf { it.second }.coerceAtLeast(1).toFloat()
    val minW = tags.minOf { it.second }.toFloat()
    val span = (maxW - minW).coerceAtLeast(1f)

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(rc.cardBg)
            .border(0.6.dp, rc.cardBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            tags.forEach { (tag, w) ->
                val norm = ((w - minW) / span).coerceIn(0f, 1f)
                val sizeSp = (12f + norm * 13f).roundToInt()
                val col = if (norm >= 0.78f) accent else rc.ink.copy(alpha = 0.56f + norm * 0.40f)
                val tagLoc = if (en) Locale.US else Locale("ru")
                val tagDisp = GenreStore.displayGenre(tag, en).lowercase(tagLoc)
                Text(tagDisp, color = col, fontSize = sizeSp.sp,
                    fontWeight = if (norm >= 0.65f) FontWeight.ExtraBold else if (norm >= 0.35f) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1)
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Text(if (en) "Based on Artists" else "На основе артистов", color = rc.ink.copy(alpha = 0.42f), fontSize = 10.5.sp)
        }
    }
}

internal object LbCoverCache {
    private val cache = object : LruCache<String, ImageBitmap>(40) { override fun sizeOf(k: String, v: ImageBitmap) = 1 }
    fun trimMemory(aggressive: Boolean) { cache.trimToSize(if (aggressive) 0 else 12) }
    private val misses = ConcurrentHashMap.newKeySet<String>()
    private val gate = Semaphore(3)
    private val client by lazy { AppHttp.withTimeouts(5, 8, 8) }

    fun get(mbid: String): ImageBitmap? = if (mbid.isBlank()) null else cache.get(mbid)
    suspend fun load(mbid: String): ImageBitmap? {
        if (mbid.isBlank() || mbid in misses) return null
        cache.get(mbid)?.let { return it }
        return withContext(Dispatchers.IO) {
            gate.withPermit {
                cache.get(mbid)?.let { return@withPermit it }
                val bytes = runCatching {
                    val req = Request.Builder().url("https://coverartarchive.org/release/$mbid/front-250").header("User-Agent", "Resona/5.1").build()
                    client.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.bytes() else null }
                }.getOrNull()
                val bmp = bytes?.takeIf { it.size in 300..1_500_000 }?.let { b ->
                    runCatching {
                        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(b, 0, b.size, o)
                        var s = 1; val m = max(o.outWidth, o.outHeight)
                        while (m / (s * 2) >= 240) s *= 2
                        BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = s })?.asImageBitmap()
                    }.getOrNull()
                }
                if (bmp != null) { cache.put(mbid, bmp); bmp } else { misses.add(mbid); null }
            }
        }
    }
}

internal fun normLbKey(s: String): String = s.lowercase(Locale.ROOT).replace('ё', 'е').filter { it.isLetterOrDigit() }

internal class LocalLibLookup(tracks: List<Track>) {
    private val byTrack = HashMap<String, Track>(tracks.size)
    private val byAlbum = HashMap<String, Track>(tracks.size / 2 + 1)
    private val byArtist = HashMap<String, Track>(tracks.size / 3 + 1)
    init {
        for (t in tracks) {
            val pa = splitTrackArtists(t.artist).firstOrNull().orEmpty()
            byTrack.putIfAbsent("${normLbKey(t.artist)}::${normLbKey(t.title)}", t)
            if (pa.isNotEmpty()) byTrack.putIfAbsent("${normLbKey(pa)}::${normLbKey(t.title)}", t)
            val alb = normLbKey(t.album)
            if (alb.isNotEmpty()) { byAlbum.putIfAbsent("${normLbKey(pa)}::$alb", t); byAlbum.putIfAbsent(alb, t) }
            for (a in splitTrackArtists(t.artist)) { val na = normLbKey(a); if (na.isNotEmpty()) byArtist.putIfAbsent(na, t) }
        }
    }
    fun findTrack(artist: String, title: String): Track? {
        val pa = splitTrackArtists(artist).firstOrNull() ?: artist
        return byTrack["${normLbKey(artist)}::${normLbKey(title)}"] ?: byTrack["${normLbKey(pa)}::${normLbKey(title)}"]
    }
    fun findAlbum(artist: String, album: String): Track? {
        val alb = normLbKey(album); if (alb.isEmpty()) return null
        val pa = splitTrackArtists(artist).firstOrNull() ?: artist
        return byAlbum["${normLbKey(pa)}::$alb"] ?: byAlbum[alb]
    }
    fun findArtist(artist: String): Track? = byArtist[normLbKey(artist)] ?: byArtist[normLbKey(splitTrackArtists(artist).firstOrNull() ?: artist)]
}

@Composable
internal fun LbMediaThumb(localTrack: Track?, caaMbid: String, accent: Color, size: Dp, fallbackIcon: Int, cornerDp: Dp = 10.dp) {
    val rc = LocalResonaColors.current
    val ctx = LocalContext.current
    var img by remember(localTrack?.id, caaMbid) { mutableStateOf(localTrack?.let { ArtworkLoader.getCachedThumb(it.id) } ?: LbCoverCache.get(caaMbid)) }
    LaunchedEffect(localTrack?.id, caaMbid) {
        if (img == null && localTrack != null) img = ArtworkLoader.loadThumb(ctx, localTrack)
        if (img == null && caaMbid.isNotBlank()) img = LbCoverCache.load(caaMbid)
    }
    val mod = if (cornerDp > 0.dp) Modifier.size(size).clip(RoundedCornerShape(cornerDp)) else Modifier.size(size)
    Box(mod.background(rc.ink.copy(alpha = 0.08f)), contentAlignment = Alignment.Center) {
        val bmp = img
        if (bmp != null) Image(bmp, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else if (fallbackIcon == 1) IconEqBars(rc.ink.copy(alpha = 0.36f), size * 0.42f)
        else IconAlbum(rc.ink.copy(alpha = 0.36f), size * 0.44f)
    }
}

@Composable
private fun LbArtistSquareThumb(artistName: String, fallbackTrack: Track?, accent: Color, size: Dp) {
    val ctx = LocalContext.current
    var av by remember(artistName) { mutableStateOf(ArtistAvatarLoader.getCached(artistName)) }
    var fb by remember(fallbackTrack?.id) { mutableStateOf(fallbackTrack?.let { ArtworkLoader.getCachedThumb(it.id) }) }
    LaunchedEffect(artistName) { if (av == null) av = ArtistAvatarLoader.load(ctx, artistName) }
    LaunchedEffect(fallbackTrack?.id) { if (fb == null && fallbackTrack != null) fb = ArtworkLoader.loadThumb(ctx, fallbackTrack) }
    Box(Modifier.size(size).background(accent.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
        val bmp = av ?: fb
        if (bmp != null) Image(bmp, artistName, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else IconMic(accent.copy(alpha = 0.55f), size * 0.40f)
    }
}

internal fun formatRelativeListenTime(tsSec: Long, en: Boolean): String {
    if (tsSec <= 0L) return ""
    val nowSec = System.currentTimeMillis() / 1000L
    val diff = (nowSec - tsSec).coerceAtLeast(0L)
    val clock = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(tsSec * 1000L))
    return when {
        diff < 90L -> if (en) "just now" else "только что"
        diff < 3600L -> { val m = diff / 60L; if (en) "${m}m ago, $clock" else "$m мин · $clock" }
        diff < 86_400L -> { val h = diff / 3600L; if (en) "${h} hr. ago, $clock" else "$h ч · $clock" }
        diff < 604_800L -> { val d = diff / 86_400L; if (en) "${d}d ago, $clock" else "$d дн · $clock" }
        else -> SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(tsSec * 1000L))
    }
}
