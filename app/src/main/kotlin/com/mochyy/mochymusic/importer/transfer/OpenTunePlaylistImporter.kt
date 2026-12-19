package com.mochyy.mochymusic.importer.transfer

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import com.mochyy.mochymusic.db.MusicDatabase
import com.mochyy.mochymusic.db.entities.ArtistEntity
import com.mochyy.mochymusic.db.entities.PlaylistEntity
import com.mochyy.mochymusic.db.entities.PlaylistSongMap
import com.mochyy.mochymusic.db.entities.SongArtistMap
import com.mochyy.mochymusic.db.entities.SongEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.LocalDateTime
import java.util.UUID
import java.util.zip.ZipInputStream

internal object OpenTunePlaylistImporter {
    private val videoId = Regex("[A-Za-z0-9_-]{11}")
    private val databaseEntries = setOf("song.db", "song.db-wal")
    private const val MaxDatabaseBytes = 256L * 1024 * 1024

    data class Result(val playlists: Int, val tracks: Int, val existing: Int, val skipped: Int)

    suspend fun importPlaylists(context: Context, source: Uri, database: MusicDatabase): Result =
        withContext(Dispatchers.IO) {
            val temporary = File.createTempFile("opentune-playlists-", null, context.cacheDir)
            if (!temporary.delete() || !temporary.mkdir()) throw IOException("Cannot stage OpenTune backup")
            try {
                extractDatabase(context, source, temporary)
                val file = File(temporary, "song.db")
                SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { legacy ->
                    importPlaylists(legacy, database, temporary)
                }
            } finally {
                temporary.deleteRecursively()
            }
        }

    private fun extractDatabase(context: Context, source: Uri, temporary: File) {
        val input = context.contentResolver.openInputStream(source) ?: throw IOException("Cannot open backup")
        ZipInputStream(input.buffered()).use { archive ->
            val buffer = ByteArray(32 * 1024)
            val found = mutableSetOf<String>()
            var databaseBytes = 0L
            while (found.size < databaseEntries.size) {
                val entry = archive.nextEntry ?: break
                if ("song.db" in found && entry.name.startsWith("download/")) break
                if (entry.name in databaseEntries) {
                    require(found.add(entry.name)) { "Duplicate database entry" }
                    File(temporary, entry.name).outputStream().use { output ->
                        while (true) {
                            val bytes = archive.read(buffer)
                            if (bytes < 0) break
                            databaseBytes += bytes
                            require(databaseBytes <= MaxDatabaseBytes) { "Backup database is too large" }
                            output.write(buffer, 0, bytes)
                        }
                    }
                }
                archive.closeEntry()
            }
            require("song.db" in found) { "OpenTune database missing" }
        }
    }

    private suspend fun importPlaylists(legacy: SQLiteDatabase, database: MusicDatabase, temporary: File): Result {
        var playlists = 0
        var tracks = 0
        var existing = 0
        var skipped = 0
        database.withTransaction {
            legacy.rawQuery(
                """
                SELECT id, name FROM playlist
                UNION ALL SELECT NULL, 'OpenTune' WHERE NOT EXISTS (SELECT 1 FROM playlist)
                ORDER BY name, id
                """.trimIndent(),
                null,
            ).use { sourceLists ->
                while (sourceLists.moveToNext()) {
                    val oldId = sourceLists.getString(0)
                    val key = oldId ?: databaseFingerprint(temporary)
                    val stableId = "LP" + UUID.nameUUIDFromBytes("opentune-playlist:$key".toByteArray())
                    val previous = playlistEntity(stableId)
                    if (previous != null) {
                        if (previous.bookmarkedAt == null) {
                            update(previous.copy(bookmarkedAt = LocalDateTime.now()))
                        }
                        existing++
                        continue
                    }
                    val name = sourceLists.getString(1)
                    insert(PlaylistEntity(
                        id = stableId, name = name, isLocal = true, bookmarkedAt = LocalDateTime.now(),
                    ))
                    playlists++
                    var position = 0
                    val trackQuery = if (oldId == null) libraryTrackQuery(legacy) else """
                        SELECT s.id, s.title, s.duration, s.thumbnailUrl
                        FROM playlist_song_map p JOIN song s ON s.id = p.songId
                        WHERE p.playlistId = ? ORDER BY p.position, p.rowid
                        """.trimIndent()
                    legacy.rawQuery(trackQuery, oldId?.let { arrayOf(it) }).use { sourceTracks ->
                        while (sourceTracks.moveToNext()) {
                            val id = sourceTracks.getString(0)
                            if (!videoId.matches(id)) {
                                skipped++
                                continue
                            }
                            val insertedSong = insert(SongEntity(
                                id = id,
                                title = sourceTracks.getString(1),
                                duration = sourceTracks.getInt(2),
                                thumbnailUrl = sourceTracks.getString(3),
                            ))
                            if (insertedSong != -1L) {
                                legacy.rawQuery(
                                    """
                                    SELECT a.id, a.name, m.position FROM song_artist_map m
                                    JOIN artist a ON a.id = m.artistId WHERE m.songId = ? ORDER BY m.position
                                    """.trimIndent(),
                                    arrayOf(id),
                                ).use { artists ->
                                    while (artists.moveToNext()) {
                                        val artistId = artists.getString(0)
                                        insert(ArtistEntity(id = artistId, name = artists.getString(1)))
                                        insert(SongArtistMap(id, artistId, artists.getInt(2)))
                                    }
                                }
                            }
                            insert(PlaylistSongMap(playlistId = stableId, songId = id, position = position++))
                            tracks++
                        }
                    }
                }
            }
        }
        return Result(playlists, tracks, existing, skipped)
    }

    private fun libraryTrackQuery(database: SQLiteDatabase): String {
        val supported = database.rawQuery("PRAGMA table_info(song)", null).use { columns ->
            buildSet { while (columns.moveToNext()) add(columns.getString(1)) }
        }
        val clauses = mapOf(
            "liked" to "liked = 1",
            "inLibrary" to "inLibrary IS NOT NULL",
            "dateDownload" to "dateDownload IS NOT NULL",
        ).filterKeys { it in supported }.values
        val filter = if (clauses.isEmpty()) "1" else clauses.joinToString(" OR ")
        val hasLibraryRows = database.rawQuery("SELECT 1 FROM song WHERE $filter LIMIT 1", null).use { it.moveToFirst() }
        return "SELECT id, title, duration, thumbnailUrl FROM song" +
            (if (hasLibraryRows) " WHERE $filter" else "") + " ORDER BY title, id"
    }

    private fun databaseFingerprint(folder: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(32 * 1024)
        databaseEntries.sorted().map(folder::resolve).filter(File::isFile).forEach { file ->
            file.inputStream().use { input ->
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
        }
        return "library:" + UUID.nameUUIDFromBytes(digest.digest())
    }
}
