use crate::{App, Error, Result};
use rusqlite::{params, Connection, Transaction};
use std::{
    path::Path,
    sync::{Arc, PoisonError},
    time::{SystemTime, UNIX_EPOCH},
};

pub fn open(dir: &Path) -> Result<Connection> {
    std::fs::create_dir_all(dir.join("files"))?;
    let db = Connection::open(dir.join("notegram.db"))?;
    // synchronous=FULL: once a client is told "saved" it drops its own copy from the outbox,
    // so the write has to survive a power cut. cache_size and mmap keep memory small.
    db.execute_batch(
        "PRAGMA journal_mode = WAL;
         PRAGMA synchronous = FULL;
         PRAGMA foreign_keys = ON;
         PRAGMA busy_timeout = 5000;
         PRAGMA cache_size = -1024;
         PRAGMA mmap_size = 0;
         PRAGMA secure_delete = ON;
         PRAGMA journal_size_limit = 4194304;",
    )?;
    let version: i64 = db.query_row("PRAGMA user_version", [], |r| r.get(0))?;
    if version == 0 {
        db.execute_batch(&format!(
            "BEGIN; {} PRAGMA user_version = 1; COMMIT;",
            include_str!("schema.sql")
        ))?;
    }
    if version < 3 {
        // Version 2 was never released. The server stored readable link previews in it.
        let previews = if version == 2 { "ALTER TABLE message DROP COLUMN preview;" } else { "" };
        db.execute_batch(&format!("BEGIN; {previews} {}", include_str!("v3.sql")))?;
        // Unfinished uploads start again, encrypted.
        let unfinished = db
            .prepare("DELETE FROM file WHERE id NOT IN (SELECT file_id FROM message_file) RETURNING id")?
            .query_map([], |r| r.get::<_, String>(0))?
            .collect::<rusqlite::Result<Vec<_>>>()?;
        for id in unfinished {
            let _ = std::fs::remove_file(dir.join("files").join(&id));
            let _ = std::fs::remove_file(dir.join("files").join(format!("{id}.thumb")));
        }
        db.execute_batch("PRAGMA user_version = 3; COMMIT;")?;
    }
    Ok(db)
}

pub fn now() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |d| d.as_millis() as i64)
}

/// Takes the account's next change number. Must be in the same transaction as the change it numbers.
pub fn next_seq(tx: &Transaction, user: i64) -> Result<i64> {
    Ok(tx.query_row(
        "UPDATE user SET last_seq = last_seq + 1 WHERE id = ? RETURNING last_seq",
        [user],
        |r| r.get(0),
    )?)
}

pub fn create_user(tx: &Transaction, name: &str, hash: &str, admin: bool) -> Result<i64> {
    let taken: bool = tx.query_row("SELECT EXISTS(SELECT 1 FROM user WHERE name = ?)", [name], |r| r.get(0))?;
    if taken {
        return Err(Error::conflict("That name is already taken"));
    }
    tx.execute(
        "INSERT INTO user (name, password_hash, is_admin) VALUES (?, ?, ?)",
        params![name, hash, admin],
    )?;
    let id = tx.last_insert_rowid();
    tx.execute("INSERT INTO thread (user_id, is_default) VALUES (?, 1)", [id])?;
    Ok(id)
}

impl App {
    /// Runs a query off the event loop, so a slow disk never stalls live connections.
    pub async fn run<T: Send + 'static>(
        self: &Arc<Self>,
        f: impl FnOnce(&mut Connection) -> Result<T> + Send + 'static,
    ) -> Result<T> {
        let app = self.clone();
        // ponytail: one connection behind a lock. Add a reader pool if many accounts ever contend.
        tokio::task::spawn_blocking(move || f(&mut app.db.lock().unwrap_or_else(PoisonError::into_inner)))
            .await
            .map_err(|e| Error::internal(e.to_string()))?
    }
}
