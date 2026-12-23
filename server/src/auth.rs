use crate::{
    db::{create_user, now},
    App, Error, Result,
};
use argon2::{
    password_hash::{PasswordHash, PasswordHasher, PasswordVerifier, SaltString},
    Algorithm, Argon2, Params, Version,
};
use axum::{
    extract::{FromRequestParts, Path, State},
    http::{header, request::Parts, HeaderMap, StatusCode},
    response::{IntoResponse, Response},
    Json,
};
use rusqlite::{params, OptionalExtension};
use serde::Deserialize;
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::{
    collections::HashMap,
    sync::{Arc, Mutex},
    time::{Duration, Instant},
};

const PAIR_TTL: Duration = Duration::from_secs(300);
const COOKIE_AGE: u32 = 400 * 24 * 3600; // the longest browsers accept
const MAX_FAILS: u32 = 5;
const LOCKOUT: Duration = Duration::from_secs(30);

#[derive(Default)]
pub struct Limits {
    pairs: Mutex<HashMap<String, (i64, Instant)>>,
    fails: Mutex<HashMap<String, (u32, Instant)>>,
}

pub fn random_hex<const N: usize>() -> String {
    let mut b = [0u8; N];
    getrandom::fill(&mut b).expect("system randomness");
    hex(&b)
}

pub fn hex(b: &[u8]) -> String {
    b.iter().map(|b| format!("{b:02x}")).collect()
}

fn token_hash(token: &str) -> String {
    hex(&Sha256::digest(token.as_bytes()))
}

/// OWASP's low-memory Argon2id setting (7 MiB), to respect the server's memory budget.
fn argon() -> Argon2<'static> {
    Argon2::new(
        Algorithm::Argon2id,
        Version::V0x13,
        Params::new(7168, 5, 1, None).expect("valid params"),
    )
}

pub fn hash_password(password: &str) -> Result<String> {
    if password.chars().count() < 8 {
        return Err(Error::bad("The password needs at least 8 characters"));
    }
    let mut salt = [0u8; 16];
    getrandom::fill(&mut salt).expect("system randomness");
    let salt = SaltString::encode_b64(&salt).map_err(|e| Error::internal(e.to_string()))?;
    Ok(argon()
        .hash_password(password.as_bytes(), &salt)
        .map_err(|e| Error::internal(e.to_string()))?
        .to_string())
}

fn verify(password: &str, hash: &str) -> bool {
    PasswordHash::new(hash).is_ok_and(|h| argon().verify_password(password.as_bytes(), &h).is_ok())
}

fn check_name(name: &str) -> Result<String> {
    let name = name.trim();
    if name.is_empty() || name.chars().count() > 64 {
        return Err(Error::bad("The name needs 1 to 64 characters"));
    }
    Ok(name.to_string())
}

impl App {
    /// Password hashing runs one at a time: each run takes 7 MiB.
    async fn hashing<T: Send + 'static>(&self, f: impl FnOnce() -> T + Send + 'static) -> Result<T> {
        let _permit = self.hashing.acquire().await.map_err(|e| Error::internal(e.to_string()))?;
        tokio::task::spawn_blocking(f).await.map_err(|e| Error::internal(e.to_string()))
    }
}

/// The signed-in account, from the web cookie or a native app's bearer token.
#[derive(Clone, Copy)]
pub struct User {
    pub id: i64,
    pub session: i64,
    is_admin: bool,
}

fn token(headers: &HeaderMap) -> Option<&str> {
    if let Some(v) = headers.get(header::AUTHORIZATION) {
        return v.to_str().ok()?.strip_prefix("Bearer ");
    }
    headers
        .get_all(header::COOKIE)
        .iter()
        .filter_map(|v| v.to_str().ok())
        .flat_map(|v| v.split(';'))
        .find_map(|c| c.trim().strip_prefix("notessimo="))
}

impl FromRequestParts<Arc<App>> for User {
    type Rejection = Error;
    async fn from_request_parts(parts: &mut Parts, app: &Arc<App>) -> Result<Self> {
        let hash = token_hash(token(&parts.headers).ok_or_else(Error::unauthorized)?);
        app.run(move |db| {
            db.query_row(
                "SELECT u.id, s.id, u.is_admin FROM session s JOIN user u ON u.id = s.user_id WHERE s.token_hash = ?",
                [hash],
                |r| Ok(User { id: r.get(0)?, session: r.get(1)?, is_admin: r.get(2)? }),
            )
            .optional()?
            .ok_or_else(Error::unauthorized)
        })
        .await
    }
}

/// Whoever may read media: a signed-in account, or a media key in the URL.
pub struct MediaUser(pub i64);

impl FromRequestParts<Arc<App>> for MediaUser {
    type Rejection = Error;
    async fn from_request_parts(parts: &mut Parts, app: &Arc<App>) -> Result<Self> {
        let key = parts
            .uri
            .query()
            .and_then(|q| q.split('&').find_map(|p| p.strip_prefix("k=")))
            .map(str::to_string);
        let Some(key) = key else {
            return Ok(MediaUser(User::from_request_parts(parts, app).await?.id));
        };
        app.run(move |db| {
            db.query_row("SELECT user_id FROM session WHERE media_key = ?", [key], |r| r.get(0))
                .optional()?
                .map(MediaUser)
                .ok_or_else(Error::unauthorized)
        })
        .await
    }
}

#[derive(Deserialize)]
pub struct Credentials {
    name: String,
    password: String,
    #[serde(flatten)]
    device: Device,
}

#[derive(Deserialize)]
pub struct Device {
    #[serde(default)]
    device: String,
    /// Native apps get the token in the response, browsers get an HttpOnly cookie.
    #[serde(default)]
    native: bool,
}

fn cookie(headers: &HeaderMap, value: &str, age: u32) -> String {
    let https = headers.get("x-forwarded-proto").is_some_and(|v| v.as_bytes().starts_with(b"https"));
    let secure = if https { "; Secure" } else { "" };
    format!("notessimo={value}; Path=/; HttpOnly; SameSite=Strict; Max-Age={age}{secure}")
}

async fn start_session(app: &Arc<App>, headers: &HeaderMap, user: i64, device: Device) -> Result<Response> {
    let (token, media_key) = (random_hex::<32>(), random_hex::<16>());
    let (hash, key) = (token_hash(&token), media_key.clone());
    let name: String = device.device.chars().take(64).collect();
    let me = app
        .run(move |db| {
            db.execute(
                "INSERT INTO session (token_hash, media_key, user_id, device_name, created_at, last_seen)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?5)",
                params![hash, key, user, name, now()],
            )?;
            me_json(db, user)
        })
        .await?;
    if device.native {
        return Ok(Json(json!({ "user": me, "token": token, "media_key": media_key })).into_response());
    }
    let cookie = cookie(headers, &token, COOKIE_AGE);
    Ok(([(header::SET_COOKIE, cookie)], Json(json!({ "user": me }))).into_response())
}

fn me_json(db: &rusqlite::Connection, user: i64) -> Result<Value> {
    Ok(db.query_row(
        "SELECT u.name, u.is_admin, t.id FROM user u JOIN thread t ON t.user_id = u.id AND t.is_default = 1 WHERE u.id = ?",
        [user],
        |r| {
            Ok(json!({ "id": user, "name": r.get::<_, String>(0)?, "is_admin": r.get::<_, bool>(1)?, "thread_id": r.get::<_, i64>(2)? }))
        },
    )?)
}

pub async fn status(State(app): State<Arc<App>>) -> Result<Json<Value>> {
    let setup = app
        .run(|db| Ok(db.query_row("SELECT NOT EXISTS(SELECT 1 FROM user)", [], |r| r.get::<_, bool>(0))?))
        .await?;
    Ok(Json(json!({ "app": "notessimo", "version": env!("CARGO_PKG_VERSION"), "needs_setup": setup })))
}

pub async fn setup(State(app): State<Arc<App>>, headers: HeaderMap, Json(c): Json<Credentials>) -> Result<Response> {
    let name = check_name(&c.name)?;
    let hash = app.hashing(move || hash_password(&c.password)).await??;
    let user = app.run(move |db| first_user(db, &name, &hash)).await?;
    start_session(&app, &headers, user, c.device).await
}

pub fn first_user(db: &mut rusqlite::Connection, name: &str, hash: &str) -> Result<i64> {
    let tx = db.transaction()?;
    if tx.query_row("SELECT EXISTS(SELECT 1 FROM user)", [], |r| r.get(0))? {
        return Err(Error::conflict("Notessimo is already set up. Please sign in."));
    }
    let id = create_user(&tx, name, hash, true)?;
    tx.commit()?;
    Ok(id)
}

pub async fn login(State(app): State<Arc<App>>, headers: HeaderMap, Json(c): Json<Credentials>) -> Result<Response> {
    // ponytail: counted per name, because the client address is unreliable behind a proxy. Someone
    // could keep a name locked for new logins; devices already signed in are not affected.
    let key = c.name.trim().to_lowercase();
    {
        let mut fails = app.limits.fails.lock().unwrap();
        fails.retain(|_, (_, at)| at.elapsed() < LOCKOUT);
        if fails.get(&key).is_some_and(|(n, _)| *n >= MAX_FAILS) || fails.len() > 1000 {
            return Err(Error(StatusCode::TOO_MANY_REQUESTS, "Too many attempts. Wait 30 seconds.".into()));
        }
        // Counted before the check, so parallel guesses can't slip past the limit.
        let f = fails.entry(key.clone()).or_insert((0, Instant::now()));
        *f = (f.0 + 1, Instant::now());
    }
    let name = c.name.trim().to_string();
    let found: Option<(i64, String)> = app
        .run(move |db| {
            Ok(db
                .query_row("SELECT id, password_hash FROM user WHERE name = ?", [name], |r| Ok((r.get(0)?, r.get(1)?)))
                .optional()?)
        })
        .await?;
    let user = app
        .hashing(move || match found {
            Some((id, hash)) => verify(&c.password, &hash).then_some(id),
            // Take the same time as for a real account, so names can't be guessed.
            None => {
                let _ = hash_password(&format!("{}--------", c.password));
                None
            }
        })
        .await?
        .ok_or_else(|| Error(StatusCode::UNAUTHORIZED, "Wrong name or password".into()))?;
    app.limits.fails.lock().unwrap().remove(&key);
    start_session(&app, &headers, user, c.device).await
}

pub async fn me(State(app): State<Arc<App>>, user: User, headers: HeaderMap) -> Result<Response> {
    let me = app
        .run(move |db| {
            db.execute("UPDATE session SET last_seen = ? WHERE id = ?", params![now(), user.session])?;
            me_json(db, user.id)
        })
        .await?;
    let mut res = Json(me).into_response();
    // Renews the cookie, so a device in regular use never gets signed out.
    if let (None, Some(t)) = (headers.get(header::AUTHORIZATION), token(&headers)) {
        if let Ok(v) = cookie(&headers, t, COOKIE_AGE).parse() {
            res.headers_mut().insert(header::SET_COOKIE, v);
        }
    }
    Ok(res)
}

pub async fn logout(State(app): State<Arc<App>>, user: User, headers: HeaderMap) -> Result<Response> {
    app.run(move |db| Ok(db.execute("DELETE FROM session WHERE id = ?", [user.session])?)).await?;
    app.changed.send_replace(());
    Ok(([(header::SET_COOKIE, cookie(&headers, "", 0))], StatusCode::NO_CONTENT).into_response())
}

pub async fn sessions(State(app): State<Arc<App>>, user: User) -> Result<Json<Vec<Value>>> {
    app.run(move |db| {
        let mut q = db.prepare("SELECT id, device_name, last_seen FROM session WHERE user_id = ? ORDER BY last_seen DESC")?;
        let rows = q.query_map([user.id], |r| {
            let id: i64 = r.get(0)?;
            Ok(json!({ "id": id, "device": r.get::<_, String>(1)?, "last_seen": r.get::<_, i64>(2)?, "current": id == user.session }))
        })?;
        Ok(Json(rows.collect::<rusqlite::Result<_>>()?))
    })
    .await
}

pub async fn revoke(State(app): State<Arc<App>>, user: User, Path(id): Path<i64>) -> Result<StatusCode> {
    app.run(move |db| Ok(db.execute("DELETE FROM session WHERE id = ? AND user_id = ?", [id, user.id])?)).await?;
    app.changed.send_replace(()); // open event streams notice they were signed out
    Ok(StatusCode::NO_CONTENT)
}

#[derive(Deserialize)]
pub struct NewPassword {
    old: String,
    new: String,
}

pub async fn password(State(app): State<Arc<App>>, user: User, Json(p): Json<NewPassword>) -> Result<StatusCode> {
    let hash: String = app
        .run(move |db| Ok(db.query_row("SELECT password_hash FROM user WHERE id = ?", [user.id], |r| r.get(0))?))
        .await?;
    let new = app
        .hashing(move || {
            if !verify(&p.old, &hash) {
                return Err(Error::bad("The current password is wrong"));
            }
            hash_password(&p.new)
        })
        .await??;
    app.run(move |db| {
        db.execute("UPDATE user SET password_hash = ? WHERE id = ?", params![new, user.id])?;
        db.execute("DELETE FROM session WHERE user_id = ? AND id <> ?", [user.id, user.session])?;
        Ok(())
    })
    .await?;
    app.changed.send_replace(());
    Ok(StatusCode::NO_CONTENT)
}

pub async fn pair(State(app): State<Arc<App>>, user: User) -> Json<Value> {
    let code = random_hex::<16>();
    let mut pairs = app.limits.pairs.lock().unwrap();
    pairs.retain(|_, (id, at)| *id != user.id && at.elapsed() < PAIR_TTL);
    pairs.insert(code.clone(), (user.id, Instant::now()));
    Json(json!({ "code": code, "expires_in": PAIR_TTL.as_secs() }))
}

#[derive(Deserialize)]
pub struct Claim {
    code: String,
    #[serde(flatten)]
    device: Device,
}

pub async fn claim(State(app): State<Arc<App>>, headers: HeaderMap, Json(c): Json<Claim>) -> Result<Response> {
    let found = app.limits.pairs.lock().unwrap().remove(&c.code);
    match found {
        Some((user, at)) if at.elapsed() < PAIR_TTL => start_session(&app, &headers, user, c.device).await,
        _ => Err(Error(StatusCode::GONE, "This code has expired. Create a new one in Settings.".into())),
    }
}

fn admin(user: User) -> Result<()> {
    user.is_admin.then_some(()).ok_or_else(|| Error(StatusCode::FORBIDDEN, "Only the admin can do this".into()))
}

pub async fn users(State(app): State<Arc<App>>, user: User) -> Result<Json<Vec<Value>>> {
    admin(user)?;
    app.run(|db| {
        let mut q = db.prepare("SELECT id, name, is_admin FROM user ORDER BY id")?;
        let rows = q.query_map([], |r| {
            Ok(json!({ "id": r.get::<_, i64>(0)?, "name": r.get::<_, String>(1)?, "is_admin": r.get::<_, bool>(2)? }))
        })?;
        Ok(Json(rows.collect::<rusqlite::Result<_>>()?))
    })
    .await
}

#[derive(Deserialize)]
pub struct NewUser {
    name: String,
    password: String,
}

pub async fn add_user(State(app): State<Arc<App>>, user: User, Json(n): Json<NewUser>) -> Result<StatusCode> {
    admin(user)?;
    let name = check_name(&n.name)?;
    let hash = app.hashing(move || hash_password(&n.password)).await??;
    app.run(move |db| {
        let tx = db.transaction()?;
        create_user(&tx, &name, &hash, false)?;
        Ok(tx.commit()?)
    })
    .await?;
    Ok(StatusCode::CREATED)
}

pub async fn remove_user(State(app): State<Arc<App>>, user: User, Path(id): Path<i64>) -> Result<StatusCode> {
    admin(user)?;
    if id == user.id {
        return Err(Error::bad("You can't remove your own account"));
    }
    app.run(move |db| Ok(db.execute("DELETE FROM user WHERE id = ?", [id])?)).await?;
    app.changed.send_replace(());
    app.collect_garbage().await?; // removes the account's files from disk
    Ok(StatusCode::NO_CONTENT)
}
