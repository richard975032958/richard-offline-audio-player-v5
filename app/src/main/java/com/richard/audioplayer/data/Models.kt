package com.richard.audioplayer.data

import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap

enum class FolderViewMode { GRID, LIST, COMPACT }
enum class FolderSortMode { ALPHABETICAL, RECENTLY_ADDED, SONG_COUNT }
enum class AppTab { FOLDERS, PLAYLISTS, FAVOURITES, HISTORY, TOOLS }

data class AudioTrack(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val uri: Uri,
    val relativePath: String,
    val filePath: String?,
    val dateAddedSec: Long,
    val isFavorite: Boolean = false
)

data class FolderNode(
    val path: String,
    val name: String,
    val parentPath: String?,
    val directTracks: List<AudioTrack>,
    val subfolders: List<FolderNode>,
    val allTracks: List<AudioTrack>,
    val totalDurationMs: Long,
    val latestDateAddedSec: Long,
    val coverBitmap: ImageBitmap?
)

data class UserPlaylist(
    val id: String,
    val name: String,
    val trackUris: List<String>
)

data class HistoryEntry(
    val trackUri: String,
    val title: String,
    val artist: String,
    val playedAtEpochMs: Long
)
