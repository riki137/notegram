-- Every synced row carries `seq`, the account's change counter. A client asks for "seq > cursor".
CREATE TABLE user (
  id            INTEGER PRIMARY KEY,
  name          TEXT NOT NULL UNIQUE COLLATE NOCASE,
  password_hash TEXT NOT NULL,
  is_admin      INTEGER NOT NULL DEFAULT 0,
  last_seq      INTEGER NOT NULL DEFAULT 0
) STRICT;

CREATE TABLE session (
  id          INTEGER PRIMARY KEY,
  token_hash  TEXT NOT NULL UNIQUE,
  media_key   TEXT NOT NULL UNIQUE, -- read-only key for <img>/<video> URLs in native apps
  user_id     INTEGER NOT NULL REFERENCES user(id) ON DELETE CASCADE,
  device_name TEXT NOT NULL,
  created_at  INTEGER NOT NULL,
  last_seen   INTEGER NOT NULL
) STRICT;

-- Only the default thread is used today; messages already point at it, so more threads need no migration.
CREATE TABLE thread (
  id         INTEGER PRIMARY KEY,
  user_id    INTEGER NOT NULL REFERENCES user(id) ON DELETE CASCADE,
  title      TEXT,
  is_default INTEGER NOT NULL DEFAULT 0,
  seq        INTEGER NOT NULL DEFAULT 0
) STRICT;
CREATE UNIQUE INDEX thread_default ON thread(user_id) WHERE is_default = 1;

CREATE TABLE message (
  n          INTEGER PRIMARY KEY,
  id         TEXT NOT NULL UNIQUE, -- UUID chosen by the client, which makes retries safe
  user_id    INTEGER NOT NULL REFERENCES user(id) ON DELETE CASCADE,
  thread_id  INTEGER NOT NULL REFERENCES thread(id) ON DELETE CASCADE,
  body       TEXT NOT NULL DEFAULT '',
  search     TEXT NOT NULL DEFAULT '', -- body + file names or preview
  created_at INTEGER NOT NULL, -- server time in ms, strictly increasing per account
  edited_at  INTEGER,
  deleted_at INTEGER,
  seq        INTEGER NOT NULL,
  preview    TEXT -- JSON with url, title and description, when the body is only a link
) STRICT;
CREATE UNIQUE INDEX message_seq ON message(user_id, seq);
CREATE UNIQUE INDEX message_order ON message(user_id, created_at);

CREATE TABLE file (
  id         TEXT PRIMARY KEY,
  user_id    INTEGER NOT NULL REFERENCES user(id) ON DELETE CASCADE,
  name       TEXT NOT NULL,
  mime       TEXT NOT NULL,
  size       INTEGER NOT NULL,
  width      INTEGER,
  height     INTEGER,
  duration   REAL,
  thumbhash  TEXT,
  has_thumb  INTEGER NOT NULL DEFAULT 0
) STRICT;

CREATE TABLE message_file (
  message_n INTEGER NOT NULL REFERENCES message(n) ON DELETE CASCADE,
  file_id   TEXT NOT NULL UNIQUE REFERENCES file(id) ON DELETE CASCADE,
  position  INTEGER NOT NULL,
  PRIMARY KEY (message_n, position)
) STRICT;

CREATE VIRTUAL TABLE message_fts USING fts5(
  search, content='message', content_rowid='n', tokenize='unicode61 remove_diacritics 2', prefix='2 3'
);
CREATE TRIGGER message_ai AFTER INSERT ON message BEGIN
  INSERT INTO message_fts(rowid, search) VALUES (new.n, new.search);
END;
CREATE TRIGGER message_ad AFTER DELETE ON message BEGIN
  INSERT INTO message_fts(message_fts, rowid, search) VALUES ('delete', old.n, old.search);
END;
CREATE TRIGGER message_au AFTER UPDATE OF search ON message BEGIN
  INSERT INTO message_fts(message_fts, rowid, search) VALUES ('delete', old.n, old.search);
  INSERT INTO message_fts(rowid, search) VALUES (new.n, new.search);
END;
