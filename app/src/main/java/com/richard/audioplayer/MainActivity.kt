package com.richard.audioplayer

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.richard.audioplayer.data.*
import kotlinx.coroutines.delay
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.Locale
import kotlin.math.absoluteValue
import kotlin.math.roundToInt

private val DarkBg = Color(0xFF0A0E14)
private val CardBg = Color(0xFF131A24)
private val CardElevated = Color(0xFF1A2433)
private val AccentCyan = Color(0xFF22D3EE)
private val AccentBlue = Color(0xFF3B82F6)
private val TextMuted = Color(0xFF94A3B8)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = AccentCyan,
                    secondary = AccentBlue,
                    background = DarkBg,
                    surface = CardBg,
                    surfaceVariant = CardElevated
                )
            ) {
                RichardAudioPlayerApp()
            }
        }
    }
}

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RichardAudioPlayerApp() {
    val context = LocalContext.current
    val db = remember { OfflineDatabase(context) }

    val readPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
    var hasPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, readPerm) == PackageManager.PERMISSION_GRANTED)
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasPermission = it
    }

    var allTracks by remember { mutableStateOf<List<AudioTrack>>(emptyList()) }
    var folderMap by remember { mutableStateOf<Map<String, FolderNode>>(emptyMap()) }
    var currentFolderPath by remember { mutableStateOf("Music") }
    var currentTab by remember { mutableStateOf(AppTab.FOLDERS) }

    var viewMode by remember { mutableStateOf(FolderViewMode.GRID) }
    var sortMode by remember { mutableStateOf(FolderSortMode.ALPHABETICAL) }
    var searchQuery by remember { mutableStateOf("") }
    var isSearching by remember { mutableStateOf(false) }

    var favoriteFolders by remember { mutableStateOf(db.getFavoriteFolders()) }
    var favoriteSongs by remember { mutableStateOf(db.getFavoriteSongUris()) }
    var folderAliases by remember { mutableStateOf(db.getFolderAliases()) }
    var playlists by remember { mutableStateOf(db.getPlaylists()) }
    var history by remember { mutableStateOf(db.getHistory()) }

    var manualFolderTracks by remember { mutableStateOf<List<AudioTrack>>(emptyList()) }
    val folderPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
        treeUri?.let { uri ->
            try {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {}
            val picked = scanTreeUri(context, uri)
            manualFolderTracks = picked
            if (picked.isNotEmpty()) {
                db.upsertSongs(picked)
                allTracks = (allTracks + picked).distinctBy { it.uri }
                folderMap = buildFolderTree(context, allTracks)
            }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let {
            context.contentResolver.openOutputStream(it)?.use { out ->
                out.write(db.exportBackupJson().toByteArray())
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let {
            context.contentResolver.openInputStream(it)?.use { inp ->
                val text = BufferedReader(InputStreamReader(inp)).readText()
                db.importBackupJson(text)
                favoriteFolders = db.getFavoriteFolders()
                favoriteSongs = db.getFavoriteSongUris()
                folderAliases = db.getFolderAliases()
                playlists = db.getPlaylists()
            }
        }
    }

    var queueTracks by remember { mutableStateOf<List<AudioTrack>>(emptyList()) }
    var currentIndex by remember { mutableStateOf(-1) }
    var isPlaying by remember { mutableStateOf(false) }
    var shuffleEnabled by remember { mutableStateOf(false) }
    var repeatMode by remember { mutableStateOf(Player.REPEAT_MODE_OFF) }
    var playbackSpeed by remember { mutableStateOf(1.0f) }

    var showAudioFxDialog by remember { mutableStateOf(false) }
    var boostEnabled by remember { mutableStateOf(false) }
    var boostPercent by remember { mutableStateOf(0f) }
    var bassEnabled by remember { mutableStateOf(false) }
    var bassStrength by remember { mutableStateOf(0f) }
    var eqPresetIndex by remember { mutableStateOf(0) }
    var sleepMinutesLeft by remember { mutableStateOf(0) }

    var editTrackTarget by remember { mutableStateOf<AudioTrack?>(null) }
    var editTitle by remember { mutableStateOf("") }
    var editArtist by remember { mutableStateOf("") }
    var editAlbum by remember { mutableStateOf("") }
    var lyricsDialogTrack by remember { mutableStateOf<AudioTrack?>(null) }
    var renameFolderTarget by remember { mutableStateOf<FolderNode?>(null) }
    var renameFolderText by remember { mutableStateOf("") }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    val player = remember {
        ExoPlayer.Builder(context).build().apply {
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(playing: Boolean) { isPlaying = playing }
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    currentIndex = currentMediaItemIndex
                    if (currentIndex in queueTracks.indices) {
                        val t = queueTracks[currentIndex]
                        db.recordHistory(t)
                        history = db.getHistory()
                        db.setSetting("last_track_uri", t.uri.toString())
                    }
                }
            })
        }
    }

    val loudnessEnhancer = remember(player.audioSessionId) {
        try { LoudnessEnhancer(player.audioSessionId) } catch (_: Exception) { null }
    }
    val bassBoost = remember(player.audioSessionId) {
        try { BassBoost(0, player.audioSessionId) } catch (_: Exception) { null }
    }
    val equalizer = remember(player.audioSessionId) {
        try { Equalizer(0, player.audioSessionId) } catch (_: Exception) { null }
    }

    LaunchedEffect(boostEnabled, boostPercent, loudnessEnhancer) {
        loudnessEnhancer?.let {
            try {
                val gain = if (boostEnabled) (boostPercent / 100f * 1500f).roundToInt() else 0
                it.setTargetGain(gain)
                it.enabled = boostEnabled && gain > 0
            } catch (_: Exception) {}
        }
    }

    LaunchedEffect(bassEnabled, bassStrength, bassBoost) {
        bassBoost?.let {
            try {
                it.setStrength((bassStrength * 10f).roundToInt().coerceIn(0, 1000).toShort())
                it.enabled = bassEnabled && bassStrength > 0f
            } catch (_: Exception) {}
        }
    }

    LaunchedEffect(eqPresetIndex, equalizer) {
        equalizer?.let { eq ->
            try {
                val count = eq.numberOfPresets.toInt()
                if (count > 0) {
                    eq.enabled = true
                    eq.usePreset((eqPresetIndex % count).toShort())
                }
            } catch (_: Exception) {}
        }
    }

    LaunchedEffect(playbackSpeed) { player.setPlaybackSpeed(playbackSpeed) }

    LaunchedEffect(sleepMinutesLeft) {
        if (sleepMinutesLeft > 0) {
            delay(60_000L)
            sleepMinutesLeft = (sleepMinutesLeft - 1).coerceAtLeast(0)
            if (sleepMinutesLeft == 0) {
                player.pause()
                statusMessage = "Sleep timer finished"
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            try {
                db.setSetting("last_position_ms", player.currentPosition.toString())
                loudnessEnhancer?.release()
                bassBoost?.release()
                equalizer?.release()
            } catch (_: Exception) {}
            player.release()
        }
    }

    fun rescan() {
        val scanned = loadOfflineAudioTracks(context)
        db.upsertSongs(scanned)
        allTracks = (scanned + manualFolderTracks).distinctBy { it.uri }
        folderMap = buildFolderTree(context, allTracks)
        if (!folderMap.containsKey(currentFolderPath)) {
            currentFolderPath = folderMap.keys.firstOrNull() ?: "Music"
        }
    }

    LaunchedEffect(hasPermission) { if (hasPermission) rescan() }

    fun playTracks(tracks: List<AudioTrack>, startIndex: Int = 0, shuffle: Boolean = false) {
        if (tracks.isEmpty()) return
        queueTracks = tracks
        shuffleEnabled = shuffle
        player.shuffleModeEnabled = shuffle
        player.repeatMode = repeatMode
        player.setMediaItems(tracks.map { MediaItem.fromUri(it.uri) })
        player.prepare()
        val idx = if (shuffle) tracks.indices.random() else startIndex.coerceIn(tracks.indices)
        currentIndex = idx
        player.seekTo(idx, 0L)
        player.play()
        db.recordHistory(tracks[idx])
        history = db.getHistory()
    }

    val activeFolder = folderMap[currentFolderPath]
    val breadcrumbs = remember(currentFolderPath, folderAliases) { buildBreadcrumbs(currentFolderPath, folderAliases) }

    val displayedFolders = remember(folderMap, currentFolderPath, searchQuery, sortMode, currentTab, favoriteFolders, folderAliases) {
        val base = when (currentTab) {
            AppTab.FAVOURITES -> folderMap.values.filter { favoriteFolders.contains(it.path) }
            AppTab.FOLDERS -> activeFolder?.subfolders ?: folderMap.values.toList()
            else -> emptyList()
        }
        val filtered = if (searchQuery.isBlank()) base else {
            val q = searchQuery.trim().lowercase()
            folderMap.values.filter { (folderAliases[it.path] ?: it.name).lowercase().contains(q) }
        }
        when (sortMode) {
            FolderSortMode.ALPHABETICAL -> filtered.sortedBy { (folderAliases[it.path] ?: it.name).lowercase() }
            FolderSortMode.RECENTLY_ADDED -> filtered.sortedByDescending { it.latestDateAddedSec }
            FolderSortMode.SONG_COUNT -> filtered.sortedByDescending { it.allTracks.size }
        }
    }

    val folderSongs = remember(activeFolder, searchQuery, currentTab) {
        if (currentTab != AppTab.FOLDERS || activeFolder == null) emptyList()
        else if (searchQuery.isBlank()) activeFolder.directTracks
        else {
            val q = searchQuery.trim().lowercase()
            activeFolder.directTracks.filter { it.title.lowercase().contains(q) || it.artist.lowercase().contains(q) }
        }
    }

    Scaffold(
        containerColor = DarkBg,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBg, titleContentColor = Color.White, actionIconContentColor = Color.White),
                navigationIcon = {
                    if (currentTab == AppTab.FOLDERS && breadcrumbs.size > 1 && !isSearching) {
                        IconButton(onClick = { currentFolderPath = breadcrumbs[breadcrumbs.size - 2].first }) {
                            Icon(Icons.Rounded.ArrowBack, contentDescription = "Back")
                        }
                    }
                },
                title = {
                    if (isSearching) {
                        OutlinedTextField(value = searchQuery, onValueChange = { searchQuery = it }, singleLine = true, placeholder = { Text("Offline search...") }, modifier = Modifier.fillMaxWidth())
                    } else {
                        Text(
                            text = when (currentTab) {
                                AppTab.FOLDERS -> folderAliases[currentFolderPath] ?: (activeFolder?.name ?: "RICHARD AUDIO PLAYER")
                                AppTab.FAVOURITES -> "Favourites"
                                AppTab.PLAYLISTS -> "Playlists"
                                AppTab.HISTORY -> "Recently Played"
                                AppTab.TOOLS -> "Offline Tools & Backup"
                            },
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { isSearching = !isSearching; if (!isSearching) searchQuery = "" }) {
                        Icon(if (isSearching) Icons.Rounded.Close else Icons.Rounded.Search, contentDescription = "Search")
                    }
                    IconButton(onClick = { showAudioFxDialog = true }) {
                        Icon(Icons.Rounded.Equalizer, contentDescription = "EQ & Booster", tint = if (boostEnabled || bassEnabled) AccentCyan else Color.White)
                    }
                    IconButton(onClick = { folderPickerLauncher.launch(null) }) {
                        Icon(Icons.Rounded.CreateNewFolder, contentDescription = "Select Folder")
                    }
                }
            )
        },
        bottomBar = {
            Column(modifier = Modifier.background(DarkBg)) {
                if (currentIndex in queueTracks.indices) {
                    val cur = queueTracks[currentIndex]
                    Surface(color = CardElevated, tonalElevation = 8.dp, modifier = Modifier.fillMaxWidth()) {
                        Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f).clickable { lyricsDialogTrack = cur }) {
                                Text(cur.title, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${cur.artist} • ${playbackSpeed}x" + if (boostEnabled) " • +${boostPercent.roundToInt()}%" else "", color = TextMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                            }
                            IconButton(onClick = { shuffleEnabled = !shuffleEnabled; player.shuffleModeEnabled = shuffleEnabled }) {
                                Icon(Icons.Rounded.Shuffle, contentDescription = "Shuffle", tint = if (shuffleEnabled) AccentCyan else TextMuted)
                            }
                            IconButton(onClick = {
                                repeatMode = when (repeatMode) {
                                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                                    else -> Player.REPEAT_MODE_OFF
                                }
                                player.repeatMode = repeatMode
                            }) {
                                Icon(if (repeatMode == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat, contentDescription = "Repeat", tint = if (repeatMode != Player.REPEAT_MODE_OFF) AccentCyan else TextMuted)
                            }
                            IconButton(onClick = { if (player.isPlaying) player.pause() else player.play() }) {
                                Icon(if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, contentDescription = "Play/Pause", tint = AccentCyan)
                            }
                        }
                    }
                }
                NavigationBar(containerColor = CardBg) {
                    NavigationBarItem(selected = currentTab == AppTab.FOLDERS, onClick = { currentTab = AppTab.FOLDERS }, icon = { Icon(Icons.Rounded.Folder, null) }, label = { Text("Folders") })
                    NavigationBarItem(selected = currentTab == AppTab.FAVOURITES, onClick = { currentTab = AppTab.FAVOURITES }, icon = { Icon(Icons.Rounded.Favorite, null) }, label = { Text("Favs") })
                    NavigationBarItem(selected = currentTab == AppTab.PLAYLISTS, onClick = { currentTab = AppTab.PLAYLISTS }, icon = { Icon(Icons.Rounded.QueueMusic, null) }, label = { Text("Lists") })
                    NavigationBarItem(selected = currentTab == AppTab.HISTORY, onClick = { currentTab = AppTab.HISTORY }, icon = { Icon(Icons.Rounded.History, null) }, label = { Text("History") })
                    NavigationBarItem(selected = currentTab == AppTab.TOOLS, onClick = { currentTab = AppTab.TOOLS }, icon = { Icon(Icons.Rounded.Tune, null) }, label = { Text("Tools") })
                }
            }
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (!hasPermission) {
                Column(modifier = Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Grant local audio permission to scan offline music.", color = Color.White)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { permLauncher.launch(readPerm) }) { Text("Grant Permission") }
                }
            } else {
                when (currentTab) {
                    AppTab.TOOLS -> {
                        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            item {
                                Surface(color = CardBg, shape = RoundedCornerShape(14.dp)) {
                                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text("100% Offline Privacy Status", color = AccentCyan, fontWeight = FontWeight.Bold)
                                        Text("Internet permission: Disabled • External servers: None • SQLite DB active.", color = TextMuted, style = MaterialTheme.typography.bodySmall)
                                        Text("Last resume position: ${db.getSetting("last_position_ms", "0")} ms", color = TextMuted, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                            item {
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Button(onClick = { exportLauncher.launch("richard_audio_backup.json") }, modifier = Modifier.weight(1f)) { Text("Backup JSON") }
                                    OutlinedButton(onClick = { importLauncher.launch(arrayOf("application/json")) }, modifier = Modifier.weight(1f)) { Text("Restore JSON") }
                                }
                            }
                            item {
                                Text("Sleep Timer: ${if (sleepMinutesLeft > 0) "$sleepMinutesLeft min left" else "Off"}", color = Color.White)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf(0, 15, 30, 60).forEach { mins ->
                                        FilterChip(selected = sleepMinutesLeft == mins, onClick = { sleepMinutesLeft = mins }, label = { Text(if (mins == 0) "Off" else "${mins}m") })
                                    }
                                }
                            }
                            item {
                                Text("Playback Speed: ${playbackSpeed}x", color = Color.White)
                                Slider(value = playbackSpeed, onValueChange = { playbackSpeed = (it * 10f).roundToInt() / 10f }, valueRange = 0.5f..2.0f)
                            }
                        }
                    }
                    AppTab.HISTORY -> {
                        LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(history) { h ->
                                Surface(color = CardBg, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                                    Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Rounded.History, null, tint = AccentCyan)
                                        Spacer(Modifier.width(10.dp))
                                        Column {
                                            Text(h.title, color = Color.White, fontWeight = FontWeight.SemiBold)
                                            Text(h.artist, color = TextMuted, style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    AppTab.PLAYLISTS -> {
                        LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(playlists, key = { it.id }) { pl ->
                                Surface(
                                    color = CardBg,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        val byUri = allTracks.associateBy { it.uri.toString() }
                                        playTracks(pl.trackUris.mapNotNull { byUri[it] })
                                    }
                                ) {
                                    Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Rounded.PlaylistPlay, null, tint = AccentCyan)
                                        Spacer(Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(pl.name, color = Color.White, fontWeight = FontWeight.SemiBold)
                                            Text("${pl.trackUris.size} songs", color = TextMuted, style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        Column(modifier = Modifier.fillMaxSize()) {
                            if (currentTab == AppTab.FOLDERS && breadcrumbs.isNotEmpty()) {
                                Row(modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp)) {
                                    breadcrumbs.forEachIndexed { i, (p, label) ->
                                        if (i > 0) Icon(Icons.Rounded.ChevronRight, null, tint = TextMuted)
                                        Text(label, color = if (i == breadcrumbs.lastIndex) AccentCyan else TextMuted, modifier = Modifier.clickable { currentFolderPath = p }.padding(horizontal = 6.dp, vertical = 4.dp))
                                    }
                                }
                            }
                            Row(modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(selected = viewMode == FolderViewMode.GRID, onClick = { viewMode = FolderViewMode.GRID }, label = { Text("Grid") })
                                FilterChip(selected = viewMode == FolderViewMode.LIST, onClick = { viewMode = FolderViewMode.LIST }, label = { Text("List") })
                                FilterChip(selected = viewMode == FolderViewMode.COMPACT, onClick = { viewMode = FolderViewMode.COMPACT }, label = { Text("Compact") })
                                AssistChip(
                                    onClick = {
                                        sortMode = when (sortMode) {
                                            FolderSortMode.ALPHABETICAL -> FolderSortMode.RECENTLY_ADDED
                                            FolderSortMode.RECENTLY_ADDED -> FolderSortMode.SONG_COUNT
                                            FolderSortMode.SONG_COUNT -> FolderSortMode.ALPHABETICAL
                                        }
                                    },
                                    label = { Text("Sort: ${sortMode.name.take(5)}") }
                                )
                            }
                            if (currentTab == AppTab.FOLDERS && activeFolder != null && activeFolder.allTracks.isNotEmpty()) {
                                Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = { playTracks(activeFolder.allTracks, 0, false) }, modifier = Modifier.weight(1f)) { Text("Play All") }
                                    OutlinedButton(onClick = { playTracks(activeFolder.allTracks, 0, true) }, modifier = Modifier.weight(1f)) { Text("Shuffle") }
                                }
                            }
                            if (statusMessage != null) {
                                Text(statusMessage!!, color = AccentCyan, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                            }
                            if (viewMode == FolderViewMode.LIST) {
                                LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(displayedFolders, key = { it.path }) { f ->
                                        Surface(color = CardBg, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().clickable { currentFolderPath = f.path }) {
                                            Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Icon(Icons.Rounded.Folder, null, tint = AccentCyan)
                                                Spacer(Modifier.width(10.dp))
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(folderAliases[f.path] ?: f.name, color = Color.White, fontWeight = FontWeight.SemiBold)
                                                    Text("${f.allTracks.size} songs • ${formatDuration(f.totalDurationMs)}", color = TextMuted, style = MaterialTheme.typography.bodySmall)
                                                }
                                                IconButton(onClick = { playTracks(f.allTracks, 0, false) }) { Icon(Icons.Rounded.PlayArrow, null, tint = AccentCyan) }
                                            }
                                        }
                                    }
                                    itemsIndexed(folderSongs) { idx, s ->
                                        TrackCard(
                                            track = s,
                                            isFav = favoriteSongs.contains(s.uri.toString()),
                                            onPlay = { playTracks(folderSongs, idx, false) },
                                            onToggleFav = {
                                                val key = s.uri.toString()
                                                db.setSongFavorite(key, !favoriteSongs.contains(key))
                                                favoriteSongs = db.getFavoriteSongUris()
                                            },
                                            onLyrics = { lyricsDialogTrack = s },
                                            onEdit = { editTrackTarget = s; editTitle = s.title; editArtist = s.artist; editAlbum = s.album }
                                        )
                                    }
                                }
                            } else {
                                val cols = if (viewMode == FolderViewMode.GRID) 2 else 3
                                LazyVerticalGrid(
                                    columns = GridCells.Fixed(cols),
                                    contentPadding = PaddingValues(12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    items(displayedFolders, key = { it.path }) { f ->
                                        var menuOpen by remember { mutableStateOf(false) }
                                        Surface(
                                            color = CardBg,
                                            shape = RoundedCornerShape(16.dp),
                                            border = BorderStroke(1.dp, if (favoriteFolders.contains(f.path)) AccentCyan else Color.White.copy(alpha = 0.08f)),
                                            modifier = Modifier.clickable { currentTab = AppTab.FOLDERS; currentFolderPath = f.path }
                                        ) {
                                            Column(modifier = Modifier.padding(10.dp)) {
                                                Box(
                                                    modifier = Modifier.fillMaxWidth().height(if (viewMode == FolderViewMode.COMPACT) 76.dp else 104.dp)
                                                        .clip(RoundedCornerShape(12.dp)).background(folderGradient(f.path))
                                                ) {
                                                    if (f.coverBitmap != null) {
                                                        Image(f.coverBitmap, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                                    } else {
                                                        Icon(Icons.Rounded.Folder, null, tint = Color.White, modifier = Modifier.align(Alignment.Center).size(40.dp))
                                                    }
                                                    Surface(color = DarkBg.copy(alpha = 0.8f), shape = RoundedCornerShape(6.dp), modifier = Modifier.align(Alignment.TopStart).padding(6.dp)) {
                                                        Text("${f.allTracks.size}", color = AccentCyan, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                                                    }
                                                    Surface(color = AccentCyan, shape = CircleShape, modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp).size(32.dp).clickable { playTracks(f.allTracks, 0, false) }) {
                                                        Icon(Icons.Rounded.PlayArrow, null, tint = DarkBg, modifier = Modifier.padding(4.dp))
                                                    }
                                                }
                                                Spacer(Modifier.height(6.dp))
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Column(modifier = Modifier.weight(1f)) {
                                                        Text(folderAliases[f.path] ?: f.name, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                        if (viewMode == FolderViewMode.GRID) {
                                                            Text("${f.allTracks.size} songs • ${formatDuration(f.totalDurationMs)}", color = TextMuted, style = MaterialTheme.typography.bodySmall)
                                                        }
                                                    }
                                                    Box {
                                                        IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(24.dp)) { Icon(Icons.Rounded.MoreVert, null, tint = TextMuted) }
                                                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                                            DropdownMenuItem(text = { Text("Create Playlist") }, onClick = {
                                                                menuOpen = false
                                                                val pl = UserPlaylist("pl_${System.currentTimeMillis()}", "${folderAliases[f.path] ?: f.name} Playlist", f.allTracks.map { it.uri.toString() })
                                                                db.upsertPlaylist(pl)
                                                                playlists = db.getPlaylists()
                                                                statusMessage = "Saved playlist ${pl.name}"
                                                            })
                                                            DropdownMenuItem(text = { Text("Toggle Favourite") }, onClick = {
                                                                menuOpen = false
                                                                val next = !favoriteFolders.contains(f.path)
                                                                db.setFolderFavorite(f.path, f.name, next)
                                                                favoriteFolders = db.getFavoriteFolders()
                                                            })
                                                            DropdownMenuItem(text = { Text("Rename Label") }, onClick = {
                                                                menuOpen = false
                                                                renameFolderTarget = f
                                                                renameFolderText = folderAliases[f.path] ?: f.name
                                                            })
                                                            DropdownMenuItem(text = { Text("Refresh") }, onClick = { menuOpen = false; rescan() })
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                if (folderSongs.isNotEmpty()) {
                                    LazyColumn(contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.heightIn(max = 220.dp)) {
                                        itemsIndexed(folderSongs) { idx, s ->
                                            TrackCard(
                                                track = s,
                                                isFav = favoriteSongs.contains(s.uri.toString()),
                                                onPlay = { playTracks(folderSongs, idx, false) },
                                                onToggleFav = {
                                                    val key = s.uri.toString()
                                                    db.setSongFavorite(key, !favoriteSongs.contains(key))
                                                    favoriteSongs = db.getFavoriteSongUris()
                                                },
                                                onLyrics = { lyricsDialogTrack = s },
                                                onEdit = { editTrackTarget = s; editTitle = s.title; editArtist = s.artist; editAlbum = s.album }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        renameFolderTarget?.let { target ->
            AlertDialog(
                onDismissRequest = { renameFolderTarget = null },
                title = { Text("Rename Folder") },
                text = { OutlinedTextField(value = renameFolderText, onValueChange = { renameFolderText = it }, singleLine = true) },
                confirmButton = {
                    TextButton(onClick = {
                        if (renameFolderText.isNotBlank()) {
                            db.setFolderAlias(target.path, target.name, renameFolderText.trim())
                            folderAliases = db.getFolderAliases()
                        }
                        renameFolderTarget = null
                    }) { Text("Save") }
                }
            )
        }

        editTrackTarget?.let { t ->
            AlertDialog(
                onDismissRequest = { editTrackTarget = null },
                title = { Text("Edit Local Metadata") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = editTitle, onValueChange = { editTitle = it }, label = { Text("Title") })
                        OutlinedTextField(value = editArtist, onValueChange = { editArtist = it }, label = { Text("Artist") })
                        OutlinedTextField(value = editAlbum, onValueChange = { editAlbum = it }, label = { Text("Album") })
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        try {
                            val cv = ContentValues().apply {
                                put(MediaStore.Audio.Media.TITLE, editTitle.trim())
                                put(MediaStore.Audio.Media.ARTIST, editArtist.trim())
                                put(MediaStore.Audio.Media.ALBUM, editAlbum.trim())
                            }
                            context.contentResolver.update(t.uri, cv, null, null)
                            rescan()
                            statusMessage = "Updated metadata"
                        } catch (_: Exception) {
                            statusMessage = "Metadata write not permitted on this file"
                        }
                        editTrackTarget = null
                    }) { Text("Save") }
                }
            )
        }

        lyricsDialogTrack?.let { t ->
            val lrcText = remember(t) { loadLocalLyrics(t.filePath) }
            AlertDialog(
                onDismissRequest = { lyricsDialogTrack = null },
                title = { Text("Local Lyrics — ${t.title}") },
                text = { Text(lrcText, style = MaterialTheme.typography.bodySmall) },
                confirmButton = { TextButton(onClick = { lyricsDialogTrack = null }) { Text("Close") } }
            )
        }

        if (showAudioFxDialog) {
            val presets = remember(equalizer) {
                try {
                    val eq = equalizer ?: return@remember listOf("Default")
                    (0 until eq.numberOfPresets).map { eq.getPresetName(it.toShort()) }
                } catch (_: Exception) { listOf("Default") }
            }
            AlertDialog(
                onDismissRequest = { showAudioFxDialog = false },
                title = { Text("Equalizer & Volume Booster") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Volume Boost (+15 dB max)")
                            Switch(checked = boostEnabled, onCheckedChange = { boostEnabled = it; if (it && boostPercent == 0f) boostPercent = 30f })
                        }
                        Slider(value = boostPercent, onValueChange = { boostPercent = it; boostEnabled = it > 0f }, valueRange = 0f..100f)
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Bass Boost")
                            Switch(checked = bassEnabled, onCheckedChange = { bassEnabled = it; if (it && bassStrength == 0f) bassStrength = 50f })
                        }
                        Slider(value = bassStrength, onValueChange = { bassStrength = it; bassEnabled = it > 0f }, valueRange = 0f..100f)
                        Text("EQ Preset: ${presets.getOrElse(eqPresetIndex) { "Default" }}")
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                            presets.forEachIndexed { idx, name ->
                                FilterChip(selected = eqPresetIndex == idx, onClick = { eqPresetIndex = idx }, label = { Text(name) })
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { showAudioFxDialog = false }) { Text("Done") } }
            )
        }
    }
}

@Composable
private fun TrackCard(track: AudioTrack, isFav: Boolean, onPlay: () -> Unit, onToggleFav: () -> Unit, onLyrics: () -> Unit, onEdit: () -> Unit) {
    Surface(color = CardElevated.copy(alpha = 0.75f), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).clickable { onPlay() }) {
        Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.MusicNote, null, tint = AccentCyan)
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(track.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${track.artist} • ${track.album} • ${formatDuration(track.durationMs)}", color = TextMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1)
            }
            IconButton(onClick = onToggleFav) { Icon(if (isFav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, null, tint = if (isFav) AccentCyan else TextMuted) }
            IconButton(onClick = onLyrics) { Icon(Icons.Rounded.Lyrics, null, tint = TextMuted) }
            IconButton(onClick = onEdit) { Icon(Icons.Rounded.Edit, null, tint = TextMuted) }
        }
    }
}

private fun loadLocalLyrics(filePath: String?): String {
    if (filePath.isNullOrBlank()) return "No local .lrc file found."
    val lrcFile = File(filePath.substringBeforeLast('.') + ".lrc")
    return if (lrcFile.exists() && lrcFile.canRead()) lrcFile.readText().take(2000) else "No local .lrc file found."
}

private fun scanTreeUri(context: Context, treeUri: Uri): List<AudioTrack> {
    val rootDoc = DocumentFile.fromTreeUri(context, treeUri) ?: return emptyList()
    val out = mutableListOf<AudioTrack>()
    fun walk(doc: DocumentFile, rel: String) {
        for (child in doc.listFiles()) {
            if (child.isDirectory) walk(child, "$rel/${child.name ?: "Folder"}")
            else if (child.type?.startsWith("audio/") == true) {
                out.add(AudioTrack(child.uri.toString().hashCode().toLong(), child.name?.substringBeforeLast('.') ?: "Audio", "Local Folder", rel.substringAfterLast('/'), 0L, child.uri, rel.trim('/'), null, child.lastModified() / 1000L))
            }
        }
    }
    walk(rootDoc, rootDoc.name ?: "Selected Folder")
    return out
}

private fun loadOfflineAudioTracks(context: Context): List<AudioTrack> {
    val out = mutableListOf<AudioTrack>()
    val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
    val hasRelPath = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
    val projection = mutableListOf(
        MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
        MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.DATE_ADDED
    ).apply {
        if (hasRelPath) add(MediaStore.Audio.Media.RELATIVE_PATH) else add(MediaStore.Audio.Media.DATA)
    }.toTypedArray()

    context.contentResolver.query(collection, projection, "${MediaStore.Audio.Media.IS_MUSIC} != 0", null, "${MediaStore.Audio.Media.TITLE} ASC")?.use { c ->
        val idC = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
        val titleC = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
        val artistC = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
        val albumC = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
        val durC = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
        val dateC = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
        val pathC = if (hasRelPath) c.getColumnIndexOrThrow(MediaStore.Audio.Media.RELATIVE_PATH) else c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
        while (c.moveToNext()) {
            val id = c.getLong(idC)
            val rawPath = c.getString(pathC) ?: "Music/"
            val folderPath = if (hasRelPath) rawPath.trim('/').ifBlank { "Music" } else File(rawPath).parent?.trim('/')?.ifBlank { "Music" } ?: "Music"
            val filePath = if (!hasRelPath) rawPath else null
            out.add(AudioTrack(id, c.getString(titleC) ?: "Unknown Title", c.getString(artistC) ?: "Unknown Artist", c.getString(albumC) ?: "Unknown Album", c.getLong(durC), ContentUris.withAppendedId(collection, id), folderPath, filePath, c.getLong(dateC)))
        }
    }
    return out
}

private fun extractEmbeddedArtwork(context: Context, uri: Uri): ImageBitmap? {
    return try {
        val r = MediaMetadataRetriever()
        r.setDataSource(context, uri)
        val bytes = r.embeddedPicture
        r.release()
        bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
    } catch (_: Exception) { null }
}

private fun buildFolderTree(context: Context, tracks: List<AudioTrack>): Map<String, FolderNode> {
    if (tracks.isEmpty()) return emptyMap()
    val direct = mutableMapOf<String, MutableList<AudioTrack>>()
    val paths = linkedSetOf<String>()
    for (t in tracks) {
        val clean = t.relativePath.trim('/').ifBlank { "Music" }
        direct.getOrPut(clean) { mutableListOf() }.add(t)
        var acc = ""
        for (part in clean.split("/").filter { it.isNotBlank() }) {
            acc = if (acc.isEmpty()) part else "$acc/$part"
            paths.add(acc)
        }
    }
    val children = mutableMapOf<String, MutableSet<String>>()
    for (p in paths) {
        val idx = p.lastIndexOf('/')
        if (idx > 0) children.getOrPut(p.substring(0, idx)) { linkedSetOf() }.add(p)
    }
    fun node(path: String): FolderNode {
        val dir = direct[path].orEmpty()
        val subs = children[path].orEmpty().map { node(it) }
        val all = (dir + subs.flatMap { it.allTracks }).distinctBy { it.id }
        val cover = all.firstNotNullOfOrNull { extractEmbeddedArtwork(context, it.uri) }
        return FolderNode(path, path.substringAfterLast('/'), path.lastIndexOf('/').let { if (it > 0) path.substring(0, it) else null }, dir, subs, all, all.sumOf { it.durationMs }, all.maxOfOrNull { it.dateAddedSec } ?: 0L, cover)
    }
    val map = mutableMapOf<String, FolderNode>()
    fun collect(n: FolderNode) { map[n.path] = n; n.subfolders.forEach { collect(it) } }
    paths.filter { !it.contains('/') }.forEach { collect(node(it)) }
    return map
}

private fun buildBreadcrumbs(path: String, aliases: Map<String, String>): List<Pair<String, String>> {
    val out = mutableListOf<Pair<String, String>>()
    var acc = ""
    for (p in path.split("/").filter { it.isNotBlank() }) {
        acc = if (acc.isEmpty()) p else "$acc/$p"
        out.add(acc to (aliases[acc] ?: p))
    }
    return out
}

private fun folderGradient(path: String): Brush {
    val list = listOf(listOf(Color(0xFF0F2942), Color(0xFF1D4ED8)), listOf(Color(0xFF1E1B4B), Color(0xFF0891B2)), listOf(Color(0xFF134E4A), Color(0xFF0284C7)))
    return Brush.linearGradient(list[path.hashCode().absoluteValue % list.size])
}

private fun formatDuration(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return String.format(Locale.getDefault(), "%d:%02d", s / 60, s % 60)
}
