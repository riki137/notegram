//! Notes are encrypted on the devices and the server never gets the key. It needs cryptography only for passwords
//! that are typed here (`NOTEGRAM_PASSWORD`, `passwd`), and to encrypt what version 0.1 stored readable.
//! The formats are the same as in web/src/lib/crypto.ts.
use crate::{
    auth::hex,
    db::next_seq,
    files::unlink,
    App, Error, Result,
};
use aes_gcm::{
    aead::{Aead, Payload},
    Aes256Gcm, KeyInit, Nonce,
};
use argon2::{Algorithm, Argon2, Params, Version};
use base64ct::{Base64, Encoding};
use hmac::{Hmac, Mac};
use rusqlite::{params, OptionalExtension};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::{
    fs::File,
    io::{Read, Write},
    path::Path,
    sync::Arc,
};

const FRAME: usize = 64 * 1024;
const TAG: usize = 16;

/// What a device sends instead of the password.
// ponytail: devices also apply Unicode NFC. Terminals and .env files give composed letters already.
pub fn auth_from_password(server: &str, name: &str, password: &str) -> Result<String> {
    let salt = Sha256::digest(format!("notegram\n{server}\n{}", name.trim().to_ascii_lowercase()));
    let mut root = [0u8; 32];
    Argon2::new(Algorithm::Argon2id, Version::V0x13, Params::new(65536, 3, 1, None).expect("valid params"))
        .hash_password_into(password.as_bytes(), &salt, &mut root)
        .map_err(|e| Error::internal(e.to_string()))?;
    let mut mac = <Hmac<Sha256> as Mac>::new_from_slice(&root).expect("any length works");
    mac.update(b"auth");
    Ok(hex(&mac.finalize().into_bytes()))
}

fn encrypt(key: &[u8; 32], nonce: [u8; 12], msg: &[u8], aad: &[u8]) -> Result<Vec<u8>> {
    Aes256Gcm::new(key.into())
        .encrypt(&Nonce::from(nonce), Payload { msg, aad })
        .map_err(|_| Error::internal("encryption failed".into()))
}

fn random<const N: usize>() -> [u8; N] {
    let mut b = [0u8; N];
    getrandom::fill(&mut b).expect("system randomness");
    b
}

fn seal(key: &[u8; 32], text: &str, aad: &str) -> Result<String> {
    let nonce: [u8; 12] = random();
    let mut out = nonce.to_vec();
    out.extend(encrypt(key, nonce, text.as_bytes(), aad.as_bytes())?);
    Ok(Base64::encode_string(&out))
}

/// Files are encrypted in pieces of 64 KiB, so that a video can start playing from the middle.
fn seal_file(key: &[u8; 32], from: &Path, to: &Path) -> Result<()> {
    let (mut from, mut to) = (File::open(from)?, File::create(to)?);
    let mut buf = Vec::with_capacity(FRAME);
    for i in 0u32.. {
        buf.clear();
        (&mut from).take(FRAME as u64).read_to_end(&mut buf)?;
        if buf.is_empty() {
            break;
        }
        let mut nonce = [0u8; 12];
        nonce[8..].copy_from_slice(&i.to_be_bytes());
        to.write_all(&encrypt(key, nonce, &buf, b"")?)?;
    }
    Ok(to.sync_data()?)
}

fn seal_thumb(key: &[u8; 32], from: &Path, to: &Path) -> Result<()> {
    let mut nonce = [0u8; 12];
    nonce[0] = 1;
    Ok(std::fs::write(to, encrypt(key, nonce, &std::fs::read(from)?, b"")?)?)
}

fn sealed_size(size: i64) -> i64 {
    size + (size + FRAME as i64 - 1) / FRAME as i64 * TAG as i64
}

fn uuid() -> String {
    let mut b: [u8; 16] = random();
    b[6] = b[6] & 0x0f | 0x40;
    b[8] = b[8] & 0x3f | 0x80;
    let h = hex(&b);
    format!("{}-{}-{}-{}-{}", &h[..8], &h[8..12], &h[12..16], &h[16..20], &h[20..])
}

pub fn key_from_hex(s: &str) -> Option<[u8; 32]> {
    if s.len() != 64 || !s.bytes().all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f')) {
        return None;
    }
    let mut key = [0u8; 32];
    for (i, b) in key.iter_mut().enumerate() {
        *b = u8::from_str_radix(&s[2 * i..2 * i + 2], 16).ok()?;
    }
    Some(key)
}

impl App {
    /// Encrypts notes from version 0.1. A device sends a key made just for this when it creates the account's key, and
    /// it is deleted here once everything is done. Until then devices get only what is already encrypted.
    /// Stopping at any point is safe, it continues after the next start.
    pub async fn seal_old_notes(self: &Arc<Self>) -> Result<()> {
        let _one_at_a_time = self.sealing.lock().await;
        while self.seal_one().await? {
            self.changed.send_replace(());
        }
        Ok(())
    }

    /// The newest note that is still readable. False when there is none.
    async fn seal_one(self: &Arc<Self>) -> Result<bool> {
        let next = self
            .run(|db| {
                let next = db
                    .query_row(
                        "SELECT m.n, m.id, m.body, u.id, u.old_key FROM user u JOIN message m ON m.user_id = u.id
                         WHERE u.old_key IS NOT NULL AND m.data IS NULL AND m.deleted_at IS NULL ORDER BY m.created_at DESC LIMIT 1",
                        [],
                        |r| Ok((r.get::<_, i64>(0)?, r.get::<_, String>(1)?, r.get::<_, String>(2)?, r.get::<_, i64>(3)?, r.get::<_, String>(4)?)),
                    )
                    .optional()?;
                let Some(next) = next else {
                    if db.execute("UPDATE user SET old_key = NULL WHERE old_key IS NOT NULL", [])? > 0 {
                        // The log still has the readable notes in it.
                        db.query_row("PRAGMA wal_checkpoint(TRUNCATE)", [], |_| Ok(()))?;
                    }
                    return Ok(None);
                };
                let files = db
                    .prepare(
                        "SELECT f.id, f.name, f.mime, f.size, f.width, f.height, f.duration, f.thumbhash, f.has_thumb
                         FROM message_file JOIN file f ON f.id = file_id WHERE message_n = ? ORDER BY position",
                    )?
                    .query_map([next.0], |r| {
                        Ok(json!({
                            "id": r.get::<_, String>(0)?, "name": r.get::<_, String>(1)?, "mime": r.get::<_, String>(2)?,
                            "size": r.get::<_, i64>(3)?, "width": r.get::<_, Option<i64>>(4)?, "height": r.get::<_, Option<i64>>(5)?,
                            "duration": r.get::<_, Option<f64>>(6)?, "thumbhash": r.get::<_, Option<String>>(7)?, "has_thumb": r.get::<_, bool>(8)?,
                        }))
                    })?
                    .collect::<rusqlite::Result<Vec<Value>>>()?;
                Ok(Some((next, files)))
            })
            .await?;
        let Some(((n, id, body, user, old_key), mut files)) = next else { return Ok(false) };
        let old_key = key_from_hex(&old_key).ok_or_else(|| Error::internal("invalid key for old notes".into()))?;

        // Encrypted files get a new id. The old ones stay until the note points at the new ones.
        let mut old_ids = vec![];
        for f in &mut files {
            let (old, new, key) = (f["id"].as_str().unwrap_or_default().to_string(), uuid(), random::<32>());
            let (size, thumb) = (sealed_size(f["size"].as_i64().unwrap_or(0)), f["has_thumb"] == true);
            f["id"] = json!(new);
            f["key"] = json!(hex(&key));
            let (to, app, from) = (new.clone(), self.clone(), old.clone());
            self.run(move |db| {
                Ok(db.execute("INSERT INTO file (id, user_id, name, mime, size, has_thumb) VALUES (?, ?, '', '', ?, ?)", params![new, user, size, thumb])?)
            })
            .await?;
            tokio::task::spawn_blocking(move || {
                if app.file(&from).exists() {
                    seal_file(&key, &app.file(&from), &app.file(&to))?;
                }
                if app.thumb(&from).exists() {
                    seal_thumb(&key, &app.thumb(&from), &app.thumb(&to))?;
                }
                Ok::<_, Error>(())
            })
            .await
            .map_err(|e| Error::internal(e.to_string()))??;
            old_ids.push(old);
        }
        let data = seal(&old_key, &json!({ "body": body, "files": files }).to_string(), &id)?;
        let new_ids: Vec<String> = files.iter().filter_map(|f| f["id"].as_str().map(str::to_string)).collect();
        let app = self.clone();
        self.run(move |db| {
            let tx = db.transaction()?;
            let seq = next_seq(&tx, user)?;
            // Someone may have deleted or edited it in the meantime. The new files are then thrown away in a day.
            if tx.execute(
                "UPDATE message SET data = ?, body = '', seq = ? WHERE n = ? AND data IS NULL AND deleted_at IS NULL",
                params![data, seq, n],
            )? == 1
            {
                for old in &old_ids {
                    tx.execute("DELETE FROM file WHERE id = ?", [old])?;
                }
                for (i, new) in new_ids.iter().enumerate() {
                    tx.execute("INSERT INTO message_file VALUES (?, ?, ?)", params![n, new, i as i64])?;
                }
                tx.commit()?;
                old_ids.iter().for_each(|f| unlink(&app, f));
            }
            Ok(())
        })
        .await?;
        Ok(true)
    }
}

/// Goes into every password's salt, so that the same name and password give another key on another server.
pub fn server_id(db: &rusqlite::Connection) -> Result<String> {
    Ok(db.query_row("SELECT id FROM server", [], |r| r.get(0))?)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::auth::random_hex;

    /// The same values are checked in web/tests/crypto.spec.ts and in the Android tests.
    #[test]
    fn formats_match_the_apps() {
        assert_eq!(
            auth_from_password("00112233445566778899aabbccddeeff", " Me", "password1").ok().unwrap(),
            "61800f824f13315c4e29f70d4d8bb3f5e8b64b1548162248eceabcbc162fdaab"
        );
        let dir = std::env::temp_dir().join(random_hex::<8>());
        std::fs::create_dir(&dir).unwrap();
        let (plain, sealed) = (dir.join("plain"), dir.join("sealed"));
        let data: Vec<u8> = (0..150_000u32).map(|i| (i % 251) as u8).collect();
        std::fs::write(&plain, &data).unwrap();
        seal_file(&[7; 32], &plain, &sealed).ok().unwrap();
        let out = std::fs::read(&sealed).unwrap();
        std::fs::remove_dir_all(&dir).unwrap();
        assert_eq!(out.len() as i64, sealed_size(150_000));
        assert_eq!(hex(&Sha256::digest(&out)), "c74b51dc2e9c9501456dd003770d8dab3b8945c4c5717e387ad673d4b1b2ae53");
    }
}
