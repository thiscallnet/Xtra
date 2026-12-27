package com.github.andreyasadchy.xtra.db

import androidx.room.migration.Migration

internal object OfflineVideoMigrations {
    private const val VIDEO_COLUMNS = "url, source_url, source_start_position, name, channel_id, channel_login, " +
        "channel_name, channel_logo, thumbnail, gameId, gameName, duration, upload_date, download_date, " +
        "last_watch_position, progress, max_progress, status, type, videoId, id, is_vod"

    val FROM_13 = Migration(13, 14) { db ->
        db.execSQL("""
            CREATE TABLE videos1 (
                url TEXT NOT NULL, source_url TEXT, source_start_position INTEGER, name TEXT,
                channel_id TEXT, channel_login TEXT, channel_name TEXT, channel_logo TEXT, thumbnail TEXT,
                gameId TEXT, gameName TEXT, duration INTEGER, upload_date INTEGER, download_date INTEGER,
                last_watch_position INTEGER, progress INTEGER NOT NULL, max_progress INTEGER NOT NULL, status INTEGER, type TEXT,
                videoId TEXT, is_bookmark INTEGER, userType TEXT, id INTEGER NOT NULL, is_vod INTEGER NOT NULL, PRIMARY KEY (id)
            )
        """.trimIndent())
        db.execSQL("INSERT INTO videos1 ($VIDEO_COLUMNS) SELECT $VIDEO_COLUMNS FROM videos")
        db.execSQL("DROP TABLE videos")
        db.execSQL("ALTER TABLE videos1 RENAME TO videos")
        db.execSQL("CREATE TABLE IF NOT EXISTS vod_bookmark_ignored_users (user_id TEXT NOT NULL, PRIMARY KEY (user_id))")
    }

    val FROM_14 = Migration(14, 15) { db ->
        db.execSQL("""
            CREATE TABLE videos1 (
                url TEXT NOT NULL, source_url TEXT, source_start_position INTEGER, name TEXT,
                channel_id TEXT, channel_login TEXT, channel_name TEXT, channel_logo TEXT, thumbnail TEXT,
                gameId TEXT, gameName TEXT, duration INTEGER, upload_date INTEGER, download_date INTEGER,
                last_watch_position INTEGER, progress INTEGER NOT NULL, max_progress INTEGER NOT NULL, status INTEGER NOT NULL, type TEXT,
                videoId TEXT, id INTEGER NOT NULL, is_vod INTEGER NOT NULL, PRIMARY KEY (id)
            )
        """.trimIndent())
        db.execSQL("CREATE TABLE IF NOT EXISTS bookmarks (id TEXT NOT NULL, userId TEXT, userLogin TEXT, userName TEXT, userLogo TEXT, gameId TEXT, gameName TEXT, title TEXT, createdAt TEXT, thumbnail TEXT, type TEXT, duration TEXT, PRIMARY KEY (id))")
        // Version 14 also stored bookmark-only rows with a null download status.
        db.execSQL("""
            INSERT OR IGNORE INTO bookmarks (id, userId, userLogin, userName, userLogo, gameId, gameName, title, createdAt, thumbnail, type, duration)
            SELECT videoId, channel_id, channel_login, channel_name, channel_logo, gameId, gameName, name,
                   strftime('%Y-%m-%dT%H:%M:%fZ', upload_date / 1000.0, 'unixepoch'), thumbnail, type, duration
            FROM videos WHERE is_bookmark = 1 AND videoId IS NOT NULL AND videoId != ''
            ORDER BY id DESC
        """.trimIndent())
        db.execSQL("INSERT INTO videos1 ($VIDEO_COLUMNS) SELECT $VIDEO_COLUMNS FROM videos WHERE status IS NOT NULL")
        db.execSQL("DROP TABLE videos")
        db.execSQL("ALTER TABLE videos1 RENAME TO videos")
    }

    val FROM_25 = Migration(25, 26) { db ->
        db.execSQL("ALTER TABLE videos ADD COLUMN live INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE videos ADD COLUMN lastSegmentUrl TEXT")
    }

    val FROM_55 = Migration(55, 56) { db ->
        val hasManifestHash = db.query("SELECT * FROM videos LIMIT 0").use {
            it.getColumnIndex("vodManifestHash") >= 0
        }
        if (!hasManifestHash) db.execSQL("ALTER TABLE videos ADD COLUMN vodManifestHash TEXT")
    }

    val FROM_34 = Migration(34, 35) { db ->
        db.execSQL("ALTER TABLE videos ADD COLUMN liveCommentsArrayStarted INTEGER NOT NULL DEFAULT 0")
    }
}
