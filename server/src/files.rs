use crate::{
    auth::{MediaUser, User},
    App, Error, Result,
};
use axum::{
    body::{Body, Bytes},
    extract::{Path, Query, Request, State},
    http::{header, HeaderValue, StatusCode},
    response::{IntoResponse, Response},
    Json,
};
use futures_util::StreamExt;
use rusqlite::{params, OptionalExtension};
use serde::Deserialize;
use serde_json::{json, Value};
use std::{
    path::PathBuf,
    sync::Arc,
    time::{Duration, SystemTime},
};
use tokio::io::{AsyncSeekExt, AsyncWriteExt};
use tower::ServiceExt;
use tower_http::services::ServeFile;

const ABANDONED: Duration = Duration::from_secs(24 * 3600);
const MAX_THUMB: usize = 512 * 1024;

/// Ids become file names, so only a canonical UUID is accepted.
pub fn check_id(id: &str) -> Result<()> {
    let ok = id.len() == 36
        && id.bytes().enumerate().all(|(i, b)| match i {
            8 | 13 | 18 | 23 => b == b'-',
            _ => matches!(b, b'0'..=b'9' | b'a'..=b'f'),
        });
    ok.then_some(()).ok_or_else(|| Error::bad("Invalid id"))
}

pub fn unlink(app: &App, id: &str) {
    let _ = std::fs::remove_file(app.file(id));
    let _ = std::fs::remove_file(app.thumb(id));
}

impl App {
    fn file(&self, id: &str) -> PathBuf {
        self.dir.join("files").join(id)
    }

    fn thumb(&self, id: &str) -> PathBuf {
        self.dir.join("files").join(format!("{id}.thumb"))
    }

    /// The length on disk is the only record of upload progress, so it is right even after a crash.
    pub fn received(&self, id: &str) -> u64 {
        std::fs::metadata(self.file(id)).map_or(0, |m| m.len())
    }

    /// Deletes uploads that never became part of a message, and files nothing refers to.
    pub async fn collect_garbage(self: &Arc<Self>) -> Result<()> {
        let app = self.clone();
        self.run(move |db| {
            let mut state = db.prepare(
                "SELECT EXISTS(SELECT 1 FROM message_file WHERE file_id = f.id) FROM file f WHERE f.id = ?",
            )?;
            for entry in std::fs::read_dir(app.dir.join("files"))?.flatten() {
                let name = entry.file_name().to_string_lossy().into_owned();
                let id = name.trim_end_matches(".thumb");
                let attached: Option<bool> = state.query_row([id], |r| r.get(0)).optional()?;
                let old = entry
                    .metadata()
                    .and_then(|m| m.modified())
                    .is_ok_and(|t| SystemTime::now().duration_since(t).is_ok_and(|age| age > ABANDONED));
                if attached.is_none() || (attached == Some(false) && old) {
                    db.execute("DELETE FROM file WHERE id = ?", [id])?;
                    unlink(&app, id);
                }
            }
            Ok(())
        })
        .await
    }
}

#[derive(Deserialize)]
pub struct NewFile {
    id: String,
    name: String,
    mime: String,
    size: i64,
    width: Option<i64>,
    height: Option<i64>,
    duration: Option<f64>,
    thumbhash: Option<String>,
}

/// Announces a file and says how much of it is already here. Safe to repeat: that is how an upload resumes.
pub async fn create(State(app): State<Arc<App>>, user: User, Json(f): Json<NewFile>) -> Result<Json<Value>> {
    check_id(&f.id)?;
    let name: String = f.name.chars().filter(|c| !c.is_control() && !matches!(c, '/' | '\\')).take(200).collect();
    if name.is_empty() || f.size < 0 || f.mime.len() > 100 || f.thumbhash.as_ref().is_some_and(|t| t.len() > 100) {
        return Err(Error::bad("Invalid file"));
    }
    let mime = if HeaderValue::from_str(&f.mime).is_ok() && f.mime.contains('/') { f.mime } else { "application/octet-stream".into() };
    let a = app.clone();
    app.run(move |db| {
        db.execute(
            "INSERT INTO file (id, user_id, name, mime, size, width, height, duration, thumbhash)
             VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING",
            params![f.id, user.id, name, mime, f.size, f.width, f.height, f.duration, f.thumbhash],
        )?;
        owned(db, &f.id, user.id)?;
        if f.size == 0 {
            std::fs::File::create(a.file(&f.id))?;
        }
        Ok(Json(json!({ "received": a.received(&f.id) })))
    })
    .await
}

fn owned(db: &rusqlite::Connection, id: &str, user: i64) -> Result<u64> {
    db.query_row("SELECT size FROM file WHERE id = ? AND user_id = ?", params![id, user], |r| r.get::<_, i64>(0))
        .optional()?
        .map(|s| s as u64)
        .ok_or_else(Error::not_found)
}

#[derive(Deserialize)]
pub struct Offset {
    offset: u64,
}

pub async fn upload(
    State(app): State<Arc<App>>,
    user: User,
    Path(id): Path<String>,
    Query(Offset { offset }): Query<Offset>,
    body: Body,
) -> Result<Json<Value>> {
    check_id(&id)?;
    let i = id.clone();
    let size = app.run(move |db| owned(db, &i, user.id)).await?;
    let received = app.received(&id);
    if offset > received || offset >= size {
        return Ok(Json(json!({ "received": received }))); // the client carries on from here
    }
    // Writes at an explicit position instead of appending: if a dropped connection is still being
    // read while the client already resumed, both write the same bytes to the same place.
    let mut file = tokio::fs::OpenOptions::new().create(true).truncate(false).write(true).open(app.file(&id)).await?;
    file.set_max_buf_size(64 * 1024);
    file.seek(std::io::SeekFrom::Start(offset)).await?;
    let mut at = offset;
    let mut body = body.into_data_stream();
    while let Some(chunk) = body.next().await {
        let Ok(chunk) = chunk else { break }; // connection lost: keep what arrived
        at += chunk.len() as u64;
        if at > size {
            return Err(Error::bad("More data than announced"));
        }
        file.write_all(&chunk).await?;
    }
    file.flush().await?;
    if at == size {
        file.sync_data().await?;
    }
    Ok(Json(json!({ "received": app.received(&id) })))
}

pub async fn put_thumb(
    State(app): State<Arc<App>>,
    user: User,
    Path(id): Path<String>,
    body: Bytes,
) -> Result<StatusCode> {
    check_id(&id)?;
    if body.is_empty() || body.len() > MAX_THUMB {
        return Err(Error::bad("Invalid thumbnail"));
    }
    let a = app.clone();
    app.run(move |db| {
        owned(db, &id, user.id)?;
        std::fs::write(a.thumb(&id), &body)?;
        db.execute("UPDATE file SET has_thumb = 1 WHERE id = ?", [id])?;
        Ok(StatusCode::NO_CONTENT)
    })
    .await
}

pub async fn get_thumb(
    State(app): State<Arc<App>>,
    MediaUser(user): MediaUser,
    Path(id): Path<String>,
    req: Request,
) -> Result<Response> {
    check_id(&id)?;
    let i = id.clone();
    app.run(move |db| owned(db, &i, user)).await?;
    // Thumbnails are WebP or JPEG depending on the sender; browsers and Android detect which.
    serve(app.thumb(&id), "image/webp", None, req).await
}

pub async fn get_file(
    State(app): State<Arc<App>>,
    MediaUser(user): MediaUser,
    Path((id, _name)): Path<(String, String)>,
    req: Request,
) -> Result<Response> {
    check_id(&id)?;
    let i = id.clone();
    let (name, mime): (String, String) = app
        .run(move |db| {
            db.query_row("SELECT name, mime FROM file WHERE id = ? AND user_id = ?", params![i, user], |r| {
                Ok((r.get(0)?, r.get(1)?))
            })
            .optional()?
            .ok_or_else(Error::not_found)
        })
        .await?;
    let download = req.uri().query().is_some_and(|q| q.split('&').any(|p| p == "dl=1"));
    let kind = if download { "attachment" } else { "inline" };
    let disposition = format!("{kind}; filename*=UTF-8''{}", percent_encode(&name));
    serve(app.file(&id), &mime, Some(disposition), req).await
}

async fn serve(path: PathBuf, mime: &str, disposition: Option<String>, req: Request) -> Result<Response> {
    let mut res = ServeFile::new(path)
        .oneshot(req)
        .await
        .map_err(|e| Error::internal(e.to_string()))?
        .into_response();
    if res.status() == StatusCode::NOT_FOUND {
        return Err(Error::not_found());
    }
    let h = res.headers_mut();
    h.insert(header::CONTENT_TYPE, HeaderValue::from_str(mime).map_err(|e| Error::internal(e.to_string()))?);
    h.insert(header::X_CONTENT_TYPE_OPTIONS, HeaderValue::from_static("nosniff"));
    h.insert(header::CACHE_CONTROL, HeaderValue::from_static("private, max-age=31536000, immutable"));
    // Uploaded HTML and SVG may run scripts, but in an isolated origin that can't reach the account.
    // PDFs are exempt because browsers refuse to open their viewer in a sandbox.
    if mime != "application/pdf" {
        h.insert(header::CONTENT_SECURITY_POLICY, HeaderValue::from_static("sandbox allow-scripts allow-popups"));
    }
    if let Some(d) = disposition {
        h.insert(header::CONTENT_DISPOSITION, d.parse().map_err(|_| Error::bad("Invalid file name"))?);
    }
    Ok(res)
}

fn percent_encode(s: &str) -> String {
    s.bytes()
        .map(|b| match b {
            b'a'..=b'z' | b'A'..=b'Z' | b'0'..=b'9' | b'.' | b'-' | b'_' => (b as char).to_string(),
            _ => format!("%{b:02X}"),
        })
        .collect()
}
