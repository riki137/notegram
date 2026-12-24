package io.github.riki137.notegram

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The same shapes as web/src/lib/types.ts. */
@Serializable
data class FileInfo(
    val id: String,
    val name: String,
    val mime: String,
    val size: Long,
    val width: Int? = null,
    val height: Int? = null,
    val duration: Double? = null,
    val thumbhash: String? = null,
    val has_thumb: Boolean = false,
) {
    val isVideo get() = mime.startsWith("video/")
    val isVisual get() = (width ?: 0) > 0 && (height ?: 0) > 0 && (isVideo || mime.startsWith("image/"))
}

@Serializable
data class Message(
    val id: String,
    val body: String,
    val created_at: Long,
    val edited_at: Long? = null,
    val deleted: Boolean = false,
    /** The account's change number, or 0 while the message only exists on this device. */
    val seq: Long = 0,
    val files: List<FileInfo> = emptyList(),
    /** Only when the body is a single link. The server adds it a moment after the message is saved. */
    val preview: Preview? = null,
)

@Serializable data class Preview(val url: String, val title: String, val description: String)

/** A change waiting to reach the server. */
@Serializable
data class Op(
    val n: Long,
    val kind: Kind,
    val id: String,
    val body: String = "",
    val files: List<FileInfo> = emptyList(),
    /** Text never waits behind a large upload: each lane is sent in order, independently. */
    val lane: Lane,
    val created_at: Long,
    /** Set when the server refused it for good. The user decides what happens next. */
    val error: String? = null,
)

@Serializable enum class Kind { Create, Edit, Delete }

@Serializable enum class Lane { Text, Upload }

@Serializable data class Me(val id: Long, val name: String, val is_admin: Boolean = false)

@Serializable data class Login(val user: Me, val token: String, val media_key: String)

@Serializable data class Page(val messages: List<Message>, val cursor: Long = 0, val more: Boolean = false)

@Serializable data class Batch(val messages: List<Message>, val cursor: Long, val reset: Boolean = false)

@Serializable data class Received(val received: Long)

@Serializable data class Status(val app: String = "", val needs_setup: Boolean = false)

@Serializable data class Device(val id: Long, val device: String, val last_seen: Long, val current: Boolean)

val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/** Server state with this device's unsent changes on top, so the UI never waits for the network. */
fun overlay(messages: List<Message>, outbox: List<Op>): List<Message> {
    if (outbox.isEmpty()) return messages
    val ops = outbox.groupBy { it.id }
    val known = messages.mapTo(HashSet()) { it.id }
    val stored = messages.mapNotNull { m ->
        val mine = ops[m.id] ?: return@mapNotNull m
        if (mine.any { it.kind == Kind.Delete }) return@mapNotNull null
        mine.lastOrNull { it.kind == Kind.Edit }?.let { m.copy(body = it.body, edited_at = it.created_at, preview = null) } ?: m
    }
    val waiting = outbox.filter { it.kind == Kind.Create && it.id !in known }.map { op ->
        Message(op.id, ops.getValue(op.id).last { it.kind != Kind.Delete }.body, op.created_at, files = op.files)
    }
    return stored + waiting
}

/** Applies changes from the server to the window of messages in memory, which starts at `oldest`. */
fun merge(have: List<Message>, incoming: List<Message>, oldest: Long): List<Message> {
    val byId = have.associateByTo(LinkedHashMap()) { it.id }
    for (m in incoming) {
        val old = byId[m.id]
        when {
            old != null && old.seq >= m.seq -> {}
            m.deleted -> byId.remove(m.id)
            old != null || m.created_at > oldest -> byId[m.id] = m
            // Older than the window: it is in the database and shows up when scrolled to.
        }
    }
    return byId.values.sortedBy { it.created_at }
}
