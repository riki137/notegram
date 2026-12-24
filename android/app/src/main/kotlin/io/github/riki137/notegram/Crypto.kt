package io.github.riki137.notegram

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.buffer
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.io.IOException
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.min

/* End-to-end encryption, in the same formats as web/src/lib/crypto.ts, which explains them. */

const val FRAME = 64 * 1024
const val SEALED_FRAME = FRAME + 16

private fun random(n: Int) = ByteArray(n).also(SecureRandom()::nextBytes)
fun newKey() = random(32).toHexString()

private fun sub(key: ByteArray, use: String) = Mac.getInstance("HmacSHA256").run {
    init(SecretKeySpec(key, "HmacSHA256"))
    doFinal(use.toByteArray())
}

private fun aes(mode: Int, key: ByteArray, nonce: ByteArray, about: String = "") = Cipher.getInstance("AES/GCM/NoPadding").apply {
    init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
    if (about.isNotEmpty()) updateAAD(about.toByteArray())
}

private fun seal(key: ByteArray, text: ByteArray, about: String): String {
    val nonce = random(12)
    return Base64.getEncoder().encodeToString(nonce + aes(Cipher.ENCRYPT_MODE, key, nonce, about).doFinal(text))
}

/** Null when it was encrypted with another key, or changed. */
private fun unseal(key: ByteArray, sealed: String, about: String): ByteArray? = try {
    val b = Base64.getDecoder().decode(sealed)
    aes(Cipher.DECRYPT_MODE, key, b.copyOf(12), about).doFinal(b, 12, b.size - 12)
} catch (_: GeneralSecurityException) {
    null
} catch (_: IllegalArgumentException) {
    null
}

/* ---------- Password ---------- */

class PasswordKeys(val auth: String, val wrap: ByteArray)

private suspend fun argon2(password: String, salt: ByteArray, memory: Int, passes: Int) = withContext(Dispatchers.Default) {
    val settings = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id).withVersion(Argon2Parameters.ARGON2_VERSION_13)
        .withSalt(salt).withMemoryAsKB(memory).withIterations(passes).withParallelism(1).build()
    ByteArray(32).also { Argon2BytesGenerator().run { init(settings); generateBytes(password.toByteArray(), it) } }
}

suspend fun fromPassword(server: String, name: String, password: String): PasswordKeys {
    val same = name.trim().map { if (it in 'A'..'Z') it + 32 else it }.joinToString("")
    val salt = MessageDigest.getInstance("SHA-256").digest("notegram\n$server\n$same".toByteArray())
    val root = argon2(Normalizer.normalize(password, Normalizer.Form.NFC), salt, 65536, 3)
    return PasswordKeys(sub(root, "auth").toHexString(), sub(root, "wrap"))
}

/** The hash that version 0.1 stored. */
suspend fun legacyHash(password: String, salt: String) = argon2(password, salt.hexToByteArray(), 7168, 5).toHexString()

fun wrapKey(wrap: ByteArray, key: String) = seal(wrap, key.hexToByteArray(), "key")
fun unwrapKey(wrap: ByteArray, wrapped: String) = unseal(wrap, wrapped, "key")?.toHexString()
fun oldNotesKey(key: String) = sub(key.hexToByteArray(), "old notes").toHexString()

/* ---------- Notes ---------- */

class Notes(key: String) {
    private val key = sub(key.hexToByteArray(), "notes")
    private val old = sub(key.hexToByteArray(), "old notes")

    fun seal(id: String, content: Content) = seal(key, json.encodeToString(content).toByteArray(), id)
    fun open(id: String, data: String): Content? =
        (unseal(key, data, id) ?: unseal(old, data, id))?.let { runCatching { json.decodeFromString<Content>(it.decodeToString()) }.getOrNull() }
}

/* ---------- Files ---------- */

fun sealedSize(size: Long) = size + (size + FRAME - 1) / FRAME * 16

private fun nonce(kind: Int, frame: Long): ByteArray =
    ByteBuffer.allocate(12).put(0, kind.toByte()).putInt(8, Math.toIntExact(frame)).array()

fun sealFrame(key: String, kind: Int, frame: Long, data: ByteArray): ByteArray =
    aes(Cipher.ENCRYPT_MODE, key.hexToByteArray(), nonce(kind, frame)).doFinal(data)

fun openFrame(key: String, kind: Int, frame: Long, data: ByteArray): ByteArray = try {
    aes(Cipher.DECRYPT_MODE, key.hexToByteArray(), nonce(kind, frame)).doFinal(data)
} catch (e: GeneralSecurityException) {
    throw IOException("The file is damaged", e)
}

/** The part of a file from [at] to [end], where [sealed] begins with the frame that contains [at]. Fails if anything was changed or is missing. */
class OpenedFile(private val sealed: BufferedSource, private val key: String, private val size: Long, private var at: Long, private val end: Long) : Source {
    private val opened = Buffer()

    override fun read(sink: Buffer, byteCount: Long): Long {
        if (opened.exhausted()) {
            if (at >= end) return -1
            val frame = at / FRAME
            val start = frame * FRAME
            val length = min(FRAME.toLong(), size - start)
            val plain = openFrame(key, 0, frame, sealed.readByteArray(length + 16))
            val stop = min(length, end - start)
            opened.write(plain, (at - start).toInt(), (start + stop - at).toInt())
            at = start + stop
        }
        return opened.read(sink, byteCount)
    }

    override fun timeout() = sealed.timeout()
    override fun close() = sealed.close()
}

private val range = Regex("""bytes=(\d+)-(\d*)""")

/**
 * Pictures, players and downloads all go through here. Their addresses end with #key for a thumbnail and #key,size for
 * a file. That part of an address is never sent.
 */
val decrypt = Interceptor { chain ->
    val request = chain.request()
    val fragment = request.url.fragment ?: return@Interceptor chain.proceed(request)
    val key = fragment.substringBefore(',')
    if (key.length != 64) throw IOException("This file has no key yet")
    val size = fragment.substringAfter(',', "").toLongOrNull()
    if (size == null) {
        val response = chain.proceed(request)
        if (!response.isSuccessful) return@Interceptor response
        val plain = openFrame(key, 1, 0, response.body.bytes())
        return@Interceptor response.newBuilder().removeHeader("Content-Length").body(plain.toResponseBody()).build()
    }
    val asked = request.header("Range")?.let(range::matchEntire)
    val from = asked?.run { groupValues[1].toLong() } ?: 0
    val end = asked?.run { groupValues[2].toLongOrNull()?.let { min(it + 1, size) } } ?: size
    if (asked != null && from >= end) {
        return@Interceptor Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(416).message("Range Not Satisfiable")
            .header("Content-Range", "bytes */$size").body(ByteArray(0).toResponseBody()).build()
    }
    val sealed = if (asked == null) request else {
        val last = min((end + FRAME - 1) / FRAME * SEALED_FRAME, sealedSize(size)) - 1
        request.newBuilder().header("Range", "bytes=${from / FRAME * SEALED_FRAME}-$last").build()
    }
    val response = chain.proceed(sealed)
    if (!response.isSuccessful) return@Interceptor response
    val body = OpenedFile(response.body.source(), key, size, from, end).buffer().asResponseBody("application/octet-stream".toMediaType(), end - from)
    response.newBuilder().header("Content-Length", "${end - from}").body(body)
        .apply { if (asked != null) header("Content-Range", "bytes $from-${end - 1}/$size") }.build()
}
