package com.aidj.app

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

enum class TrackModalKind { MENU, INFO, EDIT_TAGS, COVER_PICKER }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackActionMenuSheet(
    track: Track,
    spec: String,
    accent: Color,
    onAddToPlaylist: () -> Unit,
    onOpenCoverPicker: () -> Unit,
    onOpenInfo: () -> Unit,
    onOpenEditTags: () -> Unit,
    onOpenLyrics: () -> Unit,
    onGoArtist: (String) -> Unit,
    onGoAlbum: (String) -> Unit,
    onGoFolder: (String) -> Unit,
    onGoGenre: (String) -> Unit,
    onDeleteTrack: () -> Unit,
    onPlayNext: (() -> Unit)? = null,
    onSaveJamTrack: (() -> Unit)? = null,
    removeFromPlaylistName: String? = null,
    onRemoveFromPlaylist: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val favIds by FavoritesStore.ids.collectAsState()
    val genreMap by GenreStore.artistGenres.collectAsState()
    val isFav = !track.isRemoteJam && track.id in favIds
    val genre = remember(track.id, track.genre, genreMap) { GenreStore.genreFor(track, genreMap) }
    val primaryArtist = remember(track.artist) { splitTrackArtists(track.artist).firstOrNull().orEmpty() }
    val ext = track.fileName.substringAfterLast('.', "").uppercase(Locale.US)
    var confirmDelete by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = rc.sheetBg,
        contentColor = rc.ink
    ) {
        BindWindowVolumeKeys(accent = accent)
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp).padding(bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TrackThumb(track, accent, 52.dp)
                Column(Modifier.weight(1f)) {
                    Text(track.title, color = rc.ink, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(track.artist, color = rc.ink.copy(alpha = 0.72f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        buildString {
                            append(fmtTime(track.durationMs))
                            if (ext.isNotEmpty()) append(" | $ext")
                            if (track.bpm > 0f) append(" · ${track.bpm.toInt()} BPM")
                            if (track.key.isNotEmpty()) append(" · ${track.key}")
                        },
                        color = accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (track.isRemoteJam) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (onSaveJamTrack != null) {
                        ActionTile(if (en) "Save track" else "Сохранить", accent, Modifier.weight(1f), { IconArrowDown(accent, 19.dp) }) { Haptics.snap(ctx, view); onSaveJamTrack() }
                    }
                    ActionTile(if (en) "Lyrics" else "Слова", accent, Modifier.weight(1f), { IconLyrics(accent, 19.dp) }) { Haptics.tick(ctx, view); onOpenLyrics() }
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionTile(if (en) "Playlist" else "Плейлист", accent, Modifier.weight(1f), { IconPlus(accent, 19.dp) }) { Haptics.tick(ctx, view); onAddToPlaylist() }
                    ActionTile(if (en) "Cover Art" else "Обложка", accent, Modifier.weight(1f), { IconPalette(accent, 19.dp) }) { Haptics.tick(ctx, view); onOpenCoverPicker() }
                    ActionTile(if (en) "Info / Tags" else "Инфо/Теги", accent, Modifier.weight(1f), { IconSliders(accent, 19.dp) }) { Haptics.tick(ctx, view); onOpenInfo() }
                    ActionTile(if (en) "Lyrics" else "Слова", accent, Modifier.weight(1f), { IconLyrics(accent, 19.dp) }) { Haptics.tick(ctx, view); onOpenLyrics() }
                }
            }

            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                    .background(rc.cardBg)
                    .border(0.6.dp, rc.cardBorder, RoundedCornerShape(14.dp))
            ) {
                var hasRow = false
                @Composable
                fun rowDiv() { if (hasRow) MenuLineDiv(); hasRow = true }

                if (onPlayNext != null) {
                    rowDiv()
                    MenuActionRow(if (en) "Play next" else "Играть следующим", accent, { IconPlayOutline(accent, 17.dp) }) { Haptics.tick(ctx, view); onPlayNext() }
                }
                if (track.isRemoteJam && onSaveJamTrack != null) {
                    rowDiv()
                    MenuActionRow(if (en) "Save to Music/Resona Jam" else "Сохранить в Music/Resona Jam", accent, { IconArrowDown(accent, 17.dp) }) { Haptics.snap(ctx, view); onSaveJamTrack() }
                }
                if (!track.isRemoteJam) {
                    rowDiv()
                    MenuActionRow(if (en) "Edit Tags & DJ Metadata" else "Редактировать теги и BPM", accent, { IconEdit(accent, 17.dp) }) { Haptics.tick(ctx, view); onOpenEditTags() }
                }
                if (primaryArtist.isNotBlank() && !primaryArtist.equals("Unknown", true)) {
                    rowDiv()
                    MenuActionRow((if (en) "Artist: " else "Исполнитель: ") + primaryArtist, rc.ink, { IconMic(rc.ink.copy(alpha = 0.8f), 17.dp) }) { Haptics.tick(ctx, view); onGoArtist(primaryArtist) }
                }
                if (track.album.isNotBlank()) {
                    rowDiv()
                    MenuActionRow((if (en) "Album: " else "Альбом: ") + track.album, rc.ink, { IconAlbum(rc.ink.copy(alpha = 0.8f), 17.dp) }) { Haptics.tick(ctx, view); onGoAlbum(track.album) }
                }
                if (genre.isNotBlank()) {
                    rowDiv()
                    MenuActionRow((if (en) "Genre: " else "Жанр: ") + GenreStore.displayGenre(genre, en), rc.ink, { IconMusicNote(rc.ink.copy(alpha = 0.8f), 17.dp) }) { Haptics.tick(ctx, view); onGoGenre(genre) }
                }
                if (track.folderPath.isNotBlank() && !track.isRadio && !track.isRemoteJam) {
                    rowDiv()
                    MenuActionRow((if (en) "Folder: " else "Папка: ") + track.folderPath.substringAfterLast('/'), rc.ink, { IconFolder(rc.ink.copy(alpha = 0.8f), 17.dp) }) { Haptics.tick(ctx, view); onGoFolder(track.folderPath) }
                }
                if (removeFromPlaylistName != null && onRemoveFromPlaylist != null) {
                    rowDiv()
                    MenuActionRow(
                        if (en) "Remove from «$removeFromPlaylistName»" else "Убрать из «$removeFromPlaylistName»",
                        Color(0xFFF87171),
                        { IconClose(Color(0xFFF87171), 16.dp) }
                    ) { Haptics.tick(ctx, view); onRemoveFromPlaylist() }
                }
                if (!track.isRadio && !track.isRemoteJam) {
                    rowDiv()
                    MenuActionRow(if (en) "Delete file" else "Удалить файл", Color(0xFFF87171), { IconClose(Color(0xFFF87171), 16.dp) }) { Haptics.snap(ctx, view); confirmDelete = true }
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = rc.dialogBg, titleContentColor = rc.ink, textContentColor = rc.ink.copy(alpha = 0.82f),
            title = { Text(if (en) "Delete track?" else "Удалить трек?", fontWeight = FontWeight.Bold) },
            text = { Text("${track.artist} — ${track.title}\n${track.fileName}") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; onDeleteTrack() }) {
                    Text(if (en) "Delete" else "Удалить", color = Color(0xFFF87171), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(if (en) "Cancel" else "Отмена", color = rc.ink.copy(alpha = 0.7f)) }
            }
        )
    }
}

@Composable
private fun ActionTile(label: String, accent: Color, modifier: Modifier, icon: @Composable () -> Unit, onClick: () -> Unit) {
    val rc = LocalResonaColors.current
    Column(
        modifier.clip(RoundedCornerShape(13.dp))
            .background(rc.cardBg)
            .border(0.6.dp, rc.cardBorder, RoundedCornerShape(13.dp))
            .clickable { onClick() }
            .padding(vertical = 10.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        icon()
        Text(label, color = rc.ink.copy(alpha = 0.90f), fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun MenuActionRow(title: String, tint: Color, icon: @Composable () -> Unit, onClick: () -> Unit) {
    val rc = LocalResonaColors.current
    Row(
        Modifier.fillMaxWidth().clickable { onClick() }.padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        icon()
        Text(title, color = tint, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        IconChevronRight(rc.ink.copy(alpha = 0.35f), 14.dp)
    }
}

@Composable
private fun MenuLineDiv() {
    val rc = LocalResonaColors.current
    Box(Modifier.fillMaxWidth().padding(start = 42.dp).height(0.6.dp).background(rc.ink.copy(alpha = 0.07f)))
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun TrackMoodEditorDialog(
    track: Track,
    initialMood: TrackMood?,
    accent: Color,
    onDismiss: () -> Unit
) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current

    val primaryArtist = remember(track.artist) {
        splitTrackArtists(track.artist).firstOrNull()?.trim().orEmpty()
    }
    val allTracks = DjEngine.state.value.allTracks
    val artistTrackCount = remember(primaryArtist, allTracks) {
        if (primaryArtist.isEmpty() || primaryArtist.equals("Unknown", true)) 0
        else allTracks.count { tr ->
            !tr.isRadio && !tr.isRemoteJam &&
                splitTrackArtists(tr.artist).firstOrNull()?.trim().equals(primaryArtist, ignoreCase = true)
        }
    }

    var valence by remember(track.id) { mutableStateOf(initialMood?.valence ?: 0.50f) }
    var selectedTags by remember(track.id) { mutableStateOf(initialMood?.tags.orEmpty()) }
    var applyToArtist by remember(track.id) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = rc.dialogBg,
        titleContentColor = rc.ink,
        textContentColor = rc.ink,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    if (en) "Mood & Valence" else "Настроение и Valence",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    "${track.artist} — ${track.title}",
                    color = rc.ink.copy(alpha = 0.62f),
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Valence slider
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            "Valence · ${(valence * 100f).roundToInt()}%",
                            color = rc.ink,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            TrackMoodStore.valenceLabel(valence, en),
                            color = accent,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Slider(
                        value = valence,
                        onValueChange = { valence = it },
                        valueRange = 0f..1f,
                        colors = SliderDefaults.colors(
                            thumbColor = accent,
                            activeTrackColor = accent,
                            inactiveTrackColor = rc.ink.copy(alpha = 0.14f)
                        )
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(if (en) "0% Sad / Bleak" else "0% Тоска", color = rc.ink.copy(alpha = 0.45f), fontSize = 10.sp)
                        Text(if (en) "100% Joyful" else "100% Радость", color = rc.ink.copy(alpha = 0.45f), fontSize = 10.sp)
                    }
                }

                // Mood tags grid (1..4 tags)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        if (en) "Mood tags (pick 1–4)" else "Теги настроения (выбери 1–4)",
                        color = rc.ink.copy(alpha = 0.68f),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    androidx.compose.foundation.layout.FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        TrackMoodStore.ALLOWED_MOODS.forEach { tag ->
                            val sel = tag in selectedTags
                            Box(
                                Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(if (sel) accent else rc.ink.copy(alpha = 0.08f))
                                    .border(
                                        0.7.dp,
                                        if (sel) accent else rc.ink.copy(alpha = 0.14f),
                                        RoundedCornerShape(50)
                                    )
                                    .clickable {
                                        Haptics.tick(ctx, view)
                                        selectedTags = if (sel) {
                                            selectedTags.filterNot { it == tag }
                                        } else if (selectedTags.size >= 4) {
                                            AppToast.show(if (en) "Max 4 mood tags" else "Максимум 4 тега")
                                            selectedTags
                                        } else {
                                            selectedTags + tag
                                        }
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    TrackMoodStore.displayMood(tag, en),
                                    color = if (sel) onAccentColor(accent) else rc.ink.copy(alpha = 0.86f),
                                    fontSize = 11.sp,
                                    fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium
                                )
                            }
                        }
                    }
                }

                // Apply to all tracks by artist
                if (artistTrackCount > 1) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(rc.cardBg)
                            .border(0.6.dp, rc.cardBorder, RoundedCornerShape(12.dp))
                            .clickable { Haptics.tick(ctx, view); applyToArtist = !applyToArtist }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                if (en) "Apply to all by $primaryArtist" else "Ко всем трекам $primaryArtist",
                                color = rc.ink,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                if (en) "$artistTrackCount tracks · locked from AI overwrite"
                                else "$artistTrackCount треков · не перезапишется сканом",
                                color = rc.ink.copy(alpha = 0.54f),
                                fontSize = 10.5.sp
                            )
                        }
                        Switch(
                            checked = applyToArtist,
                            onCheckedChange = { Haptics.tick(ctx, view); applyToArtist = it },
                            colors = SwitchDefaults.colors(
                                checkedTrackColor = accent,
                                checkedThumbColor = onAccentColor(accent),
                                uncheckedTrackColor = rc.chipBg,
                                uncheckedThumbColor = rc.inkAlpha(0.55f),
                                uncheckedBorderColor = rc.cardBorder
                            )
                        )
                    }
                }

                if (initialMood != null) {
                    Text(
                        if (en) "Reset to re-scan with AI later" else "Сбросить (пересканируется ИИ позже)",
                        color = Color(0xFFF87171),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                Haptics.tick(ctx, view)
                                TrackMoodStore.clearTrackMood(ctx, track)
                                AppToast.show(if (en) "Mood reset" else "Настроение сброшено")
                                onDismiss()
                            }
                            .padding(vertical = 4.dp)
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    Haptics.snap(ctx, view)
                    if (applyToArtist && artistTrackCount > 1) {
                        val n = TrackMoodStore.saveManualMoodForArtist(ctx, primaryArtist, allTracks, valence, selectedTags)
                        AppToast.show(if (en) "Mood saved for $n tracks" else "Настроение сохранено для $n треков")
                    } else {
                        TrackMoodStore.saveManualMood(ctx, track, valence, selectedTags)
                        AppToast.show(if (en) "Mood saved" else "Настроение сохранено")
                    }
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = accent),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(if (en) "Save" else "Сохранить", color = onAccentColor(accent), fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(if (en) "Cancel" else "Отмена", color = rc.ink.copy(alpha = 0.72f))
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackInfoDetailsSheet(
    track: Track,
    accent: Color,
    onOpenEditTags: () -> Unit,
    onOpenCoverPicker: () -> Unit,
    onGoArtist: (String) -> Unit,
    onGoAlbum: (String) -> Unit,
    onGoGenre: (String) -> Unit,
    onRequestFileWrite: (Uri, (Boolean) -> Unit) -> Unit,
    onTrackUpdated: (Track) -> Unit,
    onDismiss: () -> Unit
) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val playStats by PlaybackStatsStore.stats.collectAsState()
    val artRev by TrackMetaStore.artworkRevision.collectAsState()
    var details by remember(track.id, track.title, track.artist, track.album, track.genre, artRev) { mutableStateOf<TrackTagDetails?>(null) }
    var searchingTags by remember { mutableStateOf(false) }
    var onlineResults by remember { mutableStateOf<List<OnlineTagCandidate>?>(null) }
    var reanalyzing by remember { mutableStateOf(false) }

    LaunchedEffect(track.id, track.title, track.artist, track.album, track.genre, artRev) {
        details = TrackFileTagger.readTrackTagDetails(ctx, track)
    }

    val moodMap by TrackMoodStore.trackMoods.collectAsState()
    val trackMood = remember(track.id, track.artist, track.title, moodMap) {
        TrackMoodStore.moodFor(track, moodMap)
    }
    var showMoodEditor by remember(track.id) { mutableStateOf(false) }

    val stat = playStats[track.id]
    val plays = stat?.playCount ?: 0
    val lastStr = remember(stat?.lastPlayedMs) {
        stat?.lastPlayedMs?.takeIf { it > 0L }?.let { SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(it)) } ?: "—"
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = rc.sheetBg,
        contentColor = rc.ink
    ) {
        BindWindowVolumeKeys(accent = accent)
        if (showMoodEditor) {
            TrackMoodEditorDialog(
                track = track,
                initialMood = trackMood,
                accent = accent,
                onDismiss = { showMoodEditor = false }
            )
        }
        Column(
            Modifier.fillMaxWidth().fillMaxHeight(0.88f).navigationBarsPadding()
                .padding(horizontal = 18.dp).padding(bottom = 16.dp)
        ) {
            Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(if (en) "Info / Tags" else "Инфо / Теги", color = rc.ink, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Box(Modifier.size(32.dp).clip(CircleShape).background(rc.ink.copy(alpha = 0.08f)).clickable { onDismiss() }, contentAlignment = Alignment.Center) {
                    IconClose(rc.ink.copy(alpha = 0.85f), 14.dp)
                }
            }

            val d = details
            if (d == null) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = accent) }
            } else {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                            .background(rc.cardBg)
                            .border(0.6.dp, rc.cardBorder, RoundedCornerShape(14.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(d.filePathDisplay, color = rc.ink.copy(alpha = 0.82f), fontSize = 11.5.sp, lineHeight = 16.sp)
                        val srStr = if (d.sampleRateHz > 0) String.format(Locale.US, "%.1f %s", d.sampleRateHz / 1000f, if (en) "kHz" else "кГц") else ""
                        val bitsStr = if (d.bitsPerSample > 0) "${d.bitsPerSample}${if (en) "bit" else "бит"}" else ""
                        val chStr = if (d.channels > 0) "${d.channels}${if (en) "ch" else "кан"}" else ""
                        val brStr = if (d.bitrateKbps > 0) "${d.bitrateKbps} kbps" else ""
                        val szStr = if (d.fileSizeBytes > 0L) String.format(Locale.US, "%.2f MB", d.fileSizeBytes / (1024.0 * 1024.0)) else ""
                        val specLine = listOf(d.codec, fmtTime(d.durationMs), srStr, bitsStr, chStr, brStr, szStr).filter { it.isNotEmpty() }.joinToString(" · ")
                        Text(specLine, color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold, lineHeight = 17.sp)
                    }

                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                            .background(rc.cardBg)
                            .border(0.6.dp, rc.cardBorder, RoundedCornerShape(14.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(if (en) "DJ Analysis & Stats" else "DJ-параметры и статистика", color = rc.ink.copy(alpha = 0.56f), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            if (!track.isRadio) {
                                Text(
                                    if (reanalyzing) (if (en) "Analyzing..." else "Анализ...") else (if (en) "Re-analyze" else "Переанализ"),
                                    color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.Bold,
                                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled = !reanalyzing) {
                                        Haptics.tick(ctx, view); reanalyzing = true
                                        DjEngine.reanalyzeTrackNow(ctx, track) { upd ->
                                            reanalyzing = false
                                            if (upd != null) { onTrackUpdated(upd); AppToast.show(if (en) "Track re-analyzed" else "Анализ обновлён") }
                                        }
                                    }.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        val djLine = buildList {
                            if (track.bpm > 0f) add("${String.format(Locale.US, "%.1f", track.bpm)} BPM")
                            if (track.key.isNotEmpty()) add("Key ${track.key}")
                            add("LUFS ${String.format(Locale.US, "%.1f", track.lufs)}")
                            add("${(track.energy * 100).roundToInt()}% Energy")
                        }.joinToString(" · ")
                        Text(djLine, color = rc.ink, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                        val cueLine = buildList {
                            if (track.cueInMs > 0L) add("Cue In ${fmtTime(track.cueInMs)}")
                            if (track.midOutMs > 0L) add("Mid ${fmtTime(track.midOutMs)}")
                            if (track.cueOutMs > 0L) add("Cue Out ${fmtTime(track.cueOutMs)}")
                        }.joinToString(" · ")
                        if (cueLine.isNotEmpty()) Text(cueLine, color = rc.ink.copy(alpha = 0.62f), fontSize = 11.5.sp)
                        Text(
                            if (en) "Plays: $plays · Last played: $lastStr" else "Воспр. раз: $plays · Посл.: $lastStr",
                            color = rc.ink.copy(alpha = 0.68f), fontSize = 11.5.sp
                        )

                        if (!track.isRadio) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp)
                                    .height(0.6.dp)
                                    .background(rc.ink.copy(alpha = 0.08f))
                            )
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                val srcBadge = when {
                                    trackMood == null -> ""
                                    trackMood.isManual -> if (en) " · Manual" else " · Вручную"
                                    trackMood.hasLyrics -> if (en) " · Lyrics + AI" else " · Текст + AI"
                                    else -> " · AI"
                                }
                                Text(
                                    (if (en) "Mood & Valence" else "Настроение и Valence") + srcBadge,
                                    color = rc.ink.copy(alpha = 0.56f),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                                )
                                Text(
                                    if (trackMood != null) (if (en) "Edit" else "Изменить") else (if (en) "Set" else "Задать"),
                                    color = accent,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { Haptics.tick(ctx, view); showMoodEditor = true }
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                            if (trackMood != null) {
                                val vPct = (trackMood.valence * 100f).roundToInt().coerceIn(0, 100)
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box(
                                        Modifier
                                            .weight(1f)
                                            .height(6.dp)
                                            .clip(RoundedCornerShape(50))
                                            .background(rc.ink.copy(alpha = 0.10f))
                                    ) {
                                        Box(
                                            Modifier
                                                .fillMaxWidth((trackMood.valence).coerceIn(0.04f, 1f))
                                                .fillMaxHeight()
                                                .clip(RoundedCornerShape(50))
                                                .background(accent)
                                        )
                                    }
                                    Text(
                                        "$vPct% · ${TrackMoodStore.valenceLabel(trackMood.valence, en)}",
                                        color = rc.ink.copy(alpha = 0.84f),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                }
                                if (trackMood.tags.isNotEmpty()) {
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        items(trackMood.tags, key = { it }) { tag ->
                                            Box(
                                                Modifier
                                                    .clip(RoundedCornerShape(50))
                                                    .background(accent.copy(alpha = 0.16f))
                                                    .border(0.6.dp, accent.copy(alpha = 0.36f), RoundedCornerShape(50))
                                                    .clickable { Haptics.tick(ctx, view); showMoodEditor = true }
                                                    .padding(horizontal = 9.dp, vertical = 3.dp)
                                            ) {
                                                Text(
                                                    TrackMoodStore.displayMood(tag, en),
                                                    color = accent,
                                                    fontSize = 10.5.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        }
                                    }
                                }
                            } else {
                                Text(
                                    if (en) "Not indexed yet — tap Set or run Mood scan in AI settings"
                                    else "Не определено — нажми «Задать» или запусти скан настроений в AI-настройках",
                                    color = rc.ink.copy(alpha = 0.50f),
                                    fontSize = 11.sp,
                                    lineHeight = 14.sp
                                )
                            }
                        }
                    }

                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                            .background(rc.cardBg)
                            .border(0.6.dp, rc.cardBorder, RoundedCornerShape(14.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TagKeyValRow(if (en) "Title" else "Название", d.title, accent)
                        TagKeyValRow(if (en) "Artist" else "Исполнитель", d.artist, accent, clickable = d.artist.isNotBlank()) { onGoArtist(splitTrackArtists(d.artist).firstOrNull() ?: d.artist) }
                        TagKeyValRow(if (en) "Album" else "Альбом", d.album.ifBlank { "—" }, accent, clickable = d.album.isNotBlank()) { onGoAlbum(d.album) }
                        if (d.albumArtist.isNotBlank()) TagKeyValRow(if (en) "Album Artist" else "Исп. альбома", d.albumArtist, accent)
                        TagKeyValRow(if (en) "Genre" else "Жанр", if (d.genre.isBlank()) "—" else GenreStore.displayGenre(d.genre, en), accent, clickable = d.genre.isNotBlank()) { onGoGenre(GenreStore.normalizeGenre(d.genre).ifBlank { d.genre }) }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Box(Modifier.weight(1f)) { TagKeyValRow(if (en) "Track" else "Трек", d.trackNumber.ifBlank { "—" }, accent) }
                            Box(Modifier.weight(1f)) { TagKeyValRow(if (en) "Disc" else "Диск", d.discNumber.ifBlank { "—" }, accent) }
                            Box(Modifier.weight(1f)) { TagKeyValRow(if (en) "Year" else "Год", d.year.ifBlank { "—" }, accent) }
                        }
                        if (d.composer.isNotBlank()) TagKeyValRow(if (en) "Composer" else "Композитор", d.composer, accent)
                        if (d.comment.isNotBlank()) TagKeyValRow(if (en) "Comment" else "Комментарий", d.comment, accent)
                        val artDesc = if (d.artWidth > 0) "${d.artWidth}×${d.artHeight} ${d.artMime} (${d.artSizeBytes / 1024} KB)" else (if (en) "No cover" else "Нет обложки")
                        TagKeyValRow(if (en) "Cover Art" else "Обложка", artDesc, accent, clickable = true) { onOpenCoverPicker() }
                    }
                }

                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = {
                            Haptics.tick(ctx, view); searchingTags = true
                            scope.launch { onlineResults = TrackFileTagger.searchOnlineTags(track); searchingTags = false }
                        },
                        enabled = !searchingTags, shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1f).height(46.dp)
                    ) {
                        if (searchingTags) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = accent)
                        else Text(if (en) "Search Tags" else "Поиск тегов", color = rc.ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Button(
                        onClick = { Haptics.tick(ctx, view); onOpenEditTags() },
                        colors = ButtonDefaults.buttonColors(containerColor = accent),
                        shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1.1f).height(46.dp)
                    ) { Text(if (en) "Edit Tags" else "Изм. теги", color = onAccentColor(accent), fontSize = 13.5.sp, fontWeight = FontWeight.Bold) }
                }
            }
        }
    }

    onlineResults?.let { cands ->
        AlertDialog(
            onDismissRequest = { onlineResults = null },
            containerColor = rc.dialogBg, titleContentColor = rc.ink, textContentColor = rc.ink,
            title = { Text(if (en) "Matched Tags" else "Найденные теги", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = {
                if (cands.isEmpty()) Text(if (en) "Nothing found online" else "Ничего не найдено онлайн", color = rc.ink.copy(alpha = 0.65f))
                else Column(Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    cands.forEach { c ->
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).background(rc.ink.copy(alpha = 0.06f))
                                .clickable {
                                    Haptics.snap(ctx, view); onlineResults = null
                                    val curD = details
                                    val edit = TrackTagEdit(
                                        c.title.ifBlank { curD?.title ?: track.title }, c.artist.ifBlank { curD?.artist ?: track.artist },
                                        c.album.ifBlank { curD?.album ?: track.album }, curD?.albumArtist.orEmpty(),
                                        c.genre.ifBlank { curD?.genre ?: track.genre }, c.year.ifBlank { curD?.year.orEmpty() },
                                        c.trackNumber.ifBlank { curD?.trackNumber.orEmpty() }, curD?.discNumber.orEmpty(),
                                        curD?.composer.orEmpty(), curD?.comment.orEmpty()
                                    )
                                    fun commit(writeFile: Boolean) {
                                        scope.launch {
                                            val wrote = if (writeFile) TrackFileTagger.writeTagsToFile(ctx, track, edit, CoverWriteAction.Keep) else false
                                            val prev = TrackMetaStore.getOverride(track.id) ?: TrackMetaOverride()
                                            TrackMetaStore.saveOverride(ctx, track.id, prev.copy(title = edit.title, artist = edit.artist, album = edit.album, genre = edit.genre, year = edit.year, trackNumber = edit.trackNumber))
                                            val upd = track.copy(title = edit.title, artist = edit.artist, album = edit.album, genre = edit.genre)
                                            DjEngine.updateTrackMetadata(ctx, upd, coverChanged = false); onTrackUpdated(upd)
                                            AppToast.show(if (wrote) (if (en) "Tags written to file" else "Теги записаны в файл") else (if (en) "Tags applied" else "Теги применены"))
                                        }
                                    }
                                    if (TrackFileTagger.supportsDirectFileWrite(track)) onRequestFileWrite(track.uri) { ok -> commit(ok) } else commit(false)
                                }.padding(10.dp)
                        ) {
                            Text(c.title, color = rc.ink, fontSize = 13.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${c.artist}${if (c.album.isNotBlank()) " · ${c.album}" else ""}", color = rc.ink.copy(alpha = 0.72f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOf(c.genre, c.year, c.source).filter { it.isNotEmpty() }.joinToString(" · "), color = accent, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { onlineResults = null }) { Text(if (en) "Close" else "Закрыть", color = accent) } }
        )
    }
}

@Composable
private fun TagKeyValRow(label: String, value: String, accent: Color, clickable: Boolean = false, onClick: () -> Unit = {}) {
    val rc = LocalResonaColors.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).then(if (clickable) Modifier.clickable { onClick() } else Modifier).padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = rc.ink.copy(alpha = 0.48f), fontSize = 10.5.sp, fontWeight = FontWeight.Medium)
            Text(value, color = if (clickable) accent else rc.ink, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (clickable) IconChevronRight(accent.copy(alpha = 0.75f), 14.dp)
    }
}

private val CAMELOT_KEYS = listOf(
    "", "1A", "2A", "3A", "4A", "5A", "6A", "7A", "8A", "9A", "10A", "11A", "12A",
    "1B", "2B", "3B", "4B", "5B", "6B", "7B", "8B", "9B", "10B", "11B", "12B"
)

private val QUICK_GENRES = listOf(
    "Phonk", "Drum & Bass", "Color Bass / Melodic", "Dubstep / Bass",
    "Hyperpop / Digicore", "Electronic", "House", "Synthwave / Retrowave",
    "Lo-Fi / Chill", "Indie", "Alternative", "Post-Punk", "Rock",
    "Hip-Hop / Rap", "Pop", "Soundtrack / OST"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackTagEditorSheet(
    track: Track,
    accent: Color,
    onRequestFileWrite: (Uri, (Boolean) -> Unit) -> Unit,
    onSaved: (Track) -> Unit,
    onDismiss: () -> Unit
) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    var loaded by remember(track.id) { mutableStateOf(false) }
    var title by remember(track.id) { mutableStateOf(track.title) }
    var artist by remember(track.id) { mutableStateOf(track.artist) }
    var album by remember(track.id) { mutableStateOf(track.album) }
    var albumArtist by remember(track.id) { mutableStateOf("") }
    var genre by remember(track.id) { mutableStateOf(track.genre) }
    var year by remember(track.id) { mutableStateOf("") }
    var trackNum by remember(track.id) { mutableStateOf("") }
    var discNum by remember(track.id) { mutableStateOf("") }
    var composer by remember(track.id) { mutableStateOf("") }
    var comment by remember(track.id) { mutableStateOf("") }

    var showDjSection by remember { mutableStateOf(false) }
    var bpmText by remember(track.id) { mutableStateOf(if (track.bpm > 0f) String.format(Locale.US, "%.1f", track.bpm) else "") }
    var camelotKey by remember(track.id) { mutableStateOf(track.key) }
    var cueInText by remember(track.id) { mutableStateOf(if (track.cueInMs > 0L) String.format(Locale.US, "%.1f", track.cueInMs / 1000.0) else "0") }
    var cueOutText by remember(track.id) { mutableStateOf(if (track.cueOutMs > 0L) String.format(Locale.US, "%.1f", track.cueOutMs / 1000.0) else "") }
    var midOutText by remember(track.id) { mutableStateOf(if (track.midOutMs > 0L) String.format(Locale.US, "%.1f", track.midOutMs / 1000.0) else "") }

    val canWriteFile = remember(track.id) { TrackFileTagger.supportsDirectFileWrite(track) }
    var writeToFile by remember(track.id) { mutableStateOf(canWriteFile) }
    var saving by remember { mutableStateOf(false) }
    val tapTimes = remember { ArrayDeque<Long>() }

    LaunchedEffect(track.id) {
        val d = TrackFileTagger.readTrackTagDetails(ctx, track)
        title = d.title; artist = d.artist; album = d.album; albumArtist = d.albumArtist
        genre = d.genre; year = d.year; trackNum = d.trackNumber; discNum = d.discNumber
        composer = d.composer; comment = d.comment
        loaded = true
    }

    val fc = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = accent, unfocusedBorderColor = rc.ink.copy(alpha = 0.18f),
        focusedTextColor = rc.ink, unfocusedTextColor = rc.ink, cursorColor = accent,
        focusedContainerColor = rc.ink.copy(alpha = 0.05f), unfocusedContainerColor = rc.ink.copy(alpha = 0.03f)
    )

    fun performSave(allowFileWrite: Boolean) {
        saving = true
        scope.launch {
            try {
            val edit = TrackTagEdit(
                title = title.trim().ifEmpty { track.title },
                artist = artist.trim().ifEmpty { "Unknown" },
                album = album.trim(), albumArtist = albumArtist.trim(),
                genre = genre.trim(), year = year.trim(),
                trackNumber = trackNum.trim(), discNumber = discNum.trim(),
                composer = composer.trim(), comment = comment.trim()
            )
            val wroteFile = if (allowFileWrite && canWriteFile) {
                TrackFileTagger.writeTagsToFile(ctx, track, edit, CoverWriteAction.Keep)
            } else false

            val prevOv = TrackMetaStore.getOverride(track.id) ?: TrackMetaOverride()
            TrackMetaStore.saveOverride(
                ctx, track.id,
                prevOv.copy(
                    title = edit.title, artist = edit.artist, album = edit.album,
                    albumArtist = edit.albumArtist, genre = edit.genre, year = edit.year,
                    trackNumber = edit.trackNumber, discNumber = edit.discNumber,
                    composer = edit.composer, comment = edit.comment
                )
            )

            val maxDur = track.durationMs.coerceAtLeast(0L)
            val newBpm = bpmText.trim().let { s ->
                if (s.isEmpty()) 0f else s.replace(',', '.').toFloatOrNull()?.coerceIn(40f, 240f) ?: track.bpm
            }
            val newCueIn = cueInText.trim().let { s ->
                if (s.isEmpty()) 0L else s.replace(',', '.').toDoubleOrNull()?.let { (it * 1000.0).toLong().coerceIn(0L, maxDur) } ?: track.cueInMs.coerceIn(0L, maxDur)
            }
            val newCueOut = cueOutText.trim().let { s ->
                if (s.isEmpty()) 0L else s.replace(',', '.').toDoubleOrNull()?.let { (it * 1000.0).toLong().coerceIn(0L, maxDur) } ?: track.cueOutMs.coerceIn(0L, maxDur)
            }
            val newMidOut = midOutText.trim().let { s ->
                if (s.isEmpty()) 0L else s.replace(',', '.').toDoubleOrNull()?.let { (it * 1000.0).toLong().coerceIn(0L, maxDur) } ?: track.midOutMs.coerceIn(0L, maxDur)
            }

            val djChanged = newBpm != track.bpm || camelotKey != track.key || newCueIn != track.cueInMs || newCueOut != track.cueOutMs || newMidOut != track.midOutMs
            if (djChanged && !track.isRadio) {
                withContext(Dispatchers.IO) {
                    TrackRepository.saveManualDjMeta(ctx, track, newBpm, camelotKey, newCueIn, newCueOut, newMidOut)
                }
            }

            val updated = track.copy(
                title = edit.title, artist = edit.artist, album = edit.album, genre = edit.genre,
                bpm = newBpm, key = camelotKey, cueInMs = newCueIn, cueOutMs = newCueOut, midOutMs = newMidOut
            )
            DjEngine.updateTrackMetadata(ctx, updated, coverChanged = false)
            AppToast.show(
                when {
                    wroteFile -> if (en) "Tags written to file" else "Теги записаны в файл"
                    allowFileWrite && canWriteFile -> if (en) "Saved in Resona (file write denied)" else "Сохранено в Resona (нет записи в файл)"
                    else -> if (en) "Saved in Resona" else "Сохранено в Resona"
                }
            )
            onSaved(updated)
            onDismiss()
            } finally {
                saving = false
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = rc.sheetBg,
        contentColor = rc.ink
    ) {
        BindWindowVolumeKeys(accent = accent)
        Column(
            Modifier.fillMaxWidth().fillMaxHeight(0.90f).imePadding().navigationBarsPadding()
                .padding(horizontal = 18.dp).padding(bottom = 14.dp)
        ) {
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(if (en) "Edit Tags" else "Редактор тегов", color = rc.ink, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Box(Modifier.size(32.dp).clip(CircleShape).background(rc.ink.copy(alpha = 0.08f)).clickable { onDismiss() }, contentAlignment = Alignment.Center) {
                    IconClose(rc.ink.copy(alpha = 0.85f), 14.dp)
                }
            }

            if (!loaded) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = accent) }
            } else {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(title, { title = it }, label = { Text(if (en) "Title" else "Название", fontSize = 12.sp) }, singleLine = true, shape = RoundedCornerShape(12.dp), colors = fc, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(artist, { artist = it }, label = { Text(if (en) "Artist" else "Исполнитель", fontSize = 12.sp) }, singleLine = true, shape = RoundedCornerShape(12.dp), colors = fc, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(album, { album = it }, label = { Text(if (en) "Album" else "Альбом", fontSize = 12.sp) }, singleLine = true, shape = RoundedCornerShape(12.dp), colors = fc, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(albumArtist, { albumArtist = it }, label = { Text(if (en) "Album Artist" else "Исполнитель альбома", fontSize = 12.sp) }, singleLine = true, shape = RoundedCornerShape(12.dp), colors = fc, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(genre, { genre = it }, label = { Text(if (en) "Genre" else "Жанр", fontSize = 12.sp) }, singleLine = true, shape = RoundedCornerShape(12.dp), colors = fc, modifier = Modifier.fillMaxWidth())

                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        items(QUICK_GENRES, key = { it }) { g ->
                            val disp = GenreStore.displayGenre(g, en)
                            val sel = GenreStore.normalizeGenre(genre).equals(g, true)
                            Box(
                                Modifier.clip(RoundedCornerShape(50))
                                    .background(if (sel) accent else rc.ink.copy(alpha = 0.08f))
                                    .clickable { Haptics.tick(ctx, view); genre = disp }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            ) { Text(disp, color = if (sel) onAccentColor(accent) else rc.ink.copy(alpha = 0.84f), fontSize = 10.5.sp, fontWeight = FontWeight.Bold) }
                        }
                    }

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(year, { year = it.take(10) }, label = { Text(if (en) "Year" else "Год", fontSize = 11.5.sp) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), shape = RoundedCornerShape(12.dp), colors = fc, modifier = Modifier.weight(1f))
                        OutlinedTextField(trackNum, { trackNum = it.take(8) }, label = { Text(if (en) "Track #" else "Трек №", fontSize = 11.5.sp) }, singleLine = true, shape = RoundedCornerShape(12.dp), colors = fc, modifier = Modifier.weight(1f))
                        OutlinedTextField(discNum, { discNum = it.take(6) }, label = { Text(if (en) "Disc #" else "Диск №", fontSize = 11.5.sp) }, singleLine = true, shape = RoundedCornerShape(12.dp), colors = fc, modifier = Modifier.weight(1f))
                    }
                    OutlinedTextField(composer, { composer = it }, label = { Text(if (en) "Composer" else "Композитор", fontSize = 12.sp) }, singleLine = true, shape = RoundedCornerShape(12.dp), colors = fc, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(comment, { comment = it }, label = { Text(if (en) "Comment" else "Комментарий", fontSize = 12.sp) }, maxLines = 3, shape = RoundedCornerShape(12.dp), colors = fc, modifier = Modifier.fillMaxWidth())

                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp))
                            .background(rc.cardBg)
                            .border(0.6.dp, accent.copy(alpha = 0.30f), RoundedCornerShape(13.dp))
                            .padding(12.dp)
                    ) {
                        Row(
                            Modifier.fillMaxWidth().clickable { Haptics.tick(ctx, view); showDjSection = !showDjSection },
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(if (en) "DJ Parameters (BPM, Key, Cues)" else "DJ-параметры (BPM, ключ, точки)", color = accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            Text(if (showDjSection) "▴" else "▾", color = accent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        }
                        AnimatedVisibility(visible = showDjSection) {
                            Column(Modifier.fillMaxWidth().padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        bpmText, { bpmText = it }, label = { Text("BPM", fontSize = 12.sp) },
                                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                        shape = RoundedCornerShape(12.dp), colors = fc, modifier = Modifier.weight(1f)
                                    )
                                    Button(
                                        onClick = {
                                            Haptics.snap(ctx, view)
                                            val now = android.os.SystemClock.elapsedRealtime()
                                            if (tapTimes.isNotEmpty() && now - tapTimes.last() > 2500L) tapTimes.clear()
                                            tapTimes.addLast(now)
                                            while (tapTimes.size > 8) tapTimes.removeFirst()
                                            if (tapTimes.size >= 2) {
                                                val span = tapTimes.last() - tapTimes.first()
                                                if (span > 200L) {
                                                    val bpm = ((tapTimes.size - 1) * 60_000.0 / span).coerceIn(50.0, 220.0)
                                                    bpmText = String.format(Locale.US, "%.1f", bpm)
                                                }
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = accent.copy(alpha = 0.22f)),
                                        shape = RoundedCornerShape(12.dp), modifier = Modifier.height(52.dp)
                                    ) { Text("TAP BPM", color = accent, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold) }
                                }

                                Text(if (en) "Camelot Key" else "Тональность (Camelot)", color = rc.ink.copy(alpha = 0.62f), fontSize = 11.sp)
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(CAMELOT_KEYS, key = { it }) { k ->
                                        val sel = camelotKey.equals(k, true)
                                        Box(
                                            Modifier.clip(RoundedCornerShape(8.dp))
                                                .background(if (sel) accent else rc.ink.copy(alpha = 0.08f))
                                                .clickable { Haptics.tick(ctx, view); camelotKey = k }
                                                .padding(horizontal = 10.dp, vertical = 6.dp)
                                        ) { Text(k.ifEmpty { "—" }, color = if (sel) onAccentColor(accent) else rc.ink, fontSize = 11.5.sp, fontWeight = FontWeight.Bold) }
                                    }
                                }

                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(cueInText, { cueInText = it }, label = { Text("Cue In (s)", fontSize = 11.sp) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), shape = RoundedCornerShape(12.dp), colors = fc, modifier = Modifier.weight(1f))
                                    OutlinedTextField(midOutText, { midOutText = it }, label = { Text("Mid (s)", fontSize = 11.sp) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), shape = RoundedCornerShape(12.dp), colors = fc, modifier = Modifier.weight(1f))
                                    OutlinedTextField(cueOutText, { cueOutText = it }, label = { Text("Cue Out (s)", fontSize = 11.sp) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), shape = RoundedCornerShape(12.dp), colors = fc, modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }

                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(rc.cardBg).padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(if (en) "Write directly to audio file" else "Записать прямо в аудиофайл", color = rc.ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                if (canWriteFile) (if (en) "Lossless FLAC / MP3 tag write" else "Прямая запись в FLAC / MP3 (запросит доступ)")
                                else (if (en) "Saved inside Resona (file write: FLAC/MP3)" else "Сохранится в Resona (запись в файл: FLAC/MP3)"),
                                color = rc.ink.copy(alpha = 0.54f), fontSize = 10.5.sp
                            )
                        }
                        Switch(checked = writeToFile && canWriteFile, enabled = canWriteFile, onCheckedChange = { writeToFile = it }, colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = onAccentColor(accent), uncheckedTrackColor = rc.chipBg, uncheckedThumbColor = rc.inkAlpha(0.55f), uncheckedBorderColor = rc.cardBorder))
                    }
                }

                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = onDismiss, shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(0.85f).height(46.dp)) {
                        Text(if (en) "Cancel" else "Отмена", color = rc.ink)
                    }
                    Button(
                        onClick = {
                            Haptics.snap(ctx, view)
                            if (writeToFile && canWriteFile) onRequestFileWrite(track.uri) { ok -> performSave(ok) }
                            else performSave(false)
                        },
                        enabled = !saving, colors = ButtonDefaults.buttonColors(containerColor = accent),
                        shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1.25f).height(46.dp)
                    ) {
                        if (saving) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = onAccentColor(accent))
                        else Text(if (en) "Save" else "Сохранить", color = onAccentColor(accent), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CoverArtPickerSheet(
    track: Track,
    accent: Color,
    onRequestFileWrite: (Uri, (Boolean) -> Unit) -> Unit,
    onPickGalleryImage: ((Uri) -> Unit) -> Unit,
    onDismiss: () -> Unit
) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    var highRes by remember { mutableStateOf(true) }
    var searchQuery by remember(track.id) {
        mutableStateOf("${splitTrackArtists(track.artist).firstOrNull().orEmpty()} ${track.title}".trim())
    }
    var searchNonce by remember { mutableIntStateOf(0) }
    var loadingOnline by remember { mutableStateOf(true) }
    var onlineCovers by remember(track.id) { mutableStateOf<List<OnlineCoverCandidate>>(emptyList()) }
    var tagCover by remember(track.id) { mutableStateOf<Triple<ImageBitmap, Int, Int>?>(null) }
    var applying by remember { mutableStateOf(false) }

    val canWriteFile = remember(track.id) { TrackFileTagger.supportsDirectFileWrite(track) }
    var embedInFile by remember(track.id) { mutableStateOf(canWriteFile) }

    LaunchedEffect(track.id) {
        val raw = TrackFileTagger.extractEmbeddedTagCoverOnly(ctx, track)
        if (raw != null) {
            val bmp = withContext(Dispatchers.Default) {
                decodeSampledPreview(raw.first, 420)
            }
            if (bmp != null) tagCover = Triple(bmp, raw.second, raw.third)
        }
    }

    LaunchedEffect(track.id, highRes, searchNonce) {
        loadingOnline = true
        onlineCovers = TrackFileTagger.searchOnlineCovers(searchQuery, highRes)
        loadingOnline = false
    }

    fun applyCover(action: CoverWriteAction, allowWrite: Boolean) {
        applying = true
        scope.launch {
            try {
                val wrote = if (allowWrite && canWriteFile) {
                    TrackFileTagger.writeTagsToFile(ctx, track, null, action)
                } else false
                withContext(Dispatchers.IO) {
                    when (action) {
                        is CoverWriteAction.Remove -> TrackMetaStore.setCoverRemoved(ctx, track.id, true)
                        is CoverWriteAction.Replace -> TrackMetaStore.saveCustomCover(ctx, track.id, action.jpegBytes)
                        is CoverWriteAction.Keep -> TrackMetaStore.clearCustomCover(ctx, track.id)
                    }
                }
                DjEngine.updateTrackMetadata(ctx, track, coverChanged = true)
                AppToast.show(
                    when {
                        action is CoverWriteAction.Remove -> if (en) "Cover removed" else "Обложка удалена"
                        wrote -> if (en) "Cover embedded in file" else "Обложка вшита в файл"
                        else -> if (en) "Cover updated" else "Обложка обновлена"
                    }
                )
                onDismiss()
            } finally {
                applying = false
            }
        }
    }

    fun triggerApply(action: CoverWriteAction) {
        if (embedInFile && canWriteFile && action !is CoverWriteAction.Keep) {
            onRequestFileWrite(track.uri) { ok -> applyCover(action, ok) }
        } else {
            applyCover(action, false)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = rc.sheetBg,
        contentColor = rc.ink
    ) {
        BindWindowVolumeKeys(accent = accent)
        Column(
            Modifier.fillMaxWidth().fillMaxHeight(0.90f).imePadding().navigationBarsPadding()
                .padding(horizontal = 18.dp).padding(bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text(if (en) "Cover Art" else "Выбор обложки", color = rc.ink, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Text("${track.artist} — ${track.title}", color = rc.ink.copy(alpha = 0.56f), fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Box(Modifier.size(32.dp).clip(CircleShape).background(rc.ink.copy(alpha = 0.08f)).clickable { onDismiss() }, contentAlignment = Alignment.Center) {
                    IconClose(rc.ink.copy(alpha = 0.85f), 14.dp)
                }
            }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = searchQuery, onValueChange = { searchQuery = it },
                    placeholder = { Text(if (en) "Search cover..." else "Поиск обложки...", fontSize = 12.5.sp) },
                    singleLine = true, shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = accent, unfocusedBorderColor = rc.ink.copy(alpha = 0.18f), focusedTextColor = rc.ink, unfocusedTextColor = rc.ink, cursorColor = accent),
                    modifier = Modifier.weight(1f)
                )
                Box(Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(accent.copy(alpha = 0.18f)).clickable { Haptics.tick(ctx, view); searchNonce++ }, contentAlignment = Alignment.Center) {
                    IconSearch(accent, 20.dp)
                }
            }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Row(Modifier.clip(RoundedCornerShape(10.dp)).clickable { Haptics.tick(ctx, view); highRes = !highRes }.padding(2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Checkbox(checked = highRes, onCheckedChange = null, colors = CheckboxDefaults.colors(checkedColor = accent, checkmarkColor = onAccentColor(accent), uncheckedColor = rc.ink.copy(alpha = 0.5f)))
                    Text(if (en) "High resolution" else "Высокое разрешение", color = rc.ink, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                }
                if (canWriteFile) {
                    Row(Modifier.clip(RoundedCornerShape(10.dp)).clickable { Haptics.tick(ctx, view); embedInFile = !embedInFile }.padding(2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Checkbox(checked = embedInFile, onCheckedChange = null, colors = CheckboxDefaults.colors(checkedColor = accent, checkmarkColor = onAccentColor(accent), uncheckedColor = rc.ink.copy(alpha = 0.5f)))
                        Text(if (en) "Write to file" else "В файл", color = rc.ink.copy(alpha = 0.85f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            if (applying) {
                LinearProgressIndicator(color = accent, trackColor = rc.ink.copy(alpha = 0.12f), modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(50)))
            }

            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(
                        Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(14.dp))
                            .background(rc.ink.copy(alpha = 0.06f))
                            .border(0.7.dp, rc.cardBorder, RoundedCornerShape(14.dp))
                            .clickable(enabled = !applying) { Haptics.snap(ctx, view); triggerApply(CoverWriteAction.Remove) },
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center
                    ) {
                        IconClose(rc.ink.copy(alpha = 0.55f), 28.dp)
                        Spacer(Modifier.height(8.dp))
                        Text(if (en) "No cover" else "Нет обложки", color = rc.ink.copy(alpha = 0.85f), fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                    }

                    Box(
                        Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(14.dp))
                            .background(rc.ink.copy(alpha = 0.06f))
                            .border(0.7.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                            .clickable(enabled = !applying && tagCover != null) { Haptics.snap(ctx, view); applyCover(CoverWriteAction.Keep, false) },
                        contentAlignment = Alignment.Center
                    ) {
                        val tc = tagCover
                        if (tc != null) {
                            Image(tc.first, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            Box(
                                Modifier.align(Alignment.BottomStart).padding(7.dp)
                                    .clip(RoundedCornerShape(7.dp)).background(Color.Black.copy(alpha = 0.72f))
                                    .padding(horizontal = 7.dp, vertical = 3.dp)
                            ) { Text("${if (en) "Tag" else "Из тега"} · ${tc.second}×${tc.third}", color = rc.ink, fontSize = 10.sp, fontWeight = FontWeight.Bold) }
                        } else {
                            Text(if (en) "No tag cover" else "Нет в теге", color = rc.ink.copy(alpha = 0.45f), fontSize = 12.sp, textAlign = TextAlign.Center)
                        }
                    }
                }

                if (loadingOnline) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = accent) }
                } else {
                    onlineCovers.chunked(2).forEach { pair ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            pair.forEach { cand ->
                                OnlineCoverTile(cand = cand, accent = accent, enabled = !applying, modifier = Modifier.weight(1f)) {
                                    Haptics.snap(ctx, view); applying = true
                                    scope.launch {
                                        val res = TrackFileTagger.downloadCoverBytes(cand.fullUrl, if (highRes) 1200 else 640)
                                        if (res == null) {
                                            applying = false
                                            AppToast.show(if (en) "Failed to download cover" else "Не удалось скачать обложку", isError = true)
                                        } else triggerApply(CoverWriteAction.Replace(res.first, res.second, res.third))
                                    }
                                }
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }

            Button(
                onClick = {
                    Haptics.tick(ctx, view)
                    onPickGalleryImage { uri ->
                        applying = true
                        scope.launch {
                            val res = TrackFileTagger.decodeUriToCoverBytes(ctx, uri, if (highRes) 1200 else 800)
                            if (res == null) {
                                applying = false
                                AppToast.show(if (en) "Couldn't read image" else "Не удалось открыть картинку", isError = true)
                            } else triggerApply(CoverWriteAction.Replace(res.first, res.second, res.third))
                        }
                    }
                },
                enabled = !applying, colors = ButtonDefaults.buttonColors(containerColor = accent),
                shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().height(46.dp)
            ) { Text(if (en) "Pick from Gallery" else "Выбрать из галереи", color = onAccentColor(accent), fontSize = 14.sp, fontWeight = FontWeight.Bold) }
        }
    }
}

private fun decodeSampledPreview(bytes: ByteArray, reqDim: Int): ImageBitmap? = runCatching {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    var s = 1
    val m = maxOf(opts.outWidth, opts.outHeight)
    while (m / (s * 2) >= reqDim) s *= 2
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s })?.asImageBitmap()
}.getOrNull()

private val coverPreviewHttp by lazy { AppHttp.withTimeouts(5, 8, 8) }

@Composable
private fun OnlineCoverTile(
    cand: OnlineCoverCandidate, accent: Color, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit
) {
    val rc = LocalResonaColors.current
    var bmp by remember(cand.previewUrl) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(cand.previewUrl) {
        bmp = withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder().url(cand.previewUrl).header("User-Agent", "Resona/5.7").build()
                coverPreviewHttp.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) return@use null
                    val bytes = r.body?.bytes() ?: return@use null
                    decodeSampledPreview(bytes, 320)
                }
            }.getOrNull()
        }
    }
    Box(
        modifier.aspectRatio(1f).clip(RoundedCornerShape(14.dp))
            .background(rc.cardBg)
            .border(0.6.dp, rc.cardBorder, RoundedCornerShape(14.dp))
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        val img = bmp
        if (img != null) Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = accent.copy(alpha = 0.6f))
        Box(
            Modifier.align(Alignment.BottomStart).padding(7.dp)
                .clip(RoundedCornerShape(7.dp)).background(Color.Black.copy(alpha = 0.72f))
                .padding(horizontal = 7.dp, vertical = 3.dp)
        ) { Text("${cand.label} · ${cand.source}", color = rc.ink, fontSize = 9.5.sp, fontWeight = FontWeight.Bold) }
    }
}
