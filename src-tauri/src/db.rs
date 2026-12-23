use crate::models::{
    AppSettings, BrowserExtension, CustomFolderPlaylist, FolderTrack, LibraryItem, LinkedFolder,
    OnlinePlaylist, Playlist,
};
use chrono::Utc;
use rusqlite::{params, Connection};
use std::path::Path;
use std::sync::Mutex;
use uuid::Uuid;

/// A consistent copy of the open database (including the latest writes in the WAL, which a plain file copy misses).
fn backup_connection(conn: &Connection, target: &Path) -> Result<(), String> {
    let tmp = target.with_extension("tmp-yedek");
    let _ = std::fs::remove_file(&tmp);
    conn.execute("VACUUM INTO ?1", params![tmp.to_string_lossy()])
        .map_err(|e| tx!("Backup failed: {e}", "Yedekleme başarısız: {e}"))?;
    std::fs::rename(&tmp, target).map_err(|e| tx!("Backup failed: {e}", "Yedekleme başarısız: {e}"))
}

pub struct Database {
    conn: Mutex<Connection>,
}

impl Database {
    pub fn new(db_path: &Path) -> Result<Self, String> {
        if let Some(parent) = db_path.parent() {
            std::fs::create_dir_all(parent)
                .map_err(|e| tx!("Couldn't create the database folder: {e}", "Veritabanı dizini oluşturulamadı: {e}"))?;
        }

        let conn = Connection::open(db_path)
            .map_err(|e| tx!("Couldn't open the SQLite database: {e}", "SQLite veritabanı açılamadı: {e}"))?;

        conn.execute_batch(
            "
            PRAGMA journal_mode = WAL;
            PRAGMA synchronous = NORMAL;
            PRAGMA foreign_keys = ON;

            CREATE TABLE IF NOT EXISTS library (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                uploader TEXT NOT NULL,
                source_url TEXT NOT NULL,
                thumbnail TEXT,
                file_path TEXT NOT NULL UNIQUE,
                media_type TEXT NOT NULL,
                format TEXT NOT NULL,
                quality_label TEXT NOT NULL,
                duration REAL,
                file_size INTEGER NOT NULL DEFAULT 0,
                is_favorite INTEGER NOT NULL DEFAULT 0,
                play_count INTEGER NOT NULL DEFAULT 0,
                added_at TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS playlists (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                description TEXT NOT NULL DEFAULT '',
                created_at TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS playlist_items (
                playlist_id TEXT NOT NULL,
                library_id TEXT NOT NULL,
                position INTEGER NOT NULL DEFAULT 0,
                added_at TEXT NOT NULL,
                PRIMARY KEY (playlist_id, library_id),
                FOREIGN KEY (playlist_id) REFERENCES playlists(id) ON DELETE CASCADE,
                FOREIGN KEY (library_id) REFERENCES library(id) ON DELETE CASCADE
            );

            CREATE TABLE IF NOT EXISTS settings (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS linked_folders (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                folder_path TEXT NOT NULL UNIQUE,
                added_at TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS online_playlists (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                url TEXT NOT NULL UNIQUE,
                thumbnail TEXT,
                track_count INTEGER NOT NULL DEFAULT 0,
                added_at TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS browser_extensions (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                description TEXT NOT NULL DEFAULT '',
                version TEXT NOT NULL DEFAULT '1.0.0',
                author TEXT NOT NULL DEFAULT 'User',
                match_pattern TEXT NOT NULL DEFAULT '*',
                js_code TEXT NOT NULL DEFAULT '',
                css_code TEXT NOT NULL DEFAULT '',
                enabled INTEGER NOT NULL DEFAULT 1,
                is_builtin INTEGER NOT NULL DEFAULT 0,
                created_at TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS custom_playlists (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                created_at TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS custom_playlist_tracks (
                playlist_id TEXT NOT NULL,
                file_path TEXT NOT NULL,
                title TEXT NOT NULL,
                file_name TEXT NOT NULL,
                folder_name TEXT NOT NULL DEFAULT '',
                ext TEXT NOT NULL DEFAULT 'MP3',
                media_type TEXT NOT NULL DEFAULT 'audio',
                file_size INTEGER NOT NULL DEFAULT 0,
                added_at TEXT NOT NULL,
                PRIMARY KEY (playlist_id, file_path),
                FOREIGN KEY (playlist_id) REFERENCES custom_playlists(id) ON DELETE CASCADE
            );
            ",
        )
        .map_err(|e| tx!("Couldn't create the database tables: {e}", "Veritabanı tabloları oluşturulamadı: {e}"))?;

        Ok(Self {
            conn: Mutex::new(conn),
        })
    }

    /// Creates an automatic safety backup of tkplay.db whenever a newer app version starts.
    /// Existing music libraries, linked folders, custom playlists, and settings are always preserved.
    pub fn record_version_and_backup(&self, db_path: &Path, current_version: &str) {
        let Ok(conn) = self.conn.lock() else {
            return;
        };
        let prev: Option<String> = conn
            .query_row(
                "SELECT value FROM settings WHERE key = 'last_app_version'",
                [],
                |r| r.get(0),
            )
            .ok();

        if let Some(old_ver) = prev.as_deref() {
            if old_ver != current_version && db_path.is_file() {
                if let Some(parent) = db_path.parent() {
                    let safe_old = old_ver.replace(['/', '\\', ':', '*', '?', '"', '<', '>', '|'], "_");
                    let backup_path = parent.join(format!("tkplay.db.bak-v{safe_old}"));
                    let _ = backup_connection(&conn, &backup_path);
                }
            }
        }

        let _ = conn.execute(
            "INSERT INTO settings (key, value) VALUES ('last_app_version', ?1)
             ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            params![current_version],
        );
    }

    pub fn backup_to(&self, target: &Path) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        backup_connection(&conn, target)
    }

    /// Was the file downloaded from the same link?
    pub fn is_download_of(&self, file_path: &str, source_url: &str) -> bool {
        let Ok(conn) = self.conn.lock() else {
            return false;
        };
        conn.query_row(
            "SELECT 1 FROM library WHERE file_path = ?1 COLLATE NOCASE AND source_url = ?2",
            params![file_path, source_url],
            |_| Ok(()),
        )
        .is_ok()
    }

    /// Returns the record's id; if the file was already saved, this is the old record's id.
    pub fn upsert_library_item(&self, item: &LibraryItem) -> Result<String, String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        conn.query_row(
            "INSERT INTO library (
                id, title, uploader, source_url, thumbnail, file_path,
                media_type, format, quality_label, duration, file_size,
                is_favorite, play_count, added_at
            ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14)
            ON CONFLICT(file_path) DO UPDATE SET
                title = excluded.title,
                uploader = excluded.uploader,
                source_url = COALESCE(NULLIF(excluded.source_url, ''), library.source_url),
                thumbnail = COALESCE(excluded.thumbnail, library.thumbnail),
                media_type = excluded.media_type,
                format = excluded.format,
                quality_label = excluded.quality_label,
                duration = COALESCE(excluded.duration, library.duration),
                file_size = excluded.file_size,
                added_at = excluded.added_at
            RETURNING id",
            params![
                item.id,
                item.title,
                item.uploader,
                item.source_url,
                item.thumbnail,
                item.file_path,
                item.media_type,
                item.format,
                item.quality_label,
                item.duration,
                item.file_size as i64,
                if item.is_favorite { 1 } else { 0 },
                item.play_count as i64,
                item.added_at,
            ],
            |r| r.get(0),
        )
        .map_err(|e| tx!("Couldn't save to the library: {e}", "Kütüphane kaydı yapılamadı: {e}"))
    }

    pub fn list_library(&self) -> Result<Vec<LibraryItem>, String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        let mut stmt = conn
            .prepare(
                "SELECT id, title, uploader, source_url, thumbnail, file_path,
                        media_type, format, quality_label, duration, file_size,
                        is_favorite, play_count, added_at
                 FROM library
                 ORDER BY added_at DESC",
            )
            .map_err(|e| e.to_string())?;

        let rows = stmt
            .query_map([], |row| {
                Ok(LibraryItem {
                    id: row.get(0)?,
                    title: row.get(1)?,
                    uploader: row.get(2)?,
                    source_url: row.get(3)?,
                    thumbnail: row.get(4)?,
                    file_path: row.get(5)?,
                    media_type: row.get(6)?,
                    format: row.get(7)?,
                    quality_label: row.get(8)?,
                    duration: row.get(9)?,
                    file_size: row.get::<_, i64>(10)? as u64,
                    is_favorite: row.get::<_, i64>(11)? != 0,
                    play_count: row.get::<_, i64>(12)? as u64,
                    added_at: row.get(13)?,
                })
            })
            .map_err(|e| e.to_string())?;

        let mut items = Vec::new();
        for item in rows {
            if let Ok(it) = item {
                items.push(it);
            }
        }
        Ok(items)
    }

    pub fn toggle_favorite(&self, id: &str) -> Result<bool, String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        conn.execute(
            "UPDATE library SET is_favorite = CASE WHEN is_favorite = 1 THEN 0 ELSE 1 END WHERE id = ?1",
            params![id],
        )
        .map_err(|e| e.to_string())?;

        let fav: i64 = conn
            .query_row(
                "SELECT is_favorite FROM library WHERE id = ?1",
                params![id],
                |r| r.get(0),
            )
            .map_err(|e| e.to_string())?;
        Ok(fav != 0)
    }

    pub fn increment_play_count(&self, id: &str) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        conn.execute(
            "UPDATE library SET play_count = play_count + 1 WHERE id = ?1",
            params![id],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn delete_library_item(&self, id: &str, delete_file: bool) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        if delete_file {
            if let Ok(path) = conn.query_row::<String, _, _>(
                "SELECT file_path FROM library WHERE id = ?1",
                params![id],
                |r| r.get(0),
            ) {
                let _ = std::fs::remove_file(path);
            }
        }
        conn.execute("DELETE FROM library WHERE id = ?1", params![id])
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn create_playlist(&self, name: &str, description: &str) -> Result<Playlist, String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        let id = Uuid::new_v4().to_string();
        let created_at = Utc::now().to_rfc3339();
        conn.execute(
            "INSERT INTO playlists (id, name, description, created_at) VALUES (?1, ?2, ?3, ?4)",
            params![id, name, description, created_at],
        )
        .map_err(|e| e.to_string())?;

        Ok(Playlist {
            id,
            name: name.to_string(),
            description: description.to_string(),
            item_count: 0,
            cover_thumbnail: None,
            created_at,
        })
    }

    pub fn list_playlists(&self) -> Result<Vec<Playlist>, String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        let mut stmt = conn
            .prepare(
                "SELECT p.id, p.name, p.description, p.created_at,
                        COUNT(pi.library_id) as cnt,
                        (SELECT l.thumbnail FROM playlist_items pi2
                         JOIN library l ON l.id = pi2.library_id
                         WHERE pi2.playlist_id = p.id AND l.thumbnail IS NOT NULL
                         ORDER BY pi2.added_at DESC LIMIT 1) as cover
                 FROM playlists p
                 LEFT JOIN playlist_items pi ON pi.playlist_id = p.id
                 GROUP BY p.id
                 ORDER BY p.created_at DESC",
            )
            .map_err(|e| e.to_string())?;

        let rows = stmt
            .query_map([], |row| {
                Ok(Playlist {
                    id: row.get(0)?,
                    name: row.get(1)?,
                    description: row.get(2)?,
                    created_at: row.get(3)?,
                    item_count: row.get::<_, i64>(4)? as usize,
                    cover_thumbnail: row.get(5)?,
                })
            })
            .map_err(|e| e.to_string())?;

        let mut list = Vec::new();
        for p in rows {
            if let Ok(pl) = p {
                list.push(pl);
            }
        }
        Ok(list)
    }

    pub fn add_to_playlist(&self, playlist_id: &str, library_id: &str) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        let now = Utc::now().to_rfc3339();
        conn.execute(
            "INSERT OR IGNORE INTO playlist_items (playlist_id, library_id, added_at) VALUES (?1, ?2, ?3)",
            params![playlist_id, library_id, now],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn remove_from_playlist(&self, playlist_id: &str, library_id: &str) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        conn.execute(
            "DELETE FROM playlist_items WHERE playlist_id = ?1 AND library_id = ?2",
            params![playlist_id, library_id],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn delete_playlist(&self, playlist_id: &str) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        conn.execute("DELETE FROM playlists WHERE id = ?1", params![playlist_id])
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn get_playlist_items(&self, playlist_id: &str) -> Result<Vec<LibraryItem>, String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        let mut stmt = conn
            .prepare(
                "SELECT l.id, l.title, l.uploader, l.source_url, l.thumbnail, l.file_path,
                        l.media_type, l.format, l.quality_label, l.duration, l.file_size,
                        l.is_favorite, l.play_count, l.added_at
                 FROM library l
                 JOIN playlist_items pi ON pi.library_id = l.id
                 WHERE pi.playlist_id = ?1
                 ORDER BY pi.added_at DESC",
            )
            .map_err(|e| e.to_string())?;

        let rows = stmt
            .query_map(params![playlist_id], |row| {
                Ok(LibraryItem {
                    id: row.get(0)?,
                    title: row.get(1)?,
                    uploader: row.get(2)?,
                    source_url: row.get(3)?,
                    thumbnail: row.get(4)?,
                    file_path: row.get(5)?,
                    media_type: row.get(6)?,
                    format: row.get(7)?,
                    quality_label: row.get(8)?,
                    duration: row.get(9)?,
                    file_size: row.get::<_, i64>(10)? as u64,
                    is_favorite: row.get::<_, i64>(11)? != 0,
                    play_count: row.get::<_, i64>(12)? as u64,
                    added_at: row.get(13)?,
                })
            })
            .map_err(|e| e.to_string())?;

        let mut items = Vec::new();
        for item in rows {
            if let Ok(it) = item {
                items.push(it);
            }
        }
        Ok(items)
    }

    pub fn load_settings(&self) -> AppSettings {
        let conn = match self.conn.lock() {
            Ok(c) => c,
            Err(_) => return AppSettings::default(),
        };
        let raw: Result<String, _> = conn.query_row(
            "SELECT value FROM settings WHERE key = 'app_settings'",
            [],
            |r| r.get(0),
        );
        match raw {
            Ok(json) => serde_json::from_str(&json).unwrap_or_default(),
            Err(_) => AppSettings::default(),
        }
    }

    pub fn save_settings(&self, settings: &AppSettings) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        let json = serde_json::to_string(settings).map_err(|e| e.to_string())?;
        conn.execute(
            "INSERT INTO settings (key, value) VALUES ('app_settings', ?1)
             ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            params![json],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn get_pref(&self, key: &str) -> Option<String> {
        let conn = self.conn.lock().ok()?;
        conn.query_row(
            "SELECT value FROM settings WHERE key = ?1",
            params![key],
            |r| r.get(0),
        )
        .ok()
    }

    pub fn set_pref(&self, key: &str, value: &str) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        conn.execute(
            "INSERT INTO settings (key, value) VALUES (?1, ?2)
             ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            params![key, value],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn add_linked_folder(&self, name: &str, folder_path: &str) -> Result<LinkedFolder, String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        let id = Uuid::new_v4().to_string();
        let added_at = Utc::now().to_rfc3339();
        conn.execute(
            "INSERT INTO linked_folders (id, name, folder_path, added_at) VALUES (?1, ?2, ?3, ?4)
             ON CONFLICT(folder_path) DO UPDATE SET name = excluded.name",
            params![id, name, folder_path, added_at],
        )
        .map_err(|e| tx!("Couldn't link the folder: {e}", "Klasör bağlanamadı: {e}"))?;

        let (real_id, real_name, real_path, real_added): (String, String, String, String) = conn
            .query_row(
                "SELECT id, name, folder_path, added_at FROM linked_folders WHERE folder_path = ?1",
                params![folder_path],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
            )
            .map_err(|e| e.to_string())?;

        Ok(LinkedFolder {
            id: real_id,
            name: real_name,
            folder_path: real_path,
            track_count: 0,
            added_at: real_added,
        })
    }

    pub fn list_linked_folders(&self) -> Result<Vec<LinkedFolder>, String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        let mut stmt = conn
            .prepare("SELECT id, name, folder_path, added_at FROM linked_folders ORDER BY added_at DESC")
            .map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map([], |r| {
                Ok(LinkedFolder {
                    id: r.get(0)?,
                    name: r.get(1)?,
                    folder_path: r.get(2)?,
                    track_count: 0,
                    added_at: r.get(3)?,
                })
            })
            .map_err(|e| e.to_string())?;
        let mut out = Vec::new();
        for item in rows.flatten() {
            out.push(item);
        }
        Ok(out)
    }

    pub fn remove_linked_folder(&self, id: &str) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        conn.execute("DELETE FROM linked_folders WHERE id = ?1", params![id])
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn save_online_playlist(
        &self,
        name: &str,
        url: &str,
        thumbnail: Option<&str>,
        track_count: usize,
    ) -> Result<OnlinePlaylist, String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        let id = Uuid::new_v4().to_string();
        let added_at = Utc::now().to_rfc3339();
        conn.execute(
            "INSERT INTO online_playlists (id, name, url, thumbnail, track_count, added_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6)
             ON CONFLICT(url) DO UPDATE SET
               name = excluded.name,
               thumbnail = COALESCE(excluded.thumbnail, online_playlists.thumbnail),
               track_count = excluded.track_count",
            params![id, name, url, thumbnail, track_count as i64, added_at],
        )
        .map_err(|e| tx!("Couldn't save the online playlist: {e}", "Online liste kaydedilemedi: {e}"))?;

        let row = conn
            .query_row(
                "SELECT id, name, url, thumbnail, track_count, added_at FROM online_playlists WHERE url = ?1",
                params![url],
                |r| {
                    Ok(OnlinePlaylist {
                        id: r.get(0)?,
                        name: r.get(1)?,
                        url: r.get(2)?,
                        thumbnail: r.get(3)?,
                        track_count: r.get::<_, i64>(4)? as usize,
                        added_at: r.get(5)?,
                    })
                },
            )
            .map_err(|e| e.to_string())?;
        Ok(row)
    }

    pub fn list_online_playlists(&self) -> Result<Vec<OnlinePlaylist>, String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        let mut stmt = conn
            .prepare("SELECT id, name, url, thumbnail, track_count, added_at FROM online_playlists ORDER BY added_at DESC")
            .map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map([], |r| {
                Ok(OnlinePlaylist {
                    id: r.get(0)?,
                    name: r.get(1)?,
                    url: r.get(2)?,
                    thumbnail: r.get(3)?,
                    track_count: r.get::<_, i64>(4)? as usize,
                    added_at: r.get(5)?,
                })
            })
            .map_err(|e| e.to_string())?;
        let mut out = Vec::new();
        for item in rows.flatten() {
            out.push(item);
        }
        Ok(out)
    }

    pub fn delete_online_playlist(&self, id: &str) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        conn.execute("DELETE FROM online_playlists WHERE id = ?1", params![id])
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn list_extensions(&self) -> Result<Vec<BrowserExtension>, String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        let mut stmt = conn
            .prepare(
                "SELECT id, name, description, version, author, match_pattern,
                        js_code, css_code, enabled, is_builtin, created_at
                 FROM browser_extensions
                 ORDER BY is_builtin DESC, created_at ASC",
            )
            .map_err(|e| e.to_string())?;

        let rows = stmt
            .query_map([], |r| {
                Ok(BrowserExtension {
                    id: r.get(0)?,
                    name: r.get(1)?,
                    description: r.get(2)?,
                    version: r.get(3)?,
                    author: r.get(4)?,
                    match_pattern: r.get(5)?,
                    js_code: r.get(6)?,
                    css_code: r.get(7)?,
                    enabled: r.get::<_, i64>(8)? != 0,
                    is_builtin: r.get::<_, i64>(9)? != 0,
                    created_at: r.get(10)?,
                })
            })
            .map_err(|e| e.to_string())?;

        let mut out = Vec::new();
        for item in rows.flatten() {
            out.push(item);
        }
        Ok(out)
    }

    pub fn upsert_extension(&self, ext: &BrowserExtension) -> Result<BrowserExtension, String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        conn.execute(
            "INSERT INTO browser_extensions (
                id, name, description, version, author, match_pattern,
                js_code, css_code, enabled, is_builtin, created_at
            ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11)
            ON CONFLICT(id) DO UPDATE SET
                name = excluded.name,
                description = excluded.description,
                version = excluded.version,
                author = excluded.author,
                match_pattern = excluded.match_pattern,
                js_code = excluded.js_code,
                css_code = excluded.css_code,
                enabled = excluded.enabled",
            params![
                ext.id,
                ext.name,
                ext.description,
                ext.version,
                ext.author,
                ext.match_pattern,
                ext.js_code,
                ext.css_code,
                if ext.enabled { 1 } else { 0 },
                if ext.is_builtin { 1 } else { 0 },
                ext.created_at,
            ],
        )
        .map_err(|e| tx!("Couldn't save the extension: {e}", "Eklenti kaydedilemedi: {e}"))?;
        Ok(ext.clone())
    }

    pub fn seed_builtin_extensions(&self, builtins: &[BrowserExtension]) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        for ext in builtins {
            // Keep user's enabled toggle if builtin already exists, but update code & version
            conn.execute(
                "INSERT INTO browser_extensions (
                    id, name, description, version, author, match_pattern,
                    js_code, css_code, enabled, is_builtin, created_at
                ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, 1, ?10)
                ON CONFLICT(id) DO UPDATE SET
                    name = excluded.name,
                    description = excluded.description,
                    version = excluded.version,
                    author = excluded.author,
                    match_pattern = excluded.match_pattern,
                    js_code = excluded.js_code,
                    css_code = excluded.css_code,
                    is_builtin = 1",
                params![
                    ext.id,
                    ext.name,
                    ext.description,
                    ext.version,
                    ext.author,
                    ext.match_pattern,
                    ext.js_code,
                    ext.css_code,
                    if ext.enabled { 1 } else { 0 },
                    ext.created_at,
                ],
            )
            .map_err(|e| tx!("Couldn't load a built-in extension: {e}", "Yerleşik eklenti yüklenemedi: {e}"))?;
        }
        Ok(())
    }

    pub fn toggle_extension(&self, id: &str, enabled: bool) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        conn.execute(
            "UPDATE browser_extensions SET enabled = ?1 WHERE id = ?2",
            params![if enabled { 1 } else { 0 }, id],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn delete_extension(&self, id: &str) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        conn.execute(
            "DELETE FROM browser_extensions WHERE id = ?1 AND is_builtin = 0",
            params![id],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn list_custom_playlists(&self) -> Result<Vec<CustomFolderPlaylist>, String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        let mut stmt = conn
            .prepare(
                "SELECT p.id, p.name, p.created_at, COUNT(t.file_path) as cnt
                 FROM custom_playlists p
                 LEFT JOIN custom_playlist_tracks t ON t.playlist_id = p.id
                 GROUP BY p.id
                 ORDER BY p.created_at DESC",
            )
            .map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map([], |r| {
                Ok(CustomFolderPlaylist {
                    id: r.get(0)?,
                    name: r.get(1)?,
                    created_at: r.get(2)?,
                    track_count: r.get::<_, i64>(3)? as usize,
                })
            })
            .map_err(|e| e.to_string())?;
        let mut out = Vec::new();
        for item in rows.flatten() {
            out.push(item);
        }
        Ok(out)
    }

    pub fn create_custom_playlist(&self, name: &str) -> Result<CustomFolderPlaylist, String> {
        let clean = name.trim();
        if clean.is_empty() {
            return Err(tx!("The playlist name can't be empty.", "Liste adı boş olamaz."));
        }
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        let id = Uuid::new_v4().to_string();
        let created_at = Utc::now().to_rfc3339();
        conn.execute(
            "INSERT INTO custom_playlists (id, name, created_at) VALUES (?1, ?2, ?3)",
            params![id, clean, created_at],
        )
        .map_err(|e| tx!("Couldn't create the playlist: {e}", "Liste oluşturulamadı: {e}"))?;
        Ok(CustomFolderPlaylist {
            id,
            name: clean.to_string(),
            track_count: 0,
            created_at,
        })
    }

    pub fn delete_custom_playlist(&self, id: &str) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        conn.execute("DELETE FROM custom_playlists WHERE id = ?1", params![id])
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn add_tracks_to_custom_playlist(
        &self,
        playlist_id: &str,
        tracks: &[FolderTrack],
    ) -> Result<usize, String> {
        let mut conn = self.conn.lock().map_err(|e| e.to_string())?;
        let tx = conn.transaction().map_err(|e| e.to_string())?;
        let now = Utc::now().to_rfc3339();
        let mut inserted = 0usize;
        for t in tracks {
            let n = tx
                .execute(
                    "INSERT OR IGNORE INTO custom_playlist_tracks (
                        playlist_id, file_path, title, file_name, folder_name, ext, media_type, file_size, added_at
                    ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)",
                    params![
                        playlist_id,
                        t.file_path,
                        t.title,
                        t.file_name,
                        t.folder_name,
                        t.ext,
                        t.media_type,
                        t.file_size as i64,
                        now,
                    ],
                )
                .map_err(|e| tx!("Couldn't add the song: {e}", "Şarkı eklenemedi: {e}"))?;
            inserted += n;
        }
        tx.commit().map_err(|e| e.to_string())?;
        Ok(inserted)
    }

    pub fn remove_track_from_custom_playlist(
        &self,
        playlist_id: &str,
        file_path: &str,
    ) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        conn.execute(
            "DELETE FROM custom_playlist_tracks WHERE playlist_id = ?1 AND file_path = ?2",
            params![playlist_id, file_path],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn get_custom_playlist_tracks(&self, playlist_id: &str) -> Result<Vec<FolderTrack>, String> {
        let conn = self.conn.lock().map_err(|e| e.to_string())?;
        let mut stmt = conn
            .prepare(
                "SELECT file_path, title, file_name, folder_name, ext, media_type, file_size
                 FROM custom_playlist_tracks
                 WHERE playlist_id = ?1
                 ORDER BY added_at ASC, title ASC",
            )
            .map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map(params![playlist_id], |r| {
                let fp: String = r.get(0)?;
                Ok(FolderTrack {
                    id: fp.clone(),
                    file_path: fp,
                    title: r.get(1)?,
                    file_name: r.get(2)?,
                    folder_name: r.get(3)?,
                    ext: r.get(4)?,
                    media_type: r.get(5)?,
                    file_size: r.get::<_, i64>(6)? as u64,
                })
            })
            .map_err(|e| e.to_string())?;
        let mut out = Vec::new();
        for item in rows.flatten() {
            if std::path::Path::new(&item.file_path).is_file() {
                out.push(item);
            }
        }
        Ok(out)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn item(id: &str, url: &str) -> LibraryItem {
        LibraryItem {
            id: id.into(),
            title: "Şarkı".into(),
            uploader: "x".into(),
            source_url: url.into(),
            thumbnail: None,
            file_path: "C:\\Müzik\\Şarkı.mp3".into(),
            media_type: "audio".into(),
            format: "MP3".into(),
            quality_label: "MP3".into(),
            duration: None,
            file_size: 1,
            is_favorite: false,
            play_count: 0,
            added_at: Utc::now().to_rfc3339(),
        }
    }

    #[test]
    fn redownload_keeps_its_id_for_playlists_and_backup_has_the_latest_rows() {
        let dir = std::env::temp_dir().join(format!("tkplay-db-{}", Uuid::new_v4()));
        let db = Database::new(&dir.join("tkplay.db")).unwrap();
        let list = db.create_playlist("Liste", "").unwrap();
        assert_eq!(db.upsert_library_item(&item("ilk", "https://x/a")).unwrap(), "ilk");
        let id = db.upsert_library_item(&item("ikinci", "https://x/a")).unwrap();
        assert_eq!(id, "ilk");
        db.add_to_playlist(&list.id, &id).unwrap();
        assert!(db.is_download_of("C:\\Müzik\\Şarkı.mp3", "https://x/a"));
        assert!(!db.is_download_of("C:\\Müzik\\Şarkı.mp3", "https://x/b"));

        let copy = dir.join("yedek.db");
        db.backup_to(&copy).unwrap();
        db.backup_to(&copy).unwrap();
        assert_eq!(Database::new(&copy).unwrap().get_playlist_items(&list.id).unwrap().len(), 1);
        drop(db);
        let _ = std::fs::remove_dir_all(&dir);
    }
}
