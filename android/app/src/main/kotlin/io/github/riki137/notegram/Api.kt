package io.github.riki137.notegram

import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.util.concurrent.TimeUnit

/** The server refused. Anything else that goes wrong (IOException) means it couldn't be reached. */
class ApiException(val status: Int, message: String) : Exception(message)

@Serializable
data class Session(val url: String = "", val token: String = "", val key: String = "", val me: Me? = null) {
    val notes by lazy { Notes(key) }
}

class Api(private val prefs: SharedPreferences) {
    var session: Session = prefs.getString("session", null)?.let { json.decodeFromString<Session>(it) } ?: Session()
        set(value) {
            field = value
            prefs.edit().putString("session", json.encodeToString(value)).apply()
        }

    /** The token while signing in. Not stored, so that an interrupted sign-in leaves nothing behind. */
    @Volatile var trial = ""

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            // The token goes to our own server and nowhere else.
            val s = session
            val token = trial.ifEmpty { s.token }
            val ours = token.isNotEmpty() && chain.request().url.toString().startsWith("${s.url}/")
            chain.proceed(if (ours) chain.request().newBuilder().header("Authorization", "Bearer $token").build() else chain.request())
        }
        .addInterceptor(decrypt)
        .build()

    /** The server sends a heartbeat every 15 s. Longer silence means the connection is dead. */
    val streaming: OkHttpClient = http.newBuilder().readTimeout(25, TimeUnit.SECONDS).build()

    fun url(path: String) = session.url + path
    fun thumb(f: FileInfo) = url("/thumbs/${f.id}#${f.key}")
    fun file(f: FileInfo) = url("/files/${f.id}#${f.key},${f.size}")

    suspend inline fun <reified T> call(method: String, path: String, body: JsonObject? = null): T {
        val text = send(method, path, body?.let { json.encodeToString(it).toRequestBody(JSON) })
        return if (T::class == Unit::class) Unit as T else json.decodeFromString(text)
    }

    suspend fun send(method: String, path: String, body: RequestBody?): String {
        val b = body ?: if (method == "POST" || method == "PUT" || method == "PATCH") ByteArray(0).toRequestBody() else null
        return http.newCall(Request.Builder().url(url(path)).method(method, b).build()).run { it.checked().body.string() }
    }
}

val JSON = "application/json".toMediaType()

fun obj(vararg fields: Pair<String, Any?>) = JsonObject(
    fields.associate { (k, v) ->
        k to when (v) {
            is Boolean -> JsonPrimitive(v)
            is Number -> JsonPrimitive(v)
            is List<*> -> kotlinx.serialization.json.JsonArray(v.map { JsonPrimitive("$it") })
            else -> JsonPrimitive(v?.toString())
        }
    },
)

fun Response.checked(): Response {
    if (isSuccessful) return this
    val message = runCatching { json.parseToJsonElement(body.string()).jsonObject.getValue("error").jsonPrimitive.content }.getOrNull()
    throw ApiException(code, message ?: "The server answered with error $code")
}

/** Executes the call off the main thread, and hangs up when the coroutine is cancelled. */
suspend fun <T> Call.run(read: (Response) -> T): T = coroutineScope {
    val hangUp = launch(Dispatchers.Unconfined) {
        try {
            awaitCancellation()
        } finally {
            cancel()
        }
    }
    try {
        withContext(Dispatchers.IO) { execute().use(read) }
    } finally {
        hangUp.cancel()
    }
}

private val scheme = Regex("^https?://.*", RegexOption.IGNORE_CASE)
private val local = Regex("""^(\[.*]|\d+(\.\d+){3}|[^.:/]+|.*\.(local|lan|home|internal|localhost|home\.arpa))(:\d+)?$""", RegexOption.IGNORE_CASE)

/** Someone who types a bare address means https, except where a certificate is unlikely: on their own network. */
fun withScheme(address: String): String {
    val a = address.trim().trimEnd('/')
    return if (scheme.matches(a)) a else if (local.matches(a)) "http://$a" else "https://$a"
}
