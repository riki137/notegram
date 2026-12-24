-- Notes are encrypted on the devices. The server keeps what it needs for syncing: ids, times and sizes.
CREATE TABLE server (id TEXT NOT NULL) STRICT; -- public, part of the salt for stretching passwords
INSERT INTO server VALUES (lower(hex(randomblob(16))));

-- password_hash is now SHA-256 of what a device derives from the password. Hashes from 0.1 start with a $.
ALTER TABLE user ADD COLUMN key TEXT;     -- the account's key, encrypted with the password on a device
ALTER TABLE user ADD COLUMN old_key TEXT; -- only while notes from 0.1 are being encrypted, see seal.rs
DELETE FROM session;                      -- devices get their key by signing in

DROP TRIGGER message_ai;
DROP TRIGGER message_ad;
DROP TRIGGER message_au;
DROP TABLE message_fts;
ALTER TABLE message DROP COLUMN search;
-- The text and everything about the files, encrypted. NULL when deleted, or not encrypted yet.
-- message.body and the columns of file about its content are empty since then.
ALTER TABLE message ADD COLUMN data TEXT;
