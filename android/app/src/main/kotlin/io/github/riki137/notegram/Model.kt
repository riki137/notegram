package io.github.riki137.notegram

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.text.Normalizer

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
    /** Decrypts the file and its thumbnail. Empty for files that were added in version 0.1. */
    val key: String = "",
) {
    fun withKey() = if (key.isEmpty()) copy(key = newKey()) else this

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
    /** Only when the body is a single link. The title is empty until a device that can open pages adds it. */
    val preview: Preview? = null,
)

@Serializable data class Preview(val title: String = "", val description: String = "")

/** What is encrypted in [WireMessage.data]. */
@Serializable data class Content(val body: String = "", val files: List<FileInfo> = emptyList(), val preview: Preview? = null)

/** A message as the server has it. */
@Serializable
data class WireMessage(
    val id: String,
    val data: String? = null,
    val created_at: Long,
    val edited_at: Long? = null,
    val deleted: Boolean = false,
    val seq: Long = 0,
) {
    fun open(notes: Notes): Message {
        val content = if (data == null) Content() else notes.open(id, data) ?: Content("This note can't be decrypted.")
        return Message(id, content.body, created_at, edited_at, deleted, seq, content.files, content.preview)
    }
}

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

@Serializable data class Login(
    val user: Me? = null,
    /** Encrypted. Null until the first device creates it. */
    val key: String? = null,
    val token: String = "",
    /** The account still has its password from version 0.1. This is the salt. */
    val legacy: String? = null,
)

@Serializable data class PairCode(val code: String)

@Serializable data class Page(val messages: List<WireMessage>, val cursor: Long = 0, val more: Boolean = false)

@Serializable data class Batch(val messages: List<WireMessage>, val cursor: Long, val reset: Boolean = false)

@Serializable data class Received(val received: Long)

@Serializable data class Status(val app: String = "", val id: String? = null, val needs_setup: Boolean = false)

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

private val marks = Regex("\\p{M}+")
val word = Regex("[\\p{L}\\p{N}\\p{M}]+")
fun fold(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD).replace(marks, "").lowercase()
fun words(s: String) = word.findAll(s).map { fold(it.value) }.filter { it.isNotEmpty() }.toList()

/** Every word has to be the beginning of some word in the text, without accents: "zlt ko" finds "Žltý kôň". */
fun matcher(query: String): (String) -> Boolean {
    val wanted = words(query)
    return { text -> words(text).let { all -> wanted.isNotEmpty() && wanted.all { q -> all.any { it.startsWith(q) } } } }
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
