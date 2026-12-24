package io.github.riki137.notegram

import android.text.Html
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/** YouTube has the description more than 800 kB into the page. */
private const val LIMIT = 1024L * 1024

/** Not the client for our own server: this one goes anywhere and has no token. */
private val web by lazy {
    OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        // Runs for every redirect too, before anything is sent. A page must not make the phone open something in the
        // home network by itself.
        .addNetworkInterceptor { chain ->
            if (!isPublic(chain.connection()!!.route().socketAddress.address)) throw IOException("private address")
            chain.proceed(chain.request())
        }
        .build()
}

/** Null when the page has no title. Throws IOException when it can't be reached now. The same rules as desktop/src/preview.rs. */
suspend fun fetchPreview(url: String): Preview? {
    val request = Request.Builder().url(url)
        .header("Accept", "text/html")
        .header("User-Agent", "Mozilla/5.0 (compatible; Notegram link preview)")
        .build()
    return web.newCall(request).run { page ->
        if (page.code == 429 || page.code >= 500) throw IOException("error ${page.code}")
        val type = page.body.contentType()
        if (!page.isSuccessful || type?.subtype !in listOf("html", "xhtml+xml")) return@run null
        val source = page.body.source()
        val html = Buffer()
        do {
            val end = source.read(html, 16 * 1024) == -1L
        } while (!end && html.size < LIMIT)
        // ponytail: UTF-8 only. Use the charset of the page if older encodings turn out to matter.
        readHead(html.readUtf8()) { Html.fromHtml(it.replace("<", "&lt;"), Html.FROM_HTML_MODE_LEGACY).toString() }
    }
}

fun isPublic(ip: InetAddress): Boolean {
    val b = ip.address.map { it.toInt() and 0xff }
    if (ip is Inet4Address) {
        return !(ip.isSiteLocalAddress || ip.isLoopbackAddress || ip.isLinkLocalAddress || b[0] == 0 || b[0] >= 224 ||
            (b[0] == 100 && b[1] and 0xc0 == 64) || // carrier NAT, Tailscale
            (b[0] == 192 && b[1] == 0 && b[2] == 0) || (b[0] == 198 && b[1] and 0xfe == 18))
    }
    // Only global unicast, without the ranges that wrap an IPv4 address (Teredo, 6to4).
    return b[0] and 0xe0 == 0x20 && !(b[0] == 0x20 && b[1] == 2) && !(b[0] == 0x20 && b[1] == 1 && b[2] == 0 && b[3] == 0)
}

/** Comments and scripts are matched so that what is in them is skipped. */
private val markup = Regex(
    """<!--.*?-->|<(script|style|title)\b[^>]*>(.*?)</\1|<meta\b((?:[^>"']++|"[^"]*"|'[^']*')*+)|<body\b""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)
private val attribute = Regex("""([^\s=/]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|(\S+))""")

/** [decode] turns &amp; into &. */
fun readHead(html: String, decode: (String) -> String): Preview? {
    fun clean(s: String, limit: Int) = decode(s).split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        .let { if (it.length > limit) it.take(limit).trimEnd() + "…" else it }
    val found = HashMap<String, String>()
    for (m in markup.findAll(html)) {
        if (m.value.startsWith("<body", ignoreCase = true)) break
        if (m.groupValues[1].equals("title", ignoreCase = true)) found.putIfAbsent("title", clean(m.groupValues[2], 200))
        val meta = attribute.findAll(m.groupValues[3]).associate { a -> a.groupValues[1].lowercase() to a.groupValues.drop(2).joinToString("") }
        val key = (meta["property"] ?: meta["name"])?.lowercase()
        if (key == "og:title" || key == "og:description" || key == "description") {
            clean(meta["content"].orEmpty(), if (key == "og:title") 200 else 400).let { if (it.isNotEmpty()) found.putIfAbsent(key, it) }
        }
    }
    val title = found["og:title"] ?: found["title"].orEmpty()
    val description = (found["og:description"] ?: found["description"]).orEmpty().takeIf { it != title }.orEmpty()
    return Preview(title, description).takeIf { title.isNotEmpty() && '\ufffd' !in title + description }
}
