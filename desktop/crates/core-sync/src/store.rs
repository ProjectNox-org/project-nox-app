use crate::protocol::{FirstSyncChoice, FirstSyncDecision, SyncError};
use nox_core_domain::{
    is_forbidden_secret_key, sanitize_repo_url, sanitize_shared_prefs, CategoryRecord,
    ChapterOrEpisodeProgress, ContentType, ExtensionRef, HistoryRecord, LibrarySummary,
    ProfileSyncPayload, ReadStateChange, RepoRef, RevisionMeta, SharedPreferencesPatch,
    SourcePrefRecord, WorkRecord, WorkTrackerRecord, XpEvent,
};
use rusqlite::{params, Connection};
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use std::path::{Path, PathBuf};
use std::sync::Mutex;

#[derive(Debug, Clone)]
pub struct TrustedPeer {
    pub device_id: String,
    pub display_name: String,
    pub platform: String,
    pub ed25519_pubkey_b64: String,
    pub last_host: String,
    pub last_port: u16,
    pub first_sync_done: bool,
    pub revoked: bool,
    pub last_seen_ms: i64,
}

#[derive(Debug, Clone)]
pub struct OutboxEntry {
    pub seq: i64,
    pub entity_kind: String,
    pub entity_key: String,
    pub payload_json: String,
    pub lamport: u64,
}

#[derive(Debug, Clone)]
pub struct SnapshotRecord {
    pub snapshot_id: String,
    pub reason: String,
    pub path: String,
    pub created_at_ms: i64,
    pub sha256: String,
}

pub struct SyncStore {
    db_path: PathBuf,
    snapshot_dir: PathBuf,
    conn: Mutex<Connection>,
}

impl SyncStore {
    pub fn open(db_path: &Path, snapshot_dir: &Path) -> Result<Self, SyncError> {
        if let Some(parent) = db_path.parent() {
            std::fs::create_dir_all(parent)?;
        }
        std::fs::create_dir_all(snapshot_dir)?;
        let conn = Connection::open(db_path)?;
        conn.execute_batch(
            "PRAGMA journal_mode = WAL;
             CREATE TABLE IF NOT EXISTS sync_meta (
                k TEXT PRIMARY KEY,
                v TEXT NOT NULL
             );
             CREATE TABLE IF NOT EXISTS peer_trust (
                device_id TEXT PRIMARY KEY,
                display_name TEXT NOT NULL,
                platform TEXT NOT NULL,
                ed25519_pubkey_b64 TEXT NOT NULL,
                last_host TEXT NOT NULL,
                last_port INTEGER NOT NULL,
                first_sync_done INTEGER NOT NULL DEFAULT 0,
                revoked INTEGER NOT NULL DEFAULT 0,
                last_seen_ms INTEGER NOT NULL
             );
             CREATE TABLE IF NOT EXISTS sync_entities (
                kind TEXT NOT NULL,
                entity_key TEXT NOT NULL,
                lamport INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL,
                updated_by_device TEXT NOT NULL,
                deleted INTEGER NOT NULL DEFAULT 0,
                payload_json TEXT NOT NULL,
                PRIMARY KEY (kind, entity_key)
             );
             CREATE TABLE IF NOT EXISTS sync_xp_events (
                event_id TEXT PRIMARY KEY,
                kind TEXT NOT NULL,
                delta_xp INTEGER NOT NULL,
                occurred_at_ms INTEGER NOT NULL,
                device_id TEXT NOT NULL
             );
             CREATE TABLE IF NOT EXISTS sync_outbox (
                seq INTEGER PRIMARY KEY AUTOINCREMENT,
                entity_kind TEXT NOT NULL,
                entity_key TEXT NOT NULL,
                payload_json TEXT NOT NULL,
                lamport INTEGER NOT NULL,
                acked INTEGER NOT NULL DEFAULT 0
             );
             CREATE TABLE IF NOT EXISTS sync_snapshots (
                snapshot_id TEXT PRIMARY KEY,
                reason TEXT NOT NULL,
                path TEXT NOT NULL,
                created_at_ms INTEGER NOT NULL,
                sha256 TEXT NOT NULL
             );
             CREATE TABLE IF NOT EXISTS pairing_rate_limits (
                peer_key TEXT PRIMARY KEY,
                fail_count INTEGER NOT NULL,
                blocked_until_ms INTEGER NOT NULL
             );
             CREATE TABLE IF NOT EXISTS media_transfers (
                transfer_id TEXT PRIMARY KEY,
                relative_path TEXT NOT NULL,
                total_size INTEGER NOT NULL,
                received_offset INTEGER NOT NULL,
                sha256_hex TEXT NOT NULL,
                completed INTEGER NOT NULL DEFAULT 0
             );",
        )?;
        Ok(Self {
            db_path: db_path.to_path_buf(),
            snapshot_dir: snapshot_dir.to_path_buf(),
            conn: Mutex::new(conn),
        })
    }

    pub fn next_lamport(&self) -> Result<u64, SyncError> {
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        let current: u64 = conn
            .query_row("SELECT v FROM sync_meta WHERE k='lamport'", [], |r| {
                let s: String = r.get(0)?;
                Ok(s.parse::<u64>().unwrap_or(0))
            })
            .unwrap_or(0);
        let next = current + 1;
        conn.execute(
            "INSERT INTO sync_meta (k, v) VALUES ('lamport', ?1)
             ON CONFLICT(k) DO UPDATE SET v=?1",
            params![next.to_string()],
        )?;
        Ok(next)
    }

    pub fn observe_lamport(&self, remote: u64) -> Result<u64, SyncError> {
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        let current: u64 = conn
            .query_row("SELECT v FROM sync_meta WHERE k='lamport'", [], |r| {
                let s: String = r.get(0)?;
                Ok(s.parse::<u64>().unwrap_or(0))
            })
            .unwrap_or(0);
        let next = current.max(remote) + 1;
        conn.execute(
            "INSERT INTO sync_meta (k, v) VALUES ('lamport', ?1)
             ON CONFLICT(k) DO UPDATE SET v=?1",
            params![next.to_string()],
        )?;
        Ok(next)
    }

    pub fn current_lamport(&self) -> Result<u64, SyncError> {
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        Ok(conn
            .query_row("SELECT v FROM sync_meta WHERE k='lamport'", [], |r| {
                let s: String = r.get(0)?;
                Ok(s.parse::<u64>().unwrap_or(0))
            })
            .unwrap_or(0))
    }

    // --- Rate limiting for pairing ---
    pub fn check_pairing_rate_limit(&self, peer_key: &str, now_ms: i64) -> Result<(), SyncError> {
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        let row: Option<(i64, i64)> = conn
            .query_row(
                "SELECT fail_count, blocked_until_ms FROM pairing_rate_limits WHERE peer_key=?1",
                params![peer_key],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .ok();
        if let Some((_fails, blocked_until)) = row {
            if blocked_until > now_ms {
                let secs = ((blocked_until - now_ms) / 1000).max(1);
                return Err(SyncError::RateLimited(secs));
            }
        }
        Ok(())
    }

    pub fn record_pairing_failure(&self, peer_key: &str, now_ms: i64) -> Result<(), SyncError> {
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        let fails: i64 = conn
            .query_row(
                "SELECT fail_count FROM pairing_rate_limits WHERE peer_key=?1",
                params![peer_key],
                |r| r.get(0),
            )
            .unwrap_or(0)
            + 1;
        let blocked_until = if fails >= 3 {
            let cooldown_secs = (15_i64 * (1_i64 << (fails - 3).min(5))).min(300);
            now_ms + cooldown_secs * 1000
        } else {
            0
        };
        conn.execute(
            "INSERT INTO pairing_rate_limits (peer_key, fail_count, blocked_until_ms)
             VALUES (?1, ?2, ?3)
             ON CONFLICT(peer_key) DO UPDATE SET fail_count=?2, blocked_until_ms=?3",
            params![peer_key, fails, blocked_until],
        )?;
        Ok(())
    }

    pub fn clear_pairing_failures(&self, peer_key: &str) -> Result<(), SyncError> {
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        conn.execute("DELETE FROM pairing_rate_limits WHERE peer_key=?1", params![peer_key])?;
        Ok(())
    }

    // --- Peer trust ---
    pub fn upsert_trusted_peer(&self, peer: &TrustedPeer) -> Result<(), SyncError> {
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        conn.execute(
            "INSERT INTO peer_trust (
                device_id, display_name, platform, ed25519_pubkey_b64,
                last_host, last_port, first_sync_done, revoked, last_seen_ms
             ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)
             ON CONFLICT(device_id) DO UPDATE SET
                display_name=?2, platform=?3, ed25519_pubkey_b64=?4,
                last_host=?5, last_port=?6, first_sync_done=?7, revoked=?8, last_seen_ms=?9",
            params![
                peer.device_id,
                peer.display_name,
                peer.platform,
                peer.ed25519_pubkey_b64,
                peer.last_host,
                peer.last_port as i64,
                peer.first_sync_done as i64,
                peer.revoked as i64,
                peer.last_seen_ms,
            ],
        )?;
        Ok(())
    }

    pub fn get_trusted_peer(&self, device_id: &str) -> Result<Option<TrustedPeer>, SyncError> {
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        let res = conn.query_row(
            "SELECT device_id, display_name, platform, ed25519_pubkey_b64,
                    last_host, last_port, first_sync_done, revoked, last_seen_ms
             FROM peer_trust WHERE device_id=?1",
            params![device_id],
            |r| {
                Ok(TrustedPeer {
                    device_id: r.get(0)?,
                    display_name: r.get(1)?,
                    platform: r.get(2)?,
                    ed25519_pubkey_b64: r.get(3)?,
                    last_host: r.get(4)?,
                    last_port: r.get::<_, i64>(5)? as u16,
                    first_sync_done: r.get::<_, i64>(6)? != 0,
                    revoked: r.get::<_, i64>(7)? != 0,
                    last_seen_ms: r.get(8)?,
                })
            },
        );
        match res {
            Ok(p) => Ok(Some(p)),
            Err(rusqlite::Error::QueryReturnedNoRows) => Ok(None),
            Err(e) => Err(SyncError::Db(e)),
        }
    }

    pub fn update_peer_endpoint(&self, device_id: &str, host: &str, port: u16, now_ms: i64) -> Result<(), SyncError> {
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        conn.execute(
            "UPDATE peer_trust SET last_host=?2, last_port=?3, last_seen_ms=?4 WHERE device_id=?1",
            params![device_id, host, port as i64, now_ms],
        )?;
        Ok(())
    }

    pub fn mark_peer_revoked(&self, device_id: &str) -> Result<(), SyncError> {
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        conn.execute("UPDATE peer_trust SET revoked=1 WHERE device_id=?1", params![device_id])?;
        Ok(())
    }

    pub fn list_trusted_peers(&self) -> Result<Vec<TrustedPeer>, SyncError> {
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        let mut stmt = conn.prepare(
            "SELECT device_id, display_name, platform, ed25519_pubkey_b64,
                    last_host, last_port, first_sync_done, revoked, last_seen_ms
             FROM peer_trust ORDER BY last_seen_ms DESC",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok(TrustedPeer {
                device_id: r.get(0)?,
                display_name: r.get(1)?,
                platform: r.get(2)?,
                ed25519_pubkey_b64: r.get(3)?,
                last_host: r.get(4)?,
                last_port: r.get::<_, i64>(5)? as u16,
                first_sync_done: r.get::<_, i64>(6)? != 0,
                revoked: r.get::<_, i64>(7)? != 0,
                last_seen_ms: r.get(8)?,
            })
        })?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }

    // --- Entity storage + outbox ---
    pub fn put_work(&self, work: &WorkRecord, enqueue_outbox: bool) -> Result<bool, SyncError> {
        let key = work.key.stable_id();
        let json = serde_json::to_string(work)?;
        self.merge_raw_entity("work", &key, &work.revision, &json, enqueue_outbox)
    }

    pub fn put_category(&self, cat: &CategoryRecord, enqueue_outbox: bool) -> Result<bool, SyncError> {
        let key = format!("{}:{}", cat.content_type.as_str(), cat.id);
        let json = serde_json::to_string(cat)?;
        self.merge_raw_entity("category", &key, &cat.revision, &json, enqueue_outbox)
    }

    pub fn put_progress(
        &self,
        prog: &ChapterOrEpisodeProgress,
        enqueue_outbox: bool,
    ) -> Result<bool, SyncError> {
        let key = format!("{}::{}", prog.work_key.stable_id(), prog.item_url);
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        let existing: Option<(u64, i64, String, bool, String)> = conn
            .query_row(
                "SELECT lamport, updated_at_ms, updated_by_device, deleted, payload_json
                 FROM sync_entities WHERE kind='progress' AND entity_key=?1",
                params![key],
                |r| {
                    Ok((
                        r.get::<_, i64>(0)? as u64,
                        r.get(1)?,
                        r.get(2)?,
                        r.get::<_, i64>(3)? != 0,
                        r.get(4)?,
                    ))
                },
            )
            .ok();

        let json = serde_json::to_string(prog)?;
        let should_apply = match existing {
            None => true,
            Some((cur_l, cur_t, cur_dev, cur_deleted, cur_json)) => {
                // Explicit mark-unread reset wins when its revision is >= current.
                let rev_wins = if prog.change_kind == ReadStateChange::ExplicitMarkUnreadReset {
                    (prog.revision.lamport, prog.revision.updated_at_ms, &prog.revision.updated_by_device)
                        >= (cur_l, cur_t, &cur_dev)
                } else {
                    is_newer(&prog.revision, cur_l, cur_t, &cur_dev)
                };
                if !rev_wins {
                    false
                } else if cur_deleted == prog.revision.deleted {
                    match (
                        canonical_json_without_revision(&cur_json),
                        canonical_json_without_revision(&json),
                    ) {
                        (Ok(a), Ok(b)) => a != b,
                        _ => true,
                    }
                } else {
                    true
                }
            }
        };
        if !should_apply {
            return Ok(false);
        }
        conn.execute(
            "INSERT INTO sync_entities (kind, entity_key, lamport, updated_at_ms, updated_by_device, deleted, payload_json)
             VALUES ('progress', ?1, ?2, ?3, ?4, ?5, ?6)
             ON CONFLICT(kind, entity_key) DO UPDATE SET
                lamport=?2, updated_at_ms=?3, updated_by_device=?4, deleted=?5, payload_json=?6",
            params![
                key,
                prog.revision.lamport as i64,
                prog.revision.updated_at_ms,
                prog.revision.updated_by_device,
                prog.revision.deleted as i64,
                json,
            ],
        )?;
        if enqueue_outbox {
            conn.execute(
                "INSERT INTO sync_outbox (entity_kind, entity_key, payload_json, lamport, acked)
                 VALUES ('progress', ?1, ?2, ?3, 0)",
                params![key, json, prog.revision.lamport as i64],
            )?;
        }
        Ok(true)
    }

    pub fn put_history(&self, hist: &HistoryRecord, enqueue_outbox: bool) -> Result<bool, SyncError> {
        let key = format!("{}::{}", hist.work_key.stable_id(), hist.item_url);
        let json = serde_json::to_string(hist)?;
        self.merge_raw_entity("history", &key, &hist.revision, &json, enqueue_outbox)
    }

    /// Strictly idempotent XP insertion: duplicate `event_id` is ignored without error.
    pub fn put_xp_event(&self, ev: &XpEvent, enqueue_outbox: bool) -> Result<bool, SyncError> {
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        let inserted = conn.execute(
            "INSERT OR IGNORE INTO sync_xp_events (event_id, kind, delta_xp, occurred_at_ms, device_id)
             VALUES (?1, ?2, ?3, ?4, ?5)",
            params![ev.event_id, ev.kind, ev.delta_xp, ev.occurred_at_ms, ev.device_id],
        )?;
        if inserted > 0 && enqueue_outbox {
            let json = serde_json::to_string(ev)?;
            conn.execute(
                "INSERT INTO sync_outbox (entity_kind, entity_key, payload_json, lamport, acked)
                 VALUES ('xp_event', ?1, ?2, ?3, 0)",
                params![ev.event_id, json, ev.occurred_at_ms],
            )?;
        }
        Ok(inserted > 0)
    }

    pub fn total_xp(&self) -> Result<i64, SyncError> {
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        Ok(conn.query_row("SELECT COALESCE(SUM(delta_xp), 0) FROM sync_xp_events", [], |r| r.get(0))?)
    }

    pub fn put_repo(&self, repo: &RepoRef, enqueue_outbox: bool) -> Result<bool, SyncError> {
        let Some(clean_url) = sanitize_repo_url(&repo.url) else {
            return Ok(false);
        };
        let sanitized = RepoRef {
            url: clean_url,
            ..repo.clone()
        };
        let json = serde_json::to_string(&sanitized)?;
        self.merge_raw_entity("repo", &sanitized.id, &sanitized.revision, &json, enqueue_outbox)
    }

    pub fn put_extension(&self, ext: &ExtensionRef, enqueue_outbox: bool) -> Result<bool, SyncError> {
        let Some(clean_repo_url) = sanitize_repo_url(&ext.repo_url) else {
            return Ok(false);
        };
        let sanitized = ExtensionRef {
            repo_url: clean_repo_url,
            ..ext.clone()
        };
        let key = format!("{}:{}", sanitized.content_type.as_str(), sanitized.pkg_name);
        let json = serde_json::to_string(&sanitized)?;
        self.merge_raw_entity("extension", &key, &sanitized.revision, &json, enqueue_outbox)
    }

    pub fn put_shared_prefs(&self, patch: &SharedPreferencesPatch) -> Result<bool, SyncError> {
        let rev = match &patch.revision {
            Some(r) => r.clone(),
            None => return Ok(false),
        };
        let clean = sanitize_shared_prefs(&patch.entries);
        let sanitized = SharedPreferencesPatch {
            entries: clean,
            revision: Some(rev.clone()),
        };
        let json = serde_json::to_string(&sanitized)?;
        self.merge_raw_entity("prefs", "shared", &rev, &json, false)
    }

    pub fn put_profile(
        &self,
        profile: &ProfileSyncPayload,
        rev: &RevisionMeta,
        enqueue_outbox: bool,
    ) -> Result<bool, SyncError> {
        let json = serde_json::to_string(profile)?;
        self.merge_raw_entity("profile", "self", rev, &json, enqueue_outbox)
    }

    pub fn get_profile(&self) -> Result<Option<ProfileSyncPayload>, SyncError> {
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        let res = conn.query_row(
            "SELECT payload_json FROM sync_entities WHERE kind='profile' AND entity_key='self' AND deleted=0",
            [],
            |r| r.get::<_, String>(0),
        );
        match res {
            Ok(s) => Ok(Some(serde_json::from_str(&s)?)),
            Err(rusqlite::Error::QueryReturnedNoRows) => Ok(None),
            Err(e) => Err(SyncError::Db(e)),
        }
    }

    pub fn put_source_pref(
        &self,
        pref: &SourcePrefRecord,
        enqueue_outbox: bool,
    ) -> Result<bool, SyncError> {
        if is_forbidden_secret_key(&pref.key) {
            return Ok(false);
        }
        let key = format!("{}:{}::{}", pref.content_type.as_str(), pref.source_pkg, pref.key);
        let json = serde_json::to_string(pref)?;
        self.merge_raw_entity("source_pref", &key, &pref.revision, &json, enqueue_outbox)
    }

    pub fn list_source_prefs(&self) -> Result<Vec<SourcePrefRecord>, SyncError> {
        self.list_typed("source_pref", false)
    }

    pub fn put_work_tracker(
        &self,
        tracker: &WorkTrackerRecord,
        enqueue_outbox: bool,
    ) -> Result<bool, SyncError> {
        let key = format!("{}::{}", tracker.work_key.stable_id(), tracker.service_id);
        let json = serde_json::to_string(tracker)?;
        self.merge_raw_entity("work_tracker", &key, &tracker.revision, &json, enqueue_outbox)
    }

    pub fn list_work_trackers(&self) -> Result<Vec<WorkTrackerRecord>, SyncError> {
        self.list_typed("work_tracker", false)
    }

    fn merge_raw_entity(
        &self,
        kind: &str,
        key: &str,
        rev: &RevisionMeta,
        payload_json: &str,
        enqueue_outbox: bool,
    ) -> Result<bool, SyncError> {
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        let existing: Option<(u64, i64, String, bool, String)> = conn
            .query_row(
                "SELECT lamport, updated_at_ms, updated_by_device, deleted, payload_json
                 FROM sync_entities WHERE kind=?1 AND entity_key=?2",
                params![kind, key],
                |r| {
                    Ok((
                        r.get::<_, i64>(0)? as u64,
                        r.get(1)?,
                        r.get(2)?,
                        r.get::<_, i64>(3)? != 0,
                        r.get(4)?,
                    ))
                },
            )
            .ok();
        if let Some((cur_l, cur_t, cur_dev, cur_deleted, cur_json)) = existing {
            if !is_newer(rev, cur_l, cur_t, &cur_dev) {
                return Ok(false);
            }
            if cur_deleted == rev.deleted {
                if let (Ok(cur_canon), Ok(new_canon)) = (
                    canonical_json_without_revision(&cur_json),
                    canonical_json_without_revision(payload_json),
                ) {
                    if cur_canon == new_canon {
                        return Ok(false);
                    }
                }
            }
        }
        conn.execute(
            "INSERT INTO sync_entities (kind, entity_key, lamport, updated_at_ms, updated_by_device, deleted, payload_json)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
             ON CONFLICT(kind, entity_key) DO UPDATE SET
                lamport=?3, updated_at_ms=?4, updated_by_device=?5, deleted=?6, payload_json=?7",
            params![
                kind,
                key,
                rev.lamport as i64,
                rev.updated_at_ms,
                rev.updated_by_device,
                rev.deleted as i64,
                payload_json,
            ],
        )?;
        if enqueue_outbox {
            conn.execute(
                "INSERT INTO sync_outbox (entity_kind, entity_key, payload_json, lamport, acked)
                 VALUES (?1, ?2, ?3, ?4, 0)",
                params![kind, key, payload_json, rev.lamport as i64],
            )?;
        }
        Ok(true)
    }

    pub fn pending_outbox_count(&self) -> Result<u64, SyncError> {
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        Ok(conn.query_row("SELECT COUNT(*) FROM sync_outbox WHERE acked=0", [], |r| {
            r.get::<_, i64>(0).map(|v| v as u64)
        })?)
    }

    pub fn read_pending_outbox(&self, limit: usize) -> Result<Vec<OutboxEntry>, SyncError> {
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        let mut stmt = conn.prepare(
            "SELECT seq, entity_kind, entity_key, payload_json, lamport
             FROM sync_outbox WHERE acked=0 ORDER BY seq ASC LIMIT ?1",
        )?;
        let rows = stmt.query_map(params![limit as i64], |r| {
            Ok(OutboxEntry {
                seq: r.get(0)?,
                entity_kind: r.get(1)?,
                entity_key: r.get(2)?,
                payload_json: r.get(3)?,
                lamport: r.get::<_, i64>(4)? as u64,
            })
        })?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }

    pub fn ack_outbox_up_to(&self, max_seq: i64) -> Result<(), SyncError> {
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        conn.execute("UPDATE sync_outbox SET acked=1 WHERE seq <= ?1", params![max_seq])?;
        Ok(())
    }

    pub fn clear_library_for_overwrite(&self) -> Result<(), SyncError> {
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        conn.execute_batch("DELETE FROM sync_entities; DELETE FROM sync_xp_events;")?;
        Ok(())
    }

    pub fn list_works(&self, include_deleted: bool) -> Result<Vec<WorkRecord>, SyncError> {
        self.list_typed("work", include_deleted)
    }

    pub fn list_categories(&self, include_deleted: bool) -> Result<Vec<CategoryRecord>, SyncError> {
        self.list_typed("category", include_deleted)
    }

    pub fn list_progress(&self, include_deleted: bool) -> Result<Vec<ChapterOrEpisodeProgress>, SyncError> {
        self.list_typed("progress", include_deleted)
    }

    pub fn list_history(&self, include_deleted: bool) -> Result<Vec<HistoryRecord>, SyncError> {
        self.list_typed("history", include_deleted)
    }

    pub fn list_repos(&self, include_deleted: bool) -> Result<Vec<RepoRef>, SyncError> {
        self.list_typed("repo", include_deleted)
    }

    pub fn list_extensions(&self, include_deleted: bool) -> Result<Vec<ExtensionRef>, SyncError> {
        self.list_typed("extension", include_deleted)
    }

    pub fn list_xp_events(&self) -> Result<Vec<XpEvent>, SyncError> {
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        let mut stmt = conn.prepare(
            "SELECT event_id, kind, delta_xp, occurred_at_ms, device_id FROM sync_xp_events ORDER BY occurred_at_ms ASC",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok(XpEvent {
                event_id: r.get(0)?,
                kind: r.get(1)?,
                delta_xp: r.get(2)?,
                occurred_at_ms: r.get(3)?,
                device_id: r.get(4)?,
            })
        })?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }

    fn list_typed<T: serde::de::DeserializeOwned>(
        &self,
        kind: &str,
        include_deleted: bool,
    ) -> Result<Vec<T>, SyncError> {
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        let sql = if include_deleted {
            "SELECT payload_json FROM sync_entities WHERE kind=?1"
        } else {
            "SELECT payload_json FROM sync_entities WHERE kind=?1 AND deleted=0"
        };
        let mut stmt = conn.prepare(sql)?;
        let rows = stmt.query_map(params![kind], |r| r.get::<_, String>(0))?;
        let mut out = Vec::new();
        for row in rows {
            let s = row?;
            out.push(serde_json::from_str(&s)?);
        }
        Ok(out)
    }

    pub fn build_summary(&self, device_id: &str, display_name: &str) -> Result<LibrarySummary, SyncError> {
        let works = self.list_works(false)?;
        let manga_count = works.iter().filter(|w| w.key.content_type == ContentType::Manga).count() as u64;
        let anime_count = works.iter().filter(|w| w.key.content_type == ContentType::Anime).count() as u64;
        let novel_count = works.iter().filter(|w| w.key.content_type == ContentType::Novel).count() as u64;
        let streaming_count = works.iter().filter(|w| w.key.content_type == ContentType::Streaming).count() as u64;
        let category_count = self.list_categories(false)?.len() as u64;
        let progress_count = self.list_progress(false)?.len() as u64;
        let history_count = self.list_history(false)?.len() as u64;
        let xp_event_count = self.list_xp_events()?.len() as u64;
        let repo_count = self.list_repos(false)?.len() as u64;

        let mut hasher = Sha256::new();
        hasher.update(device_id.as_bytes());
        hasher.update(format!("{manga_count}:{anime_count}:{novel_count}:{streaming_count}:{category_count}:{progress_count}:{history_count}:{xp_event_count}:{repo_count}").as_bytes());
        let revision_digest = hex::encode(&hasher.finalize()[..8]);

        Ok(LibrarySummary {
            device_id: device_id.to_string(),
            display_name: display_name.to_string(),
            revision_digest,
            manga_count,
            anime_count,
            novel_count,
            streaming_count,
            category_count,
            progress_count,
            history_count,
            xp_event_count,
            repo_count,
        })
    }

    /// Creates an atomic pre-overwrite snapshot of the database file.
    /// If snapshot creation fails, callers MUST abort the destructive sync operation.
    pub fn create_safety_snapshot(&self, reason: &str) -> Result<SnapshotRecord, SyncError> {
        let now_ms = chrono::Utc::now().timestamp_millis();
        let snap_id = format!("snap_{now_ms}_{}", &uuid::Uuid::new_v4().simple().to_string()[..8]);
        let dst = self.snapshot_dir.join(format!("{snap_id}.sqlite"));
        let tmp = self.snapshot_dir.join(format!("{snap_id}.sqlite.tmp"));

        // Flush WAL into main DB file before copying under lock
        let conn = self.conn.lock().map_err(|_| SyncError::SnapshotFailed("lock poisoned".into()))?;
        conn.execute_batch("PRAGMA wal_checkpoint(TRUNCATE);")
            .map_err(|e| SyncError::SnapshotFailed(e.to_string()))?;
        let bytes = std::fs::read(&self.db_path).map_err(|e| SyncError::SnapshotFailed(e.to_string()))?;
        std::fs::write(&tmp, &bytes).map_err(|e| SyncError::SnapshotFailed(e.to_string()))?;
        std::fs::rename(&tmp, &dst).map_err(|e| SyncError::SnapshotFailed(e.to_string()))?;
        let sha = hex::encode(Sha256::digest(&bytes));
        conn.execute(
            "INSERT INTO sync_snapshots (snapshot_id, reason, path, created_at_ms, sha256)
             VALUES (?1, ?2, ?3, ?4, ?5)",
            params![snap_id, reason, dst.to_string_lossy().to_string(), now_ms, sha],
        )
        .map_err(|e| SyncError::SnapshotFailed(e.to_string()))?;

        Ok(SnapshotRecord {
            snapshot_id: snap_id,
            reason: reason.to_string(),
            path: dst.to_string_lossy().to_string(),
            created_at_ms: now_ms,
            sha256: sha,
        })
    }

    pub fn restore_snapshot(&self, snapshot_id: &str) -> Result<(), SyncError> {
        let snap_path: String = {
            let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
            conn.query_row(
                "SELECT path FROM sync_snapshots WHERE snapshot_id=?1",
                params![snapshot_id],
                |r| r.get(0),
            )?
        };
        let src = Path::new(&snap_path);
        if !src.is_file() {
            return Err(SyncError::SnapshotFailed("Snapshot file missing on disk".into()));
        }
        let backup_conn = Connection::open(src)?;
        let rows: Vec<(String, String, i64, i64, String, i64, String)> = {
            let mut stmt = backup_conn.prepare(
                "SELECT kind, entity_key, lamport, updated_at_ms, updated_by_device, deleted, payload_json
                 FROM sync_entities",
            )?;
            let mapped = stmt.query_map([], |r| {
                Ok((
                    r.get(0)?,
                    r.get(1)?,
                    r.get(2)?,
                    r.get(3)?,
                    r.get(4)?,
                    r.get(5)?,
                    r.get(6)?,
                ))
            })?;
            mapped.collect::<Result<Vec<_>, _>>()?
        };
        let xps: Vec<(String, String, i32, i64, String)> = {
            let mut stmt = backup_conn.prepare(
                "SELECT event_id, kind, delta_xp, occurred_at_ms, device_id FROM sync_xp_events",
            )?;
            let mapped = stmt.query_map([], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?, r.get(4)?)))?;
            mapped.collect::<Result<Vec<_>, _>>()?
        };

        let mut conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        let tx = conn.transaction()?;
        tx.execute("DELETE FROM sync_entities", [])?;
        tx.execute("DELETE FROM sync_xp_events", [])?;
        for (k, ek, l, t, d, del, pj) in rows {
            tx.execute(
                "INSERT INTO sync_entities (kind, entity_key, lamport, updated_at_ms, updated_by_device, deleted, payload_json)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
                params![k, ek, l, t, d, del, pj],
            )?;
        }
        for (eid, k, dxp, t, d) in xps {
            tx.execute(
                "INSERT INTO sync_xp_events (event_id, kind, delta_xp, occurred_at_ms, device_id)
                 VALUES (?1, ?2, ?3, ?4, ?5)",
                params![eid, k, dxp, t, d],
            )?;
        }
        tx.commit()?;
        Ok(())
    }

    pub fn media_received_offset(&self, transfer_id: &str) -> Result<u64, SyncError> {
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        Ok(conn
            .query_row(
                "SELECT received_offset FROM media_transfers WHERE transfer_id=?1",
                params![transfer_id],
                |r| r.get::<_, i64>(0).map(|v| v as u64),
            )
            .unwrap_or(0))
    }

    pub fn record_media_progress(
        &self,
        transfer_id: &str,
        relative_path: &str,
        total_size: u64,
        received_offset: u64,
        sha256_hex: &str,
        completed: bool,
    ) -> Result<(), SyncError> {
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        conn.execute(
            "INSERT INTO media_transfers (transfer_id, relative_path, total_size, received_offset, sha256_hex, completed)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6)
             ON CONFLICT(transfer_id) DO UPDATE SET received_offset=?4, completed=?6",
            params![
                transfer_id,
                relative_path,
                total_size as i64,
                received_offset as i64,
                sha256_hex,
                completed as i64
            ],
        )?;
        Ok(())
    }

    pub fn mark_first_sync_done(&self, device_id: &str) -> Result<(), SyncError> {
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        conn.execute("UPDATE peer_trust SET first_sync_done=1 WHERE device_id=?1", params![device_id])?;
        Ok(())
    }

    pub fn export_all_prefs(&self) -> Result<Option<SharedPreferencesPatch>, SyncError> {
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        let res = conn.query_row(
            "SELECT payload_json FROM sync_entities WHERE kind='prefs' AND entity_key='shared'",
            [],
            |r| r.get::<_, String>(0),
        );
        match res {
            Ok(s) => Ok(Some(serde_json::from_str(&s)?)),
            Err(rusqlite::Error::QueryReturnedNoRows) => Ok(None),
            Err(e) => Err(SyncError::Db(e)),
        }
    }

    pub fn record_decision_audit(&self, d: &FirstSyncDecision, effective: Option<FirstSyncChoice>) -> Result<(), SyncError> {
        let conn = self.conn.lock().map_err(|_| SyncError::Protocol("lock poisoned".into()))?;
        let key = format!("first_sync_decision:{}", d.session_id);
        let val = serde_json::json!({
            "decision": d,
            "effective": effective,
        })
        .to_string();
        conn.execute(
            "INSERT INTO sync_meta (k, v) VALUES (?1, ?2) ON CONFLICT(k) DO UPDATE SET v=?2",
            params![key, val],
        )?;
        Ok(())
    }

    pub fn get_shared_prefs_map(&self) -> Result<BTreeMap<String, serde_json::Value>, SyncError> {
        Ok(self.export_all_prefs()?.map(|p| p.entries).unwrap_or_default())
    }
}

/// Canonicalizes a JSON payload with top-level `revision` stripped so identical
/// content re-sent with a newer Lamport/timestamp is treated as a no-op.
fn canonical_json_without_revision(json: &str) -> Result<String, SyncError> {
    let mut val: serde_json::Value = serde_json::from_str(json)?;
    if let serde_json::Value::Object(ref mut map) = val {
        map.remove("revision");
    }
    Ok(serde_json::to_string(&val)?)
}

/// Deterministic total ordering for LWW conflict resolution.
fn is_newer(incoming: &RevisionMeta, cur_lamport: u64, cur_ts: i64, cur_device: &str) -> bool {
    (incoming.lamport, incoming.updated_at_ms, incoming.updated_by_device.as_str())
        > (cur_lamport, cur_ts, cur_device)
}

#[cfg(test)]
mod issue94_tests {
    use super::*;

    #[test]
    fn issue94_sync_preserves_homonymous_manga_and_anime_tomato() {
        let dir = tempfile::tempdir().unwrap();
        let store = SyncStore::open(&dir.path().join("sync_issue94.db"), &dir.path().join("snaps")).unwrap();

        let manga_ext = ExtensionRef {
            pkg_name: "eu.kanade.tachiyomi.extension.pt.tomato".into(),
            content_type: ContentType::Manga,
            source_ids: vec![3298973071492789784],
            repo_url: "https://raw.githubusercontent.com/ProjectNox-org/manga-extensoes/repo/index.min.json".into(),
            version_name: "1.6.2".into(),
            enabled: true,
            revision: RevisionMeta {
                lamport: 1,
                updated_at_ms: 1_700_000_000_001,
                updated_by_device: "android-1".into(),
                deleted: false,
            },
        };
        let anime_ext = ExtensionRef {
            pkg_name: "eu.kanade.tachiyomi.animeextension.pt.tomato".into(),
            content_type: ContentType::Anime,
            source_ids: vec![3298973071492789784],
            repo_url: "https://raw.githubusercontent.com/ProjectNox-org/anime-extensoes/repo/index.min.json".into(),
            version_name: "16.19".into(),
            enabled: true,
            revision: RevisionMeta {
                lamport: 2,
                updated_at_ms: 1_700_000_000_002,
                updated_by_device: "android-1".into(),
                deleted: false,
            },
        };

        assert!(store.put_extension(&manga_ext, true).unwrap());
        assert!(store.put_extension(&anime_ext, true).unwrap());

        let exts = store.list_extensions(false).unwrap();
        assert_eq!(exts.len(), 2, "Both Tomato Manga and Tomato Anime must coexist after sync");
        assert!(exts.iter().any(|e| e.pkg_name == "eu.kanade.tachiyomi.extension.pt.tomato" && e.content_type == ContentType::Manga));
        assert!(exts.iter().any(|e| e.pkg_name == "eu.kanade.tachiyomi.animeextension.pt.tomato" && e.content_type == ContentType::Anime));
    }
}
