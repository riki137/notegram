package io.github.riki137.notegram

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** This device's copy of everything. Rows hold the message as JSON next to the columns that are searched by. */
class Db(context: Context) : SQLiteOpenHelper(context, "notegram.db", null, 1) {
    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE message (id TEXT PRIMARY KEY, created_at INTEGER NOT NULL, seq INTEGER NOT NULL, deleted INTEGER NOT NULL, json TEXT NOT NULL) WITHOUT ROWID")
        db.execSQL("CREATE INDEX message_order ON message(created_at) WHERE deleted = 0")
        db.execSQL("CREATE TABLE outbox (n INTEGER PRIMARY KEY, json TEXT NOT NULL)")
        db.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY, value INTEGER NOT NULL) WITHOUT ROWID")
    }

    override fun onUpgrade(db: SQLiteDatabase, from: Int, to: Int) = Unit

    /** Never replaces a newer version. Tombstones are kept, so an old page can't revive them. */
    fun save(messages: List<Message>, vararg meta: Pair<String, Long>) = writableDatabase.transaction {
        val sql = compileStatement(
            """INSERT INTO message VALUES (?, ?, ?, ?, ?) ON CONFLICT(id) DO UPDATE SET
               created_at = excluded.created_at, seq = excluded.seq, deleted = excluded.deleted, json = excluded.json
               WHERE excluded.seq > seq""",
        )
        for (m in messages) {
            sql.bindString(1, m.id)
            sql.bindLong(2, m.created_at)
            sql.bindLong(3, m.seq)
            sql.bindLong(4, if (m.deleted) 1 else 0)
            sql.bindString(5, json.encodeToString(m))
            sql.executeInsert()
        }
        for ((key, value) in meta) execSQL("INSERT OR REPLACE INTO meta VALUES (?, ?)", arrayOf<Any>(key, value))
    }

    /** Oldest first. */
    fun before(time: Long, limit: Int): List<Message> = readableDatabase.rawQuery(
        "SELECT json FROM message WHERE deleted = 0 AND created_at < ? ORDER BY created_at DESC LIMIT ?",
        arrayOf("$time", "$limit"),
    ).use { c -> buildList { while (c.moveToNext()) add(json.decodeFromString<Message>(c.getString(0))) } }.asReversed()

    fun get(id: String): Message? = readableDatabase.rawQuery("SELECT json FROM message WHERE id = ?", arrayOf(id))
        .use { c -> if (c.moveToFirst()) json.decodeFromString<Message>(c.getString(0)) else null }

    /** Links that still have no title. */
    fun withoutPreview(): List<Message> = readableDatabase.rawQuery("""SELECT json FROM message WHERE deleted = 0 AND json LIKE '%"title":""%'""", null)
        .use { c -> buildList { while (c.moveToNext()) add(json.decodeFromString<Message>(c.getString(0))) } }

    // ponytail: reads all notes for every search. Keep an index if someone has enough of them to notice.
    /** Newest first, with this phone's unsent changes. */
    fun search(query: String, outbox: List<Op>): List<Message> {
        val matches = matcher(query)
        fun fits(m: Message) = matches((m.files.map { it.name } + m.body + m.preview?.title.orEmpty() + m.preview?.description.orEmpty()).joinToString("\n"))
        val ids = outbox.mapTo(HashSet()) { it.id }
        val changed = ArrayList<Message>()
        val found = readableDatabase.rawQuery("SELECT json FROM message WHERE deleted = 0", null).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val m = json.decodeFromString<Message>(c.getString(0))
                    if (m.id in ids) changed += m else if (fits(m)) add(m)
                }
            }
        }
        return (found + overlay(changed, outbox).filter(::fits)).sortedByDescending { it.created_at }
    }

    fun meta(key: String): Long? = readableDatabase.rawQuery("SELECT value FROM meta WHERE key = ?", arrayOf(key))
        .use { c -> if (c.moveToFirst()) c.getLong(0) else null }

    fun outbox(): List<Op> = readableDatabase.rawQuery("SELECT json FROM outbox ORDER BY n", null)
        .use { c -> buildList { while (c.moveToNext()) add(json.decodeFromString<Op>(c.getString(0))) } }

    fun put(op: Op) {
        val row = ContentValues().apply {
            put("n", op.n)
            put("json", json.encodeToString(op))
        }
        writableDatabase.insertWithOnConflict("outbox", null, row, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun remove(ops: List<Op>) = writableDatabase.transaction {
        for (op in ops) delete("outbox", "n = ?", arrayOf("${op.n}"))
    }

    fun clear(outboxToo: Boolean) = writableDatabase.transaction {
        delete("message", null, null)
        delete("meta", null, null)
        if (outboxToo) delete("outbox", null, null)
    }
}

private inline fun SQLiteDatabase.transaction(body: SQLiteDatabase.() -> Unit) {
    beginTransaction()
    try {
        body()
        setTransactionSuccessful()
    } finally {
        endTransaction()
    }
}
