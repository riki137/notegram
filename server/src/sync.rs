use crate::{
    auth::User,
    db::{next_seq, now},
    files::{check_id, unlink},
    preview, App, Error, Result,
};
use axum::{
    body::Body,
    extract::{Path, Query, State},
    http::{header, StatusCode},
    response::{IntoResponse, Response},
    Json,
};
use rusqlite::{params, OptionalExtension, Row, Transaction};
use serde::Deserialize;
use std::{convert::Infallible, sync::Arc, time::Duration};

const HEARTBEAT: Duration = Duration::from_secs(15);
const BATCH: usize = 200;

/// A message as JSON, built by SQLite so rows go straight to the socket.
const MESSAGE: &str = "json_object(
  'id', m.id, 'thread_id', m.thread_id, 'body', m.body, 'created_at', m.created_at, 'edited_at', m.edited_at,
  'deleted', json(iif(m.deleted_at IS NULL, 'false', 'true')), 'seq', m.seq, 'preview', json(m.preview),
  'files', (SELECT json_group_array(json_object(
      'id', f.id, 'name', f.name, 'mime', f.mime, 'size', f.size, 'width', f.width, 'height', f.height,
      'duration', f.duration, 'thumbhash', f.thumbhash, 'has_thumb', json(iif(f.has_thumb, 'true', 'false'))
    ) ORDER BY mf.position) FROM message_file mf JOIN file f ON f.id = mf.file_id WHERE mf.message_n = m.n))";

fn json_response(body: String) -> Response {
    ([(header::CONTENT_TYPE, "application/json")], body).into_response()
}

fn one(tx: &Transaction, id: &str) -> Result<String> {
    Ok(tx.query_row(&format!("SELECT {MESSAGE} FROM message m WHERE m.id = ?"), [id], |r| r.get(0))?)
}

#[derive(Deserialize)]
pub struct NewMessage {
    #[serde(default)]
    body: String,
    thread_id: Option<i64>,
    #[serde(default)]
    files: Vec<String>,
}

pub async fn put(
    State(app): State<Arc<App>>,
    user: User,
    Path(id): Path<String>,
    Json(m): Json<NewMessage>,
) -> Result<Response> {
    check_id(&id)?;
    if m.body.trim().is_empty() && m.files.is_empty() {
        return Err(Error::bad("The message is empty"));
    }
    let a = app.clone();
    let (link, body) = (id.clone(), if m.files.is_empty() { m.body.clone() } else { String::new() });
    let json = app
        .run(move |db| {
            let tx = db.transaction()?;
            // A repeated request (or one already overtaken by a delete) returns what is stored.
            if let Some(owner) = owner(&tx, &id)? {
                return if owner == user.id { one(&tx, &id) } else { Err(Error::conflict("Message id already used")) };
            }
            let thread: i64 = tx
                .query_row(
                    "SELECT id FROM thread WHERE user_id = ?1 AND iif(?2 IS NULL, is_default, id = ?2)",
                    params![user.id, m.thread_id],
                    |r| r.get(0),
                )
                .optional()?
                .ok_or_else(|| Error::bad("Unknown thread"))?;
            let mut search = m.body.clone();
            for file in &m.files {
                let ready: Option<(String, u64)> = tx
                    .query_row(
                        "SELECT name, size FROM file WHERE id = ? AND user_id = ?
                         AND NOT EXISTS (SELECT 1 FROM message_file WHERE file_id = file.id)",
                        params![file, user.id],
                        |r| Ok((r.get(0)?, r.get::<_, i64>(1)? as u64)),
                    )
                    .optional()?;
                match ready {
                    Some((name, size)) if a.received(file) == size => {
                        search.push('\n');
                        search.push_str(&name);
                    }
                    _ => return Err(Error::conflict("files_missing")), // the client uploads them again
                }
            }
            let seq = next_seq(&tx, user.id)?;
            tx.execute(
                "INSERT INTO message (id, user_id, thread_id, body, search, created_at, seq) VALUES (?1, ?2, ?3, ?4, ?5,
                 max(?6, 1 + coalesce((SELECT max(created_at) FROM message WHERE user_id = ?2), 0)), ?7)",
                params![id, user.id, thread, m.body, search, now(), seq],
            )?;
            let n = tx.last_insert_rowid();
            for (i, file) in m.files.iter().enumerate() {
                tx.execute("INSERT INTO message_file VALUES (?, ?, ?)", params![n, file, i as i64])?;
            }
            let json = one(&tx, &id)?;
            tx.commit()?;
            Ok(json)
        })
        .await?;
    app.changed.send_replace(());
    preview::start(&app, user.id, link, body);
    Ok(json_response(json))
}

fn owner(tx: &Transaction, id: &str) -> Result<Option<i64>> {
    Ok(tx.query_row("SELECT user_id FROM message WHERE id = ?", [id], |r| r.get(0)).optional()?)
}

#[derive(Deserialize)]
pub struct Edit {
    body: String,
}

pub async fn edit(
    State(app): State<Arc<App>>,
    user: User,
    Path(id): Path<String>,
    Json(e): Json<Edit>,
) -> Result<Response> {
    let (link, new) = (id.clone(), e.body.clone());
    let json = app
        .run(move |db| {
            let tx = db.transaction()?;
            let (n, body, deleted, files): (i64, String, bool, Option<String>) = tx
                .query_row(
                    "SELECT n, body, deleted_at IS NOT NULL,
                       (SELECT group_concat(f.name, char(10)) FROM message_file mf JOIN file f ON f.id = mf.file_id WHERE mf.message_n = n)
                     FROM message WHERE id = ? AND user_id = ?",
                    params![id, user.id],
                    |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
                )
                .optional()?
                .ok_or_else(Error::not_found)?;
            if deleted || body == e.body {
                return one(&tx, &id);
            }
            if e.body.trim().is_empty() && files.is_none() {
                return Err(Error::bad("The message is empty"));
            }
            let seq = next_seq(&tx, user.id)?;
            let search = format!("{}\n{}", e.body, files.unwrap_or_default());
            tx.execute(
                "UPDATE message SET body = ?, search = ?, preview = NULL, edited_at = ?, seq = ? WHERE n = ?",
                params![e.body, search, now(), seq, n],
            )?;
            let json = one(&tx, &id)?;
            tx.commit()?;
            Ok(json)
        })
        .await?;
    app.changed.send_replace(());
    preview::start(&app, user.id, link, new);
    Ok(json_response(json))
}

pub async fn delete(State(app): State<Arc<App>>, user: User, Path(id): Path<String>) -> Result<StatusCode> {
    check_id(&id)?;
    let a = app.clone();
    app.run(move |db| {
        let tx = db.transaction()?;
        match owner(&tx, &id)? {
            Some(owner) if owner != user.id => return Err(Error::not_found()),
            Some(_) => {}
            // Deleted before it ever arrived: leave a tombstone, so a create still on its way loses.
            None => {
                tx.execute(
                    "INSERT INTO message (id, user_id, thread_id, created_at, seq) VALUES (?1, ?2,
                       (SELECT id FROM thread WHERE user_id = ?2 AND is_default = 1),
                       max(?3, 1 + coalesce((SELECT max(created_at) FROM message WHERE user_id = ?2), 0)), ?4)",
                    params![id, user.id, now(), next_seq(&tx, user.id)?],
                )?;
            }
        }
        let gone: bool =
            tx.query_row("SELECT deleted_at IS NOT NULL FROM message WHERE id = ?", [&id], |r| r.get(0))?;
        if gone {
            return Ok(());
        }
        let files = tx
            .prepare(
                "DELETE FROM file WHERE id IN
                 (SELECT file_id FROM message_file JOIN message ON n = message_n WHERE message.id = ?) RETURNING id",
            )?
            .query_map([&id], |r| r.get::<_, String>(0))?
            .collect::<rusqlite::Result<Vec<_>>>()?;
        let seq = next_seq(&tx, user.id)?;
        tx.execute(
            "UPDATE message SET body = '', search = '', preview = NULL, deleted_at = ?, seq = ? WHERE id = ?",
            params![now(), seq, id],
        )?;
        tx.commit()?;
        files.iter().for_each(|f| unlink(&a, f));
        Ok(())
    })
    .await?;
    app.changed.send_replace(());
    Ok(StatusCode::NO_CONTENT)
}

#[derive(Deserialize)]
pub struct Page {
    before: Option<i64>,
    #[serde(default)]
    q: String,
}

/// History, newest first. `cursor` is read in the same snapshot, so following it with
/// `/api/events?since=cursor` misses nothing.
pub async fn list(State(app): State<Arc<App>>, user: User, Query(p): Query<Page>) -> Result<Response> {
    let terms = fts_query(&p.q);
    if !p.q.is_empty() && terms.is_empty() {
        return Ok(json_response(r#"{"messages":[],"more":false}"#.into()));
    }
    let body = app
        .run(move |db| {
            let tx = db.transaction()?;
            let cursor: i64 = tx.query_row("SELECT last_seq FROM user WHERE id = ?", [user.id], |r| r.get(0))?;
            let matching = if terms.is_empty() {
                "?3 = ''"
            } else {
                "m.n IN (SELECT rowid FROM message_fts WHERE message_fts MATCH ?3)"
            };
            let rows = tx
                .prepare(&format!(
                    "SELECT {MESSAGE} FROM message m WHERE m.user_id = ?1 AND m.created_at < ?2 AND m.deleted_at IS NULL
                     AND {matching} ORDER BY m.created_at DESC LIMIT 100"
                ))?
                .query_map(params![user.id, p.before.unwrap_or(i64::MAX), terms], |r: &Row| r.get::<_, String>(0))?
                .collect::<rusqlite::Result<Vec<_>>>()?;
            Ok(format!(
                r#"{{"messages":[{}],"cursor":{cursor},"more":{}}}"#,
                rows.join(","),
                rows.len() == 100
            ))
        })
        .await?;
    Ok(json_response(body))
}

/// Every word must match, each as a prefix. Quoting keeps user input out of the FTS5 syntax.
fn fts_query(q: &str) -> String {
    q.split(|c: char| !c.is_alphanumeric())
        .filter(|w| !w.is_empty())
        .map(|w| format!("\"{w}\"*"))
        .collect::<Vec<_>>()
        .join(" ")
}

struct Batch {
    messages: Vec<String>,
    cursor: i64,
    reset: bool,
}

/// None when the session no longer exists.
fn batch(db: &mut rusqlite::Connection, user: User, since: i64) -> Result<Option<Batch>> {
    let tx = db.transaction()?;
    let last: Option<i64> = tx
        .query_row(
            "SELECT u.last_seq FROM session s JOIN user u ON u.id = s.user_id WHERE s.id = ?",
            [user.session],
            |r| r.get(0),
        )
        .optional()?;
    let Some(last) = last else { return Ok(None) };
    // The client knows more than we do: the database was restored from a backup. It has to start over.
    if since > last {
        return Ok(Some(Batch { messages: vec![], cursor: last, reset: true }));
    }
    let mut cursor = since;
    let messages = if since == last {
        vec![]
    } else {
        tx.prepare_cached(&format!(
            "SELECT {MESSAGE}, m.seq FROM message m WHERE m.user_id = ? AND m.seq > ? ORDER BY m.seq LIMIT {BATCH}"
        ))?
        .query_map([user.id, since], |r| {
            cursor = r.get(1)?;
            r.get(0)
        })?
        .collect::<rusqlite::Result<_>>()?
    };
    Ok(Some(Batch { messages, cursor, reset: false }))
}

#[derive(Deserialize)]
pub struct Since {
    since: i64,
}

/// Catch-up and live updates in one stream. The wake-up signal carries no data: messages always come
/// from the database, so a missed or merged signal can't lose one.
pub async fn events(State(app): State<Arc<App>>, user: User, Query(Since { since }): Query<Since>) -> Response {
    let stream = async_stream::stream! {
        let mut changed = app.changed.subscribe();
        let mut cursor = since;
        let mut hello = true; // the first batch is sent even when empty: it tells the client it is live
        loop {
            changed.borrow_and_update();
            loop {
                let Ok(Some(b)) = app.run(move |db| batch(db, user, cursor)).await else { return };
                let full = b.messages.len() == BATCH;
                cursor = b.cursor;
                if hello || b.reset || !b.messages.is_empty() {
                    hello = false;
                    yield Ok::<_, Infallible>(format!(
                        "data: {{\"messages\":[{}],\"cursor\":{},\"reset\":{}}}\n\n",
                        b.messages.join(","), b.cursor, b.reset
                    ));
                }
                if b.reset { return }
                if !full { break }
            }
            tokio::select! {
                _ = changed.changed() => {}
                _ = tokio::time::sleep(HEARTBEAT) => yield Ok(":\n\n".to_string()),
            }
        }
    };
    (
        [
            (header::CONTENT_TYPE, "text/event-stream"),
            (header::CACHE_CONTROL, "no-cache, no-transform"),
            (header::HeaderName::from_static("x-accel-buffering"), "no"), // nginx: don't hold events back
        ],
        Body::from_stream(stream),
    )
        .into_response()
}

#[cfg(test)]
mod tests {
    #[test]
    fn fts_query_is_always_valid_syntax() {
        assert_eq!(super::fts_query("  žltý kôň "), "\"žltý\"* \"kôň\"*");
        assert_eq!(super::fts_query("a\"b OR (c*"), "\"a\"* \"b\"* \"OR\"* \"c\"*");
        assert_eq!(super::fts_query("\"*()"), "");
    }
}
