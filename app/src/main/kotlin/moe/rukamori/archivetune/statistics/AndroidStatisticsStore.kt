/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.statistics

import androidx.sqlite.db.SupportSQLiteDatabase
import moe.rukamori.archivetune.db.MusicDatabase
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Authoritative Android statistics persisted in the existing song.db without changing Room's schema.
 *
 * The app's historical `event` table deliberately keeps its existing history semantics. Statistics
 * need a different invariant: all audible time is stored even before a play reaches its threshold.
 * These sidecar tables are therefore created lazily with IF NOT EXISTS and never registered as Room
 * entities, avoiding a destructive migration/version bump while keeping the data in the same DB.
 */
class AndroidStatisticsStore(
    private val database: MusicDatabase,
    override val zoneId: ZoneId = ZoneId.systemDefault(),
) : AndroidStatisticsSink,
    AndroidStatisticsQuerySource {
    @Volatile
    private var schemaReady = false
    private val queryService = AndroidStatisticsQueryService(this)

    override fun recordAudible(
        song: AndroidStatisticsSong,
        startEpochMs: Long,
        durationMs: Long,
        playAtEpochMs: Long?,
    ) {
        require(durationMs >= 0L) { "Listening duration must be non-negative" }
        if (durationMs == 0L && playAtEpochMs == null) return

        val db = writableDb()
        db.beginTransaction()
        try {
            upsertMetadata(db, song)
            splitAcrossHours(startEpochMs, durationMs, zoneId) { hourStart, sliceMs ->
                db.execSQL(
                    "INSERT OR IGNORE INTO $TABLE_HOUR(songId, hourStartEpochMs, listeningTimeMs, playCount) VALUES (?, ?, 0, 0)",
                    arrayOf<Any?>(song.id, hourStart),
                )
                db.execSQL(
                    "UPDATE $TABLE_HOUR SET listeningTimeMs = listeningTimeMs + ? WHERE songId = ? AND hourStartEpochMs = ?",
                    arrayOf<Any?>(sliceMs, song.id, hourStart),
                )
            }
            if (playAtEpochMs != null) {
                val hourStart = hourStartEpochMs(playAtEpochMs, zoneId)
                db.execSQL(
                    "INSERT OR IGNORE INTO $TABLE_HOUR(songId, hourStartEpochMs, listeningTimeMs, playCount) VALUES (?, ?, 0, 0)",
                    arrayOf<Any?>(song.id, hourStart),
                )
                db.execSQL(
                    "UPDATE $TABLE_HOUR SET playCount = playCount + 1 WHERE songId = ? AND hourStartEpochMs = ?",
                    arrayOf<Any?>(song.id, hourStart),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _revision.value = _revision.value + 1L
    }

    fun reset() {
        val db = writableDb()
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM $TABLE_HOUR")
            db.execSQL("DELETE FROM $TABLE_ARTIST")
            db.execSQL("DELETE FROM $TABLE_SONG")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _revision.value = _revision.value + 1L
    }

    fun overview(
        range: AndroidStatisticsEpochRange,
        songLimit: Int = AndroidStatisticsQueryService.DEFAULT_SONG_LIMIT,
        artistLimit: Int = AndroidStatisticsQueryService.DEFAULT_ARTIST_LIMIT,
        albumLimit: Int = AndroidStatisticsQueryService.DEFAULT_ALBUM_LIMIT,
    ): AndroidStatisticsOverview = queryService.overview(range, songLimit, artistLimit, albumLimit)

    override fun querySummary(range: AndroidStatisticsEpochRange): AndroidStatisticsSummary {
        val db = writableDb()
        val where = rangeWhere(range, alias = "h")
        val args = rangeArgs(range)

        return AndroidStatisticsSummary(
            totalListeningMs = scalarLong(db, "SELECT COALESCE(SUM(h.listeningTimeMs), 0) FROM $TABLE_HOUR h$where", args),
            totalPlays = scalarLong(db, "SELECT COALESCE(SUM(h.playCount), 0) FROM $TABLE_HOUR h$where", args),
            uniqueSongs = scalarLong(db, "SELECT COUNT(DISTINCT h.songId) FROM $TABLE_HOUR h$where", args).toSafeInt(),
            uniqueArtists =
                scalarLong(
                    db,
                    """
                    SELECT COUNT(DISTINCT a.artistKey)
                    FROM $TABLE_ARTIST a
                    JOIN $TABLE_HOUR h ON h.songId = a.songId
                    $where
                    """.trimIndent(),
                    args,
                ).toSafeInt(),
            uniqueAlbums =
                scalarLong(
                    db,
                    """
                    SELECT COUNT(DISTINCT CASE
                        WHEN s.albumId IS NOT NULL AND s.albumId != '' THEN 'id:' || s.albumId
                        WHEN s.albumTitle IS NOT NULL AND s.albumTitle != '' THEN 'title:' || lower(trim(s.albumTitle))
                        ELSE NULL
                    END)
                    FROM $TABLE_SONG s
                    JOIN $TABLE_HOUR h ON h.songId = s.songId
                    $where
                    """.trimIndent(),
                    args,
                ).toSafeInt(),
        )
    }

    override fun queryHourSlices(range: AndroidStatisticsEpochRange): List<AndroidStatisticsHourSlice> {
        val db = writableDb()
        val where = rangeWhere(range, "h")
        val result = ArrayList<AndroidStatisticsHourSlice>()
        db.query(
            "SELECT h.hourStartEpochMs, COALESCE(SUM(h.listeningTimeMs), 0) FROM $TABLE_HOUR h$where GROUP BY h.hourStartEpochMs ORDER BY h.hourStartEpochMs",
            rangeArgs(range).toTypedArray(),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result += AndroidStatisticsHourSlice(cursor.getLong(0), cursor.getLong(1))
            }
        }
        return result
    }

    override fun queryTopSongs(
        range: AndroidStatisticsEpochRange,
        limit: Int,
    ): List<AndroidStatisticsMedia> {
        if (limit == 0) return emptyList()
        val db = writableDb()
        val where = rangeWhere(range, "h")
        val args = rangeArgs(range) + limit
        val sql =
            """
            SELECT s.songId, s.title, s.artworkUrl,
                   COALESCE(SUM(h.listeningTimeMs), 0) AS listeningMs,
                   COALESCE(SUM(h.playCount), 0) AS playCount
            FROM $TABLE_SONG s
            JOIN $TABLE_HOUR h ON h.songId = s.songId
            $where
            GROUP BY s.songId, s.title, s.artworkUrl
            HAVING listeningMs > 0 OR playCount > 0
            ORDER BY listeningMs DESC, playCount DESC, s.title COLLATE NOCASE ASC
            LIMIT ?
            """.trimIndent()

        val result = ArrayList<AndroidStatisticsMedia>()
        db.query(sql, args.toTypedArray()).use { cursor ->
            while (cursor.moveToNext()) {
                val songId = cursor.getString(0)
                result +=
                    AndroidStatisticsMedia(
                        stableId = songId,
                        title = cursor.getString(1),
                        subtitle = artistText(db, songId),
                        artworkUrl = cursor.getStringOrNull(2),
                        listeningMs = cursor.getLong(3),
                        playCount = cursor.getLong(4),
                        target = AndroidStatisticsTarget.Song(songId),
                    )
            }
        }
        return result
    }

    override fun queryTopArtists(
        range: AndroidStatisticsEpochRange,
        limit: Int,
    ): List<AndroidStatisticsMedia> {
        if (limit == 0) return emptyList()
        val db = writableDb()
        val where = rangeWhere(range, "h")
        val args = rangeArgs(range) + limit
        val sql =
            """
            SELECT a.artistKey, a.artistId, a.artistName,
                   COALESCE(SUM(h.listeningTimeMs), 0) AS listeningMs,
                   COALESCE(SUM(h.playCount), 0) AS playCount,
                   COUNT(DISTINCT h.songId) AS uniqueSongs
            FROM $TABLE_ARTIST a
            JOIN $TABLE_HOUR h ON h.songId = a.songId
            $where
            GROUP BY a.artistKey, a.artistId, a.artistName
            HAVING listeningMs > 0 OR playCount > 0
            ORDER BY listeningMs DESC, playCount DESC, a.artistName COLLATE NOCASE ASC
            LIMIT ?
            """.trimIndent()

        val result = ArrayList<AndroidStatisticsMedia>()
        db.query(sql, args.toTypedArray()).use { cursor ->
            while (cursor.moveToNext()) {
                val artistKey = cursor.getString(0)
                val artistId = cursor.getStringOrNull(1)
                result +=
                    AndroidStatisticsMedia(
                        stableId = artistKey,
                        title = cursor.getString(2),
                        artworkUrl = artistArtwork(db, artistKey, range),
                        listeningMs = cursor.getLong(3),
                        playCount = cursor.getLong(4),
                        uniqueSongs = cursor.getInt(5),
                        target = artistId?.takeIf(String::isNotBlank)?.let(AndroidStatisticsTarget::Artist),
                    )
            }
        }
        return result
    }

    override fun queryTopAlbums(
        range: AndroidStatisticsEpochRange,
        limit: Int,
    ): List<AndroidStatisticsMedia> {
        if (limit == 0) return emptyList()
        val db = writableDb()
        val rangeAnd = rangeAnd(range, "h")
        val args = rangeArgs(range) + limit
        val albumKey =
            "CASE WHEN s.albumId IS NOT NULL AND s.albumId != '' THEN 'id:' || s.albumId ELSE 'title:' || lower(trim(s.albumTitle)) END"
        val sql =
            """
            SELECT $albumKey AS albumKey, s.albumId, s.albumTitle,
                   COALESCE(SUM(h.listeningTimeMs), 0) AS listeningMs,
                   COALESCE(SUM(h.playCount), 0) AS playCount,
                   COUNT(DISTINCT h.songId) AS uniqueSongs
            FROM $TABLE_SONG s
            JOIN $TABLE_HOUR h ON h.songId = s.songId
            WHERE s.albumTitle IS NOT NULL AND s.albumTitle != ''$rangeAnd
            GROUP BY albumKey, s.albumId, s.albumTitle
            HAVING listeningMs > 0 OR playCount > 0
            ORDER BY listeningMs DESC, playCount DESC, s.albumTitle COLLATE NOCASE ASC
            LIMIT ?
            """.trimIndent()

        val result = ArrayList<AndroidStatisticsMedia>()
        db.query(sql, args.toTypedArray()).use { cursor ->
            while (cursor.moveToNext()) {
                val key = cursor.getString(0)
                val albumId = cursor.getStringOrNull(1)
                result +=
                    AndroidStatisticsMedia(
                        stableId = key,
                        title = cursor.getString(2),
                        subtitle = albumArtistText(db, key, range),
                        artworkUrl = albumArtwork(db, key, range),
                        listeningMs = cursor.getLong(3),
                        playCount = cursor.getLong(4),
                        uniqueSongs = cursor.getInt(5),
                        target = albumId?.takeIf(String::isNotBlank)?.let(AndroidStatisticsTarget::Album),
                    )
            }
        }
        return result
    }

    /** Distinct local calendar years with recorded listening data, newest first. */
    fun queryAvailableYears(): List<Int> {
        val db = writableDb()
        val years = LinkedHashSet<Int>()
        db.query(
            "SELECT DISTINCT hourStartEpochMs FROM $TABLE_HOUR WHERE listeningTimeMs > 0 OR playCount > 0",
            emptyArray(),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val epochMs = cursor.getLong(0)
                years += java.time.Instant.ofEpochMilli(epochMs).atZone(zoneId).year
            }
        }
        return years.sortedDescending()
    }

    /** Earliest recorded song (with its local bucket start timestamp) in [range]. */
    fun queryEarliestSong(range: AndroidStatisticsEpochRange): Pair<AndroidStatisticsMedia, Long>? {
        val db = writableDb()
        val where = rangeWhere(range, "h")
        val args = rangeArgs(range)
        val sql =
            """
            SELECT s.songId, s.title, s.artworkUrl, h.hourStartEpochMs
            FROM $TABLE_HOUR h
            JOIN $TABLE_SONG s ON s.songId = h.songId
            $where
            ORDER BY h.hourStartEpochMs ASC
            LIMIT 1
            """.trimIndent()
        db.query(sql, args.toTypedArray()).use { cursor ->
            if (cursor.moveToFirst()) {
                val songId = cursor.getString(0)
                val media =
                    AndroidStatisticsMedia(
                        stableId = songId,
                        title = cursor.getString(1),
                        subtitle = artistText(db, songId),
                        artworkUrl = cursor.getStringOrNull(2),
                        target = AndroidStatisticsTarget.Song(songId),
                    )
                return media to cursor.getLong(3)
            }
        }
        return null
    }

    private fun upsertMetadata(
        db: SupportSQLiteDatabase,
        song: AndroidStatisticsSong,
    ) {
        db.execSQL(
            "INSERT OR IGNORE INTO $TABLE_SONG(songId, title, artworkUrl, durationMs, albumId, albumTitle) VALUES (?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(song.id, song.title, song.artworkUrl, song.durationMs, song.album?.id, song.album?.title),
        )
        db.execSQL(
            """
            UPDATE $TABLE_SONG
            SET title = ?,
                artworkUrl = COALESCE(?, artworkUrl),
                durationMs = COALESCE(?, durationMs),
                albumId = COALESCE(?, albumId),
                albumTitle = COALESCE(?, albumTitle)
            WHERE songId = ?
            """.trimIndent(),
            arrayOf<Any?>(song.title, song.artworkUrl, song.durationMs, song.album?.id, song.album?.title, song.id),
        )

        db.execSQL("DELETE FROM $TABLE_ARTIST WHERE songId = ?", arrayOf(song.id))
        song.artists.forEachIndexed { index, artist ->
            val key = artistKey(artist)
            db.execSQL(
                "INSERT INTO $TABLE_ARTIST(songId, artistKey, artistId, artistName, position) VALUES (?, ?, ?, ?, ?)",
                arrayOf<Any?>(song.id, key, artist.id, artist.name, index),
            )
        }
    }

    private fun artistText(
        db: SupportSQLiteDatabase,
        songId: String,
    ): String? {
        val names = ArrayList<String>()
        db.query(
            "SELECT artistName FROM $TABLE_ARTIST WHERE songId = ? ORDER BY position",
            arrayOf(songId),
        ).use { cursor ->
            while (cursor.moveToNext()) names += cursor.getString(0)
        }
        return names.joinToString().takeIf(String::isNotBlank)
    }

    private fun artistArtwork(
        db: SupportSQLiteDatabase,
        artistKey: String,
        range: AndroidStatisticsEpochRange,
    ): String? {
        val rangeAnd = rangeAnd(range, "h")
        val args = listOf(artistKey) + rangeArgs(range)
        return scalarString(
            db,
            """
            SELECT s.artworkUrl
            FROM $TABLE_ARTIST a
            JOIN $TABLE_SONG s ON s.songId = a.songId
            JOIN $TABLE_HOUR h ON h.songId = a.songId
            WHERE a.artistKey = ?$rangeAnd
              AND s.artworkUrl IS NOT NULL AND s.artworkUrl != ''
            GROUP BY s.songId, s.artworkUrl
            ORDER BY SUM(h.listeningTimeMs) DESC
            LIMIT 1
            """.trimIndent(),
            args,
        )
    }

    private fun albumArtwork(
        db: SupportSQLiteDatabase,
        albumKey: String,
        range: AndroidStatisticsEpochRange,
    ): String? {
        val rangeAnd = rangeAnd(range, "h")
        val args = listOf(albumKey) + rangeArgs(range)
        val keyExpression =
            "CASE WHEN s.albumId IS NOT NULL AND s.albumId != '' THEN 'id:' || s.albumId ELSE 'title:' || lower(trim(s.albumTitle)) END"
        return scalarString(
            db,
            """
            SELECT s.artworkUrl
            FROM $TABLE_SONG s
            JOIN $TABLE_HOUR h ON h.songId = s.songId
            WHERE $keyExpression = ?$rangeAnd
              AND s.artworkUrl IS NOT NULL AND s.artworkUrl != ''
            GROUP BY s.songId, s.artworkUrl
            ORDER BY SUM(h.listeningTimeMs) DESC
            LIMIT 1
            """.trimIndent(),
            args,
        )
    }

    private fun albumArtistText(
        db: SupportSQLiteDatabase,
        albumKey: String,
        range: AndroidStatisticsEpochRange,
    ): String? {
        val rangeAnd = rangeAnd(range, "h")
        val args = listOf(albumKey) + rangeArgs(range)
        val keyExpression =
            "CASE WHEN s.albumId IS NOT NULL AND s.albumId != '' THEN 'id:' || s.albumId ELSE 'title:' || lower(trim(s.albumTitle)) END"
        return scalarString(
            db,
            """
            SELECT group_concat(name, ', ')
            FROM (
                SELECT DISTINCT a.artistName AS name
                FROM $TABLE_SONG s
                JOIN $TABLE_ARTIST a ON a.songId = s.songId
                JOIN $TABLE_HOUR h ON h.songId = s.songId
                WHERE $keyExpression = ?$rangeAnd
                ORDER BY a.position
                LIMIT 3
            )
            """.trimIndent(),
            args,
        )
    }

    private fun writableDb(): SupportSQLiteDatabase {
        val db = database.openHelper.writableDatabase
        ensureSchema(db)
        return db
    }

    @Synchronized
    private fun ensureSchema(db: SupportSQLiteDatabase) {
        if (schemaReady) return
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_SONG (
                songId TEXT NOT NULL PRIMARY KEY,
                title TEXT NOT NULL,
                artworkUrl TEXT,
                durationMs INTEGER,
                albumId TEXT,
                albumTitle TEXT
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_ARTIST (
                songId TEXT NOT NULL,
                artistKey TEXT NOT NULL,
                artistId TEXT,
                artistName TEXT NOT NULL,
                position INTEGER NOT NULL,
                PRIMARY KEY(songId, artistKey)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_HOUR (
                songId TEXT NOT NULL,
                hourStartEpochMs INTEGER NOT NULL,
                listeningTimeMs INTEGER NOT NULL,
                playCount INTEGER NOT NULL,
                PRIMARY KEY(songId, hourStartEpochMs)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS index_${TABLE_HOUR}_hour ON $TABLE_HOUR(hourStartEpochMs)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_${TABLE_ARTIST}_artist ON $TABLE_ARTIST(artistKey)")
        schemaReady = true
    }

    private fun rangeWhere(
        range: AndroidStatisticsEpochRange,
        alias: String,
    ): String {
        if (range.isAllTime) return ""
        val clauses = buildList {
            if (range.fromEpochMs != null) add("$alias.hourStartEpochMs >= ?")
            if (range.toEpochMs != null) add("$alias.hourStartEpochMs < ?")
        }
        return if (clauses.isEmpty()) "" else " WHERE " + clauses.joinToString(" AND ")
    }

    private fun rangeAnd(
        range: AndroidStatisticsEpochRange,
        alias: String,
    ): String {
        val where = rangeWhere(range, alias)
        return if (where.isEmpty()) "" else " AND " + where.removePrefix(" WHERE ")
    }

    private fun rangeArgs(range: AndroidStatisticsEpochRange): List<Any> =
        buildList {
            range.fromEpochMs?.let(::add)
            range.toEpochMs?.let(::add)
        }

    private fun scalarLong(
        db: SupportSQLiteDatabase,
        sql: String,
        args: List<Any>,
    ): Long = db.query(sql, args.toTypedArray()).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }

    private fun scalarString(
        db: SupportSQLiteDatabase,
        sql: String,
        args: List<Any>,
    ): String? = db.query(sql, args.toTypedArray()).use { cursor ->
        if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
    }

    private fun android.database.Cursor.getStringOrNull(index: Int): String? =
        if (isNull(index)) null else getString(index)

    private fun Long.toSafeInt(): Int = coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    companion object {
        private const val TABLE_SONG = "archivetune_statistics_song"
        private const val TABLE_ARTIST = "archivetune_statistics_artist"
        private const val TABLE_HOUR = "archivetune_statistics_hour"
        private val _revision = MutableStateFlow(0L)
        val revision: StateFlow<Long> = _revision.asStateFlow()
    }
}
