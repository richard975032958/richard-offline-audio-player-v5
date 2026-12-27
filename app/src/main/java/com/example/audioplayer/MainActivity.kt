package com.example.audioplayer

import android.Manifest
import android.content.ContentUris
import android.content.pm.PackageManager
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import java.util.Locale
import kotlin.math.roundToInt

data class AudioTrack(
    val id: Long,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val uri: Uri
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                AudioPlayerApp()
            }
        }
    }
}

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioPlayerApp() {
    val context = LocalContext.current
    val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        )
    }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasPermission = granted
    }

    var tracks by remember { mutableStateOf<List<AudioTrack>>(emptyList()) }
    var currentIndex by remember { mutableStateOf(-1) }
    var isPlaying by remember { mutableStateOf(false) }

    // Volume Booster state (0%..100% -> 0 to +1500 millibels / +15 dB)
    var showBoosterDialog by remember { mutableStateOf(false) }
    var boostEnabled by remember { mutableStateOf(false) }
    var boostPercent by remember { mutableStateOf(0f) }

    val player = remember {
        ExoPlayer.Builder(context).build().apply {
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(playing: Boolean) {
                    isPlaying = playing
                }
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    currentIndex = currentMediaItemIndex
                }
            })
        }
    }

    val loudnessEnhancer = remember(player.audioSessionId) {
        try {
            LoudnessEnhancer(player.audioSessionId)
        } catch (_: Exception) {
            null
        }
    }

    LaunchedEffect(boostEnabled, boostPercent, loudnessEnhancer) {
        loudnessEnhancer?.let { enhancer ->
            try {
                val targetGainMb = if (boostEnabled) {
                    (boostPercent / 100f * 1500f).roundToInt()
                } else {
                    0
                }
                enhancer.setTargetGain(targetGainMb)
                enhancer.enabled = boostEnabled && targetGainMb > 0
            } catch (_: Exception) {
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            try { loudnessEnhancer?.release() } catch (_: Exception) {}
            player.release()
        }
    }

    LaunchedEffect(hasPermission) {
        if (hasPermission) {
            tracks = loadOfflineAudioTracks(context)
            if (tracks.isNotEmpty()) {
                player.setMediaItems(tracks.map { MediaItem.fromUri(it.uri) })
                player.prepare()
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Audio Player", fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = { showBoosterDialog = true }) {
                        Icon(
                            imageVector = if (boostEnabled && boostPercent > 0f) {
                                Icons.Rounded.VolumeUp
                            } else {
                                Icons.Rounded.GraphicEq
                            },
                            contentDescription = "Volume Booster"
                        )
                    }
                    if (hasPermission) {
                        IconButton(onClick = {
                            tracks = loadOfflineAudioTracks(context)
                            if (tracks.isNotEmpty()) {
                                player.setMediaItems(tracks.map { MediaItem.fromUri(it.uri) })
                                player.prepare()
                            }
                        }) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Rescan")
                        }
                    }
                }
            )
        },
        bottomBar = {
            if (currentIndex in tracks.indices) {
                val current = tracks[currentIndex]
                Surface(tonalElevation = 6.dp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = current.title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = current.artist + if (boostEnabled && boostPercent > 0f) {
                                    " • Boost +${boostPercent.roundToInt()}%"
                                } else "",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(onClick = { if (player.hasPreviousMediaItem()) player.seekToPrevious() }) {
                            Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous")
                        }
                        IconButton(onClick = {
                            if (player.isPlaying) player.pause() else player.play()
                        }) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = "Play/Pause"
                            )
                        }
                        IconButton(onClick = { if (player.hasNextMediaItem()) player.seekToNext() }) {
                            Icon(Icons.Rounded.SkipNext, contentDescription = "Next")
                        }
                    }
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (!hasPermission) {
                Column(
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("Allow audio access to scan offline songs.")
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { launcher.launch(permission) }) {
                        Text("Grant Permission")
                    }
                }
            } else if (tracks.isEmpty()) {
                Text(
                    text = "No offline audio files found on device.",
                    modifier = Modifier.align(Alignment.Center)
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    itemsIndexed(tracks) { index, track ->
                        val active = index == currentIndex
                        ListItem(
                            headlineContent = {
                                Text(
                                    track.title,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            supportingContent = {
                                Text("${track.artist} • ${formatDuration(track.durationMs)}")
                            },
                            leadingContent = {
                                Icon(
                                    if (active && isPlaying) Icons.Rounded.GraphicEq else Icons.Rounded.MusicNote,
                                    contentDescription = null
                                )
                            },
                            modifier = Modifier.clickable {
                                currentIndex = index
                                player.seekTo(index, 0L)
                                player.play()
                            }
                        )
                        HorizontalDivider()
                    }
                }
            }
        }

        if (showBoosterDialog) {
            AlertDialog(
                onDismissRequest = { showBoosterDialog = false },
                title = { Text("Volume Booster") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Enable Boost")
                            Switch(
                                checked = boostEnabled,
                                onCheckedChange = {
                                    boostEnabled = it
                                    if (it && boostPercent == 0f) boostPercent = 30f
                                }
                            )
                        }
                        Text(
                            text = if (boostEnabled) {
                                "Boost Level: +${boostPercent.roundToInt()}% (+${String.format(Locale.getDefault(), "%.1f", boostPercent / 100f * 15f)} dB)"
                            } else {
                                "Boost Off (Normal Volume)"
                            }
                        )
                        Slider(
                            value = boostPercent,
                            onValueChange = {
                                boostPercent = it
                                boostEnabled = it > 0f
                            },
                            valueRange = 0f..100f
                        )
                        Text(
                            text = "Note: Very high boost levels can cause audio distortion or damage speakers/hearing.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showBoosterDialog = false }) {
                        Text("Done")
                    }
                }
            )
        }
    }
}

private fun loadOfflineAudioTracks(context: android.content.Context): List<AudioTrack> {
    val result = mutableListOf<AudioTrack>()
    val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
    val projection = arrayOf(
        MediaStore.Audio.Media._ID,
        MediaStore.Audio.Media.TITLE,
        MediaStore.Audio.Media.ARTIST,
        MediaStore.Audio.Media.DURATION
    )
    val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
    context.contentResolver.query(
        collection,
        projection,
        selection,
        null,
        "${MediaStore.Audio.Media.TITLE} ASC"
    )?.use { cursor ->
        val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
        val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
        val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
        val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
        while (cursor.moveToNext()) {
            val id = cursor.getLong(idCol)
            val title = cursor.getString(titleCol) ?: "Unknown Title"
            val artist = cursor.getString(artistCol) ?: "Unknown Artist"
            val durationMs = cursor.getLong(durCol)
            val contentUri = ContentUris.withAppendedId(collection, id)
            result.add(AudioTrack(id, title, artist, durationMs, contentUri))
        }
    }
    return result
}

private fun formatDuration(ms: Long): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    val min = totalSec / 60
    val sec = totalSec % 60
    return String.format(Locale.getDefault(), "%d:%02d", min, sec)
}
