package com.aidj.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FoldersModalSheet(
    accent: Color,
    onApplied: () -> Unit,
    onDismiss: () -> Unit
) {
    val s = LocalStrings.current
    val ctx = LocalContext.current
    var folders by remember { mutableStateOf<List<AudioFolder>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var mode by remember { mutableStateOf(TrackRepository.getFolderMode(ctx)) }
    var selected by remember { mutableStateOf(TrackRepository.getSelectedFolders(ctx)) }

    LaunchedEffect(Unit) {
        val found = withContext(Dispatchers.IO) { TrackRepository.listAudioFolders(ctx) }
        folders = found
        if (mode == FolderMode.AUTO && selected.isEmpty()) {
            val sp = found.filter { it.path.contains("SpotifyFLAC", ignoreCase = true) }.map { it.path }.toSet()
            selected = sp.ifEmpty { found.map { it.path }.toSet() }
        } else if (mode == FolderMode.ALL) {
            selected = found.map { it.path }.toSet()
        }
        loading = false
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xFF11141D), contentColor = Color.White
    ) {
        BindWindowVolumeKeys(accent = accent)
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.80f).padding(horizontal = 20.dp).padding(bottom = 20.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text(s.musicFolders, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (mode == FolderMode.ALL) s.scanningAllFolders
                        else String.format(s.selectedFoldersCount, selected.size),
                        color = Color.White.copy(alpha = 0.58f), fontSize = 12.sp
                    )
                }
                TextButton(onClick = {
                    val allSelected = folders.isNotEmpty() && selected.size == folders.size
                    if (allSelected) {
                        mode = FolderMode.CUSTOM
                        selected = emptySet()
                    } else {
                        mode = FolderMode.ALL
                        selected = folders.map { it.path }.toSet()
                    }
                }) {
                    Text(
                        if (folders.isNotEmpty() && selected.size == folders.size) s.deselectAll else s.allFolders,
                        color = accent, fontWeight = FontWeight.Bold, fontSize = 12.sp
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            if (loading) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = accent)
                }
            } else if (folders.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(s.noAudioFolders, color = Color.White.copy(alpha = 0.6f), fontSize = 13.sp)
                }
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(folders, key = { it.path }) { f ->
                        val checked = f.path in selected
                        Row(
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                .background(if (checked) accent.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.04f))
                                .border(
                                    0.6.dp,
                                    if (checked) accent.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.08f),
                                    RoundedCornerShape(12.dp)
                                )
                                .clickable {
                                    val next = if (checked) selected - f.path else selected + f.path
                                    selected = next
                                    mode = if (next.size == folders.size) FolderMode.ALL else FolderMode.CUSTOM
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = null,
                                colors = CheckboxDefaults.colors(
                                    checkedColor = accent,
                                    checkmarkColor = Color(0xFF0A0B0F),
                                    uncheckedColor = Color.White.copy(alpha = 0.45f)
                                )
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(f.displayName, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(f.path, color = Color.White.copy(alpha = 0.52f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Spacer(Modifier.width(8.dp))
                            Text("${f.trackCount}", color = if (checked) accent else Color.White.copy(alpha = 0.6f), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = {
                        TrackRepository.setFolders(ctx, FolderMode.AUTO, emptySet())
                        onApplied()
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f)
                ) { Text(s.autoBtn, color = Color.White.copy(alpha = 0.85f)) }

                Button(
                    onClick = {
                        val finalMode = if (selected.isEmpty() || selected.size == folders.size) FolderMode.ALL else FolderMode.CUSTOM
                        TrackRepository.setFolders(ctx, finalMode, if (finalMode == FolderMode.CUSTOM) selected else emptySet())
                        onApplied()
                        onDismiss()
                    },
                    enabled = !loading,
                    modifier = Modifier.weight(1.4f),
                    colors = ButtonDefaults.buttonColors(containerColor = accent)
                ) {
                    val total = folders.filter { it.path in selected }.sumOf { it.trackCount }
                    Text(
                        if (selected.isEmpty()) s.applyAll else String.format(s.applyCountFmt, total),
                        color = Color(0xFF0A0B0F), fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
