package com.richard.audioplayer.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

class OfflineDatabase(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE songs (uri TEXT PRIMARY KEY, media_id INTEGER, title TEXT, artist TEXT, album TEXT, duration_ms INTEGER, folder_path TEXT, file_path TEXT, date_added_sec INTEGER, is_favorite INTEGER DEFAULT 0)"
        )
        db.execSQL(
            "CREATE TABLE folders (path TEXT PRIMARY KEY, name TEXT, alias TEXT, is_favorite INTEGER DEFAULT 0)"
        )
        db.execSQL(
            "CREATE TABLE playlists (id TEXT PRIMARY KEY, name TEXT, track_uris TEXT)"
        )
        db.execSQL(
            "CREATE TABLE history (id INTEGER PRIMARY KEY AUTOINCREMENT, track_uri TEXT, title TEXT, artist TEXT, played_at_ms INTEGER)"
        )
        db.execSQL(
            "CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS songs")
        db.execSQL("DROP TABLE IF EXISTS folders")
        db.execSQL("DROP TABLE IF EXISTS playlists")
        db.execSQL("DROP TABLE IF EXISTS history")
        db.execSQL("DROP TABLE IF EXISTS settings")
        onCreate(db)
    }

    fun upsertSongs(tracks: List<AudioTrack>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val favs = getFavoriteSongUris()
            for (t in tracks) {
                val cv = ContentValues().apply {
                    put("uri", t.uri.toString())
                    put("media_id", t.id)
                    put("title", t.title)
                    put("artist", t.artist)
                    put("album", t.album)
                    put("duration_ms", t.durationMs)
                    put("folder_path", t.relativePath)
                    put("file_path", t.filePath ?: "")
                    put("date_added_sec", t.dateAddedSec)
                    put("is_favorite", if (favs.contains(t.uri.toString())) 1 else 0)
                }
                db.insertWithOnConflict("songs", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getFavoriteSongUris(): Set<String> {
        val out = mutableSetOf<String>()
        readableDatabase.rawQuery("SELECT uri FROM songs WHERE is_favorite = 1", null)?.use { c ->
            while (c.moveToNext()) out.add(c.getString(0))
        }
        return out
    }

    fun setSongFavorite(uri: String, fav: Boolean) {
        val cv = ContentValues().apply { put("is_favorite", if (fav) 1 else 0) }
        writableDatabase.update("songs", cv, "uri = ?", arrayOf(uri))
    }

    fun getFavoriteFolders(): Set<String> {
        val out = mutableSetOf<String>()
        readableDatabase.rawQuery("SELECT path FROM folders WHERE is_favorite = 1", null)?.use { c ->
            while (c.moveToNext()) out.add(c.getString(0))
        }
        return out
    }

    fun setFolderFavorite(path: String, name: String, fav: Boolean) {
        val existingAlias = getFolderAliases()[path] ?: ""
        val cv = ContentValues().apply {
            put("path", path)
            put("name", name)
            put("alias", existingAlias)
            put("is_favorite", if (fav) 1 else 0)
        }
        writableDatabase.insertWithOnConflict("folders", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getFolderAliases(): Map<String, String> {
        val out = mutableMapOf<String, String>()
        readableDatabase.rawQuery("SELECT path, alias FROM folders WHERE alias != ''", null)?.use { c ->
            while (c.moveToNext()) out[c.getString(0)] = c.getString(1)
        }
        return out
    }

    fun setFolderAlias(path: String, name: String, alias: String) {
        val fav = if (getFavoriteFolders().contains(path)) 1 else 0
        val cv = ContentValues().apply {
            put("path", path)
            put("name", name)
            put("alias", alias)
            put("is_favorite", fav)
        }
        writableDatabase.insertWithOnConflict("folders", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun upsertPlaylist(playlist: UserPlaylist) {
        val cv = ContentValues().apply {
            put("id", playlist.id)
            put("name", playlist.name)
            put("track_uris", playlist.trackUris.joinToString("|"))
        }
        writableDatabase.insertWithOnConflict("playlists", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getPlaylists(): List<UserPlaylist> {
        val out = mutableListOf<UserPlaylist>()
        readableDatabase.rawQuery("SELECT id, name, track_uris FROM playlists", null)?.use { c ->
            while (c.moveToNext()) {
                val uris = c.getString(2).orEmpty().split("|").filter { it.isNotBlank() }
                out.add(UserPlaylist(c.getString(0), c.getString(1), uris))
            }
        }
        return out
    }

    fun recordHistory(track: AudioTrack) {
        val cv = ContentValues().apply {
            put("track_uri", track.uri.toString())
            put("title", track.title)
            put("artist", track.artist)
            put("played_at_ms", System.currentTimeMillis())
        }
        writableDatabase.insert("history", null, cv)
    }

    fun getHistory(limit: Int = 50): List<HistoryEntry> {
        val out = mutableListOf<HistoryEntry>()
        readableDatabase.rawQuery(
            "SELECT track_uri, title, artist, played_at_ms FROM history ORDER BY id DESC LIMIT ?",
            arrayOf(limit.toString())
        )?.use { c ->
            while (c.moveToNext()) {
                out.add(HistoryEntry(c.getString(0), c.getString(1), c.getString(2), c.getLong(3)))
            }
        }
        return out
    }

    fun setSetting(key: String, value: String) {
        val cv = ContentValues().apply {
            put("key", key)
            put("value", value)
        }
        writableDatabase.insertWithOnConflict("settings", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getSetting(key: String, default: String = ""): String {
        readableDatabase.rawQuery("SELECT value FROM settings WHERE key = ?", arrayOf(key))?.use { c ->
            if (c.moveToFirst()) return c.getString(0)
        }
        return default
    }

    fun exportBackupJson(): String {
        val root = JSONObject()
        val plArr = JSONArray()
        for (p in getPlaylists()) {
            plArr.put(JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("tracks", JSONArray(p.trackUris))
            })
        }
        root.put("playlists", plArr)
        root.put("favorite_folders", JSONArray(getFavoriteFolders().toList()))
        root.put("favorite_songs", JSONArray(getFavoriteSongUris().toList()))
        root.put("folder_aliases", JSONObject(getFolderAliases()))
        return root.toString(2)
    }

    fun importBackupJson(jsonText: String) {
        val root = JSONObject(jsonText)
        root.optJSONArray("playlists")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val uris = mutableListOf<String>()
                obj.optJSONArray("tracks")?.let { tArr ->
                    for (j in 0 until tArr.length()) uris.add(tArr.getString(j))
                }
                upsertPlaylist(UserPlaylist(obj.optString("id"), obj.optString("name"), uris))
            }
        }
        root.optJSONArray("favorite_folders")?.let { arr ->
            for (i in 0 until arr.length()) {
                val p = arr.getString(i)
                setFolderFavorite(p, p.substringAfterLast('/'), true)
            }
        }
        root.optJSONArray("favorite_songs")?.let { arr ->
            for (i in 0 until arr.length()) {
                setSongFavorite(arr.getString(i), true)
            }
        }
        root.optJSONObject("folder_aliases")?.let { obj ->
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                setFolderAlias(k, k.substringAfterLast('/'), obj.getString(k))
            }
        }
    }

    companion object {
        private const val DB_NAME = "richard_audio_offline.db"
        private const val DB_VERSION = 1
    }
}
