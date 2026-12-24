package io.github.riki137.notegram

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import coil3.SingletonImageLoader
import io.github.riki137.notegram.ui.onlyLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.buffer
import okio.source
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.FutureTask
import kotlin.math.min
import kotlin.random.Random

private const val PAGE = 60
private const val MIN_CHUNK = 256L * 1024

/** After this long, a page that can't be reached is left as a plain link. */
private const val GIVE_UP = 7 * 24 * 3600_000L

/** Local data, the connection and the outbox. The same rules as web/src/lib/sync.ts. State changes on the main thread only. */
@SuppressLint("StaticFieldLeak") // the application context lives as long as the process
object Repo {
    private lateinit var context: Context
    lateinit var api: Api
        private set
    private lateinit var db: Db
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val disk = Dispatchers.IO.limitedParallelism(1)

    val me = MutableStateFlow<Me?>(null)
    val messages = MutableStateFlow<List<Message>>(emptyList())
    val outbox = MutableStateFlow<List<Op>>(emptyList())
    val online = MutableStateFlow(false)

    /** All of the history is on this phone. */
    val complete = MutableStateFlow(false)

    /** Fraction done, by file id, for uploads and for files being fetched to open. */
    val progress = MutableStateFlow<Map<String, Float>>(emptyMap())
    val signedOut = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    private var cursor = 0L
    private var atStart = false

    private class Loaded(val messages: List<Message>, val outbox: List<Op>, val cursor: Long, val complete: Boolean)

    private lateinit var loading: FutureTask<Loaded>

    /** Reads the latest messages on another thread while Android is still setting up the window. */
    fun begin(app: Context) {
        context = app
        loading = FutureTask {
            api = Api(app.getSharedPreferences("app", Context.MODE_PRIVATE))
            db = Db(app)
            // Files waiting since version 0.1 have no key yet. It has to stay the same for an upload to continue.
            val outbox = db.outbox().map { op ->
                if (op.files.all { it.key.isNotEmpty() }) op else op.copy(files = op.files.map(FileInfo::withKey)).also(db::put)
            }
            Loaded(db.before(Long.MAX_VALUE, PAGE), outbox, db.meta("cursor") ?: 0, db.meta("complete") == 1L)
        }
        Thread(loading, "load").apply { priority = Thread.MAX_PRIORITY }.start()
    }

    /** Waits for [begin], so the first frame already has messages in it. */
    fun ready() {
        if (me.value != null) return
        val l = loading.get()
        me.value = api.session.me ?: return
        messages.value = l.messages
        outbox.value = l.outbox
        cursor = l.cursor
        complete.value = l.complete
        atStart = l.messages.size < PAGE
    }

    /* ---------- Receiving ---------- */

    private val wake = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private suspend fun pause(ms: Long) = withTimeoutOrNull(ms) { wake.first() }
    private fun backoff(attempt: Int) = (min(30_000.0, 500.0 * (1L shl min(attempt, 10))) * Random.nextDouble(0.75, 1.25)).toLong()

    private var following: Job? = null
    private var network: Network? = null
    private val networks = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(n: Network) {
            scope.launch {
                if (network != null && network != n) connect()
                network = n
                wake.tryEmit(Unit)
            }
        }
    }

    val signedIn get() = me.value != null && api.session.run { key.isNotEmpty() && token.isNotEmpty() }

    /** The app came to the front. Never trusts a connection from before: the phone may have slept or moved. */
    fun start() {
        if (!signedIn) return
        network = null
        context.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(networks)
        connect()
        Lane.entries.forEach(::pump)
        wake.tryEmit(Unit)
    }

    fun stop() {
        following ?: return
        following?.cancel()
        following = null
        context.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networks)
        if (outbox.value.any { it.error == null }) SendWorker.schedule(context)
    }

    private fun connect() {
        if (!signedIn) return
        following?.cancel()
        following = scope.launch { follow() }
        val pool = api.http.connectionPool
        scope.launch(Dispatchers.IO) { pool.evictAll() }
    }

    private suspend fun follow() {
        var attempt = 0
        while (true) {
            try {
                if (cursor == 0L) firstLoad()
                val backfill = scope.launch { backfill() }
                try {
                    val request = Request.Builder().url(api.url("/api/events?since=$cursor")).build()
                    api.streaming.newCall(request).run { response ->
                        val source = response.checked().body.source()
                        while (true) {
                            val line = source.readUtf8Line() ?: break
                            if (!line.startsWith("data: ")) continue
                            val batch = json.decodeFromString<Batch>(line.substring(6))
                            // Stored before it is shown, in one transaction with the cursor.
                            val messages = open(batch.messages)
                            if (!batch.reset && messages.isNotEmpty()) db.save(messages, "cursor" to batch.cursor)
                            scope.launch { receive(batch, messages) }
                            attempt = 0
                        }
                    }
                } finally {
                    backfill.cancel()
                }
            } catch (e: ApiException) {
                if (expired(e)) return
            } catch (_: IOException) {
            }
            online.value = false
            pause(backoff(attempt++))
        }
    }

    private fun open(messages: List<WireMessage>) = api.session.notes.let { notes -> messages.map { it.open(notes) } }

    private suspend fun receive(batch: Batch, messages: List<Message>) {
        if (batch.reset) {
            // The server's database is older than ours (restored from a backup). Unsent changes are kept.
            cursor = 0
            this.messages.value = emptyList()
            complete.value = false
            atStart = false
            withContext(disk) { db.clear(outboxToo = false) }
            return
        }
        cursor = batch.cursor
        show(messages)
        addPreviews(messages)
        if (!online.value) {
            online.value = true
            wake.tryEmit(Unit) // the outbox may be waiting for the server to come back
        }
    }

    private fun show(incoming: List<Message>) {
        if (incoming.isEmpty()) return
        val oldest = if (atStart) Long.MIN_VALUE else messages.value.firstOrNull()?.created_at ?: Long.MIN_VALUE
        messages.value = merge(messages.value, incoming, oldest)
    }

    /** A new device shows the latest messages at once. Everything older follows in [backfill]. */
    private suspend fun firstLoad() {
        val page = api.call<Page>("GET", "/api/messages")
        val messages = withContext(Dispatchers.Default) { open(page.messages) }
        withContext(disk) {
            db.save(
                messages,
                "cursor" to page.cursor,
                "complete" to if (page.more) 0 else 1,
                "oldest" to (page.messages.lastOrNull()?.created_at ?: 0),
            )
        }
        show(messages)
        complete.value = !page.more
        atStart = complete.value
        cursor = page.cursor
    }

    private val tried = HashSet<Pair<String, Long>>()
    private val previews = Mutex()

    /**
     * The sender only marks a single link. The first device that can open pages adds the title, for all the others too.
     * An unreachable page is tried again when the app is started the next time.
     */
    private fun addPreviews(messages: List<Message>) {
        for (m in messages) {
            val url = onlyLink(m.body)
            if (url == null || m.preview == null || m.preview.title.isNotEmpty() || !tried.add(m.id to m.seq)) continue
            scope.launch {
                try {
                    previews.withLock { addPreview(m, url) }
                } catch (_: IOException) {
                } catch (_: ApiException) {
                } catch (_: IllegalArgumentException) { // not a valid address
                }
            }
        }
    }

    private suspend fun addPreview(m: Message, url: String) {
        val notes = api.session.notes
        val preview = try {
            fetchPreview(url)
        } catch (e: IOException) {
            if (System.currentTimeMillis() - (m.edited_at ?: m.created_at) < GIVE_UP) throw e
            null
        }
        // The server ignores it if the note has changed in the meantime. The result arrives through the stream.
        api.call<WireMessage>("PATCH", "/api/messages/${m.id}", obj("data" to notes.seal(m.id, Content(m.body, m.files, preview)), "seq" to m.seq))
    }

    /** Links that arrived with the history, or whose page couldn't be reached the last time. */
    private var checkedOld = false
    private suspend fun addOldPreviews() {
        if (checkedOld || !complete.value) return
        checkedOld = true
        addPreviews(withContext(disk) { db.withoutPreview() })
    }

    private suspend fun backfill() {
        try {
            var before = withContext(disk) { db.meta("oldest") } ?: return
            while (!complete.value) {
                val page = api.call<Page>("GET", "/api/messages?before=$before")
                before = page.messages.lastOrNull()?.created_at ?: before
                withContext(disk) { db.save(open(page.messages), "oldest" to before, "complete" to if (page.more) 0 else 1) }
                atStart = false // more to scroll to
                complete.value = !page.more
            }
            addOldPreviews()
        } catch (_: IOException) {
        } catch (e: ApiException) {
            expired(e)
        } // the next connection continues from `oldest`
    }

    private val older = Mutex()

    /** False when there is nothing older on this device. */
    suspend fun loadOlder(): Boolean = older.withLock {
        val oldest = messages.value.firstOrNull()
        if (oldest == null || atStart) return false
        val page = withContext(disk) { db.before(oldest.created_at, PAGE) }
        if (messages.value.firstOrNull() !== oldest) return true
        messages.value = page + messages.value
        if (page.size < PAGE) atStart = true
        page.isNotEmpty()
    }

    suspend fun search(q: String): List<Message> {
        val mine = outbox.value
        return withContext(Dispatchers.IO) { db.search(q, mine) }
    }

    private fun expired(e: ApiException): Boolean {
        if (e.status != 401) return false
        // Local data stays until someone signs in, so unsent messages survive an expired session.
        online.value = false
        signedOut.tryEmit(Unit)
        return true
    }

    suspend fun signedIn(session: Session) {
        val before = me.value
        // Another account must never see, or send, what the previous one left on this device.
        if (before != null && before.id != session.me!!.id) forget()
        api.session = session
        me.value = session.me
        start()
    }

    private suspend fun signOut() {
        runCatching { api.call<Unit>("POST", "/api/logout") }.onFailure { if (it is CancellationException) throw it }
        forget()
        api.session = Session(url = api.session.url)
    }

    /** Outlives the screen it is called from. */
    fun leave() = scope.launch { signOut() }

    private suspend fun forget() {
        stop()
        sending.values.forEach { it.cancel() }
        me.value = null
        messages.value = emptyList()
        outbox.value = emptyList()
        progress.value = emptyMap()
        cursor = 0
        complete.value = false
        atStart = false
        checkedOld = false
        withContext(disk) {
            db.clear(outboxToo = true)
            File(context.filesDir, "outbox").deleteRecursively()
            File(context.cacheDir, "opened").deleteRecursively()
            SingletonImageLoader.get(context).run { memoryCache?.clear(); diskCache?.clear() }
        }
    }

    /* ---------- Sending ---------- */

    /** Files wait here until they are on the server. */
    fun original(id: String) = File(context.filesDir, "outbox/$id").apply { parentFile?.mkdirs() }
    fun thumbnail(id: String) = File(context.filesDir, "outbox/$id.thumb")

    /** Files left behind when Android ended the app while they were being added. */
    fun tidy(keep: List<String>) {
        val known = keep.toSet() + outbox.value.flatMap { op -> op.files.map { it.id } }
        val yesterday = System.currentTimeMillis() - 24 * 3600_000
        scope.launch(disk) {
            File(context.filesDir, "outbox").listFiles()?.forEach {
                if (it.name.removeSuffix(".thumb") !in known && it.lastModified() < yesterday) it.delete()
            }
        }
    }

    private var last = 0L
    private val running = HashSet<Lane>()
    private val sending = HashMap<String, Job>()

    private fun enqueue(kind: Kind, id: String, body: String, files: List<FileInfo>, lane: Lane) {
        val now = System.currentTimeMillis()
        last = maxOf(last + 1, now * 1000)
        val op = Op(last, kind, id, body, files, lane, now)
        outbox.update { it + op }
        scope.launch(disk) { db.put(op) }
        pump(lane)
    }

    private fun dequeue(ops: List<Op>) {
        val gone = ops.mapTo(HashSet()) { it.n }
        val files = ops.flatMap { it.files }
        outbox.update { all -> all.filter { it.n !in gone } }
        progress.update { it - files.mapTo(HashSet()) { f -> f.id } }
        scope.launch(disk) {
            db.remove(ops)
            for (f in files) {
                original(f.id).delete()
                thumbnail(f.id).delete()
            }
        }
    }

    fun send(body: String, files: List<FileInfo> = emptyList()) {
        if (body.isEmpty() && files.isEmpty()) return
        enqueue(Kind.Create, UUID.randomUUID().toString(), body, files, if (files.isEmpty()) Lane.Text else Lane.Upload)
    }

    fun edit(id: String, body: String) {
        // A change to a message that is still being sent has to wait for it, in the same lane.
        enqueue(Kind.Edit, id, body, emptyList(), outbox.value.find { it.id == id }?.lane ?: Lane.Text)
    }

    fun delete(id: String) {
        sending[id]?.cancel()
        dequeue(outbox.value.filter { it.id == id })
        // Sent even if the message never left this device: the request may already have been on its way.
        enqueue(Kind.Delete, id, "", emptyList(), Lane.Text)
    }

    fun retry(id: String) {
        outbox.update { all -> all.map { if (it.id == id) it.copy(error = null) else it } }
        val ops = outbox.value.filter { it.id == id }
        scope.launch(disk) { ops.forEach(db::put) }
        Lane.entries.forEach(::pump)
    }

    private fun next(lane: Lane): Op? {
        val stuck = outbox.value.filter { it.error != null }.mapTo(HashSet()) { it.id }
        return outbox.value.find { it.lane == lane && it.id !in stuck }
    }

    private fun pump(lane: Lane) {
        if (!signedIn || !running.add(lane)) return
        scope.launch {
            try {
                var attempt = 0
                while (me.value != null) {
                    val op = next(lane) ?: return@launch
                    var failure: Exception? = null
                    val job = launch {
                        try {
                            deliver(op)
                        } catch (e: IOException) {
                            failure = e
                        } catch (e: ApiException) {
                            failure = e
                        }
                    }
                    sending[op.id] = job
                    job.join()
                    sending.remove(op.id)
                    val e = failure
                    when {
                        job.isCancelled -> {} // deleted while sending
                        e == null -> {
                            dequeue(listOf(op))
                            attempt = 0
                        }
                        e is ApiException && expired(e) -> return@launch
                        // Anything but a clear refusal by the server is worth repeating. Repeats are harmless.
                        e !is ApiException || e.status !in listOf(400, 403, 404, 410, 413, 507) -> pause(backoff(attempt++))
                        op.kind != Kind.Create -> dequeue(listOf(op))
                        else -> {
                            val failed = op.copy(error = e.message)
                            outbox.update { all -> all.map { if (it.n == op.n) failed else it } }
                            withContext(disk) { db.put(failed) }
                        }
                    }
                }
            } finally {
                running.remove(lane)
            }
        }
    }

    private suspend fun deliver(op: Op) {
        val path = "/api/messages/${op.id}"
        if (op.kind == Kind.Delete) {
            api.call<Unit>("DELETE", path)
            // The tombstone arrives through the stream. Hide the message now, so it can't flash up in between.
            messages.update { all -> all.filter { it.id != op.id } }
            return
        }
        val files = if (op.kind == Kind.Edit) {
            // The files are encrypted together with the text, so they have to be sent again.
            val m = messages.value.find { it.id == op.id } ?: withContext(disk) { db.get(op.id) }
            m?.files ?: throw ApiException(404, "This note no longer exists.")
        } else op.files
        if (files.any { it.key.isEmpty() }) throw IOException("the server is still encrypting this note from version 0.1")
        if (op.kind == Kind.Create) for (f in files) upload(f)
        // The file is up. Notes written before it go first, so they stay above it, unless they are stuck.
        if (op.lane == Lane.Upload) {
            withTimeoutOrNull(10_000) { outbox.first { all -> all.none { it.lane == Lane.Text && it.n < op.n && it.error == null } } }
        }
        val notes = api.session.notes
        val preview = if (files.isEmpty() && onlyLink(op.body) != null) Preview() else null
        val data = notes.seal(op.id, Content(op.body, files, preview))
        val saved = if (op.kind == Kind.Edit) {
            api.call<WireMessage>("PATCH", path, obj("data" to data))
        } else {
            api.call<WireMessage>("PUT", path, obj("data" to data, "files" to files.map { it.id }))
        }.open(notes)
        // Shown before the operation leaves the outbox, so the bubble never disappears for a frame.
        show(listOf(saved))
        withContext(disk) { db.save(listOf(saved)) }
    }

    private var chunk = 8L * 1024 * 1024

    /** Uploads what the server doesn't have yet. Calling it again after any failure resumes. */
    private suspend fun upload(f: FileInfo) {
        val file = original(f.id)
        if (!file.exists()) throw ApiException(410, "This file is no longer on the phone. Please add it again.")
        val size = sealedSize(f.size)
        var received = api.call<Received>("POST", "/api/files", obj("id" to f.id, "size" to size)).received
        while (received < size) {
            // The same bytes come out every time, so it can start again at the beginning of a frame.
            val first = received / SEALED_FRAME
            val start = first * SEALED_FRAME
            val part = Part(f, file, first, min(chunk / SEALED_FRAME * SEALED_FRAME, size - start)) { sent -> report(f.id, (start + sent).toFloat() / size) }
            try {
                received = json.decodeFromString<Received>(api.send("PATCH", "/api/files/${f.id}?offset=$start", part)).received
            } catch (e: ApiException) {
                // A proxy in front of the server allows only smaller requests.
                if (e.status == 413 && chunk > MIN_CHUNK) chunk /= 2 else throw e
            }
        }
        val thumb = thumbnail(f.id)
        if (thumb.exists()) api.send("PUT", "/api/files/${f.id}/thumb", sealFrame(f.key, 1, 0, thumb.readBytes()).toRequestBody(BINARY))
    }

    /** At most a hundred updates per file, so a fast upload doesn't keep the screen busy. */
    fun report(id: String, part: Float?) = progress.update {
        val old = it[id]
        when {
            part == null -> it - id
            old == null || part - old > 0.01f || part >= 1f || part < old -> it + (id to part)
            else -> it
        }
    }

    /** For [SendWorker]: sends what is left after the app was closed. */
    suspend fun drain() {
        ready()
        if (!signedIn) return
        Lane.entries.forEach(::pump)
        outbox.first { all -> all.none { it.error == null } }
    }
}

private val BINARY = "application/octet-stream".toMediaType()

/** [length] encrypted bytes, beginning with the frame [first]. */
private class Part(val info: FileInfo, val file: File, val first: Long, val length: Long, val progress: (Long) -> Unit) : RequestBody() {
    override fun contentType() = BINARY
    override fun contentLength() = length
    override fun writeTo(sink: BufferedSink) {
        file.source().buffer().use { source ->
            source.skip(first * FRAME)
            var sent = 0L
            var frame = first
            while (sent < length) {
                val sealed = sealFrame(info.key, 0, frame++, source.readByteArray(min(FRAME.toLong(), length - sent - 16)))
                sink.write(sealed)
                sent += sealed.size
                progress(sent)
            }
        }
    }
}

/** Finishes sending when the app is closed right after writing something. Not background sync: it runs once and only if needed. */
class SendWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.Main) {
        Repo.drain()
        Result.success()
    }

    companion object {
        fun schedule(context: Context) {
            val connected = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            val work = OneTimeWorkRequestBuilder<SendWorker>().setConstraints(connected).build()
            WorkManager.getInstance(context).enqueueUniqueWork("send", ExistingWorkPolicy.KEEP, work)
        }
    }
}
