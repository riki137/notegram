package io.github.riki137.notegram

import io.github.riki137.notegram.ui.isBigEmoji
import io.github.riki137.notegram.ui.matches
import io.github.riki137.notegram.ui.onlyLink
import io.github.riki137.notegram.ui.snippet
import io.github.riki137.notegram.ui.trimLink
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.security.MessageDigest
import java.util.Base64

class LogicTest {
    private fun message(id: String, seq: Long, body: String = id, deleted: Boolean = false, at: Long = seq) =
        Message(id, body, at, deleted = deleted, seq = seq)

    private fun op(n: Long, kind: Kind, id: String, body: String = "") = Op(n, kind, id, body, lane = Lane.Text, created_at = 100 + n)

    @Test
    fun mergeKeepsTheNewestVersion() {
        val have = listOf(message("a", 1), message("b", 2))
        assertEquals(have, merge(have, listOf(message("a", 1, "stale")), 0))
        assertEquals("new", merge(have, listOf(message("a", 3, "new", at = 1)), 0).first().body)
        assertEquals(listOf("b"), merge(have, listOf(message("a", 3, deleted = true)), 0).map { it.id })
        // Not in the window: only a message newer than its start is added.
        assertEquals(listOf("a", "b"), merge(have, listOf(message("old", 9, at = 0)), 1).map { it.id })
        assertEquals(listOf("a", "b", "c"), merge(have, listOf(message("c", 3)), 1).map { it.id })
    }

    @Test
    fun overlayShowsUnsentChanges() {
        val have = listOf(message("a", 1), message("b", 2))
        val shown = overlay(
            have,
            listOf(op(1, Kind.Create, "c", "first"), op(2, Kind.Edit, "a", "edited"), op(3, Kind.Delete, "b"), op(4, Kind.Edit, "c", "second")),
        )
        assertEquals(listOf("a" to "edited", "c" to "second"), shown.map { it.id to it.body })
        // The preview belongs to the link that was there before.
        val link = message("a", 1).copy(preview = Preview("A"))
        assertEquals(null, overlay(listOf(link), listOf(op(1, Kind.Edit, "a", "edited"))).single().preview)
        // Saved by the server, and still in the outbox for a moment: shown once.
        assertEquals(listOf("a", "b"), overlay(have, listOf(op(1, Kind.Create, "b"))).map { it.id })
    }

    /** The expected values come from the JavaScript library that the web app uses. */
    @Test
    fun blurHashesMatchTheWebApp() {
        fun pixels(alpha: (Int) -> Int) = IntArray(40 * 24) {
            val x = it % 40
            val y = it / 40
            alpha(x) shl 24 or (x * 6 shl 16) or (y * 10 shl 8) or (x * y % 256)
        }
        fun hash(pixels: IntArray) = Base64.getEncoder().encodeToString(ThumbHash.encode(40, 24, pixels))
        assertEquals("mwgOHJhgdndwiIiGiIbyow/3hw==", hash(pixels { 255 }))
        assertEquals("oFiGE4w3o4egiIbxwj/7dHB3iIiHiHc=", hash(pixels { it * 6 }))
        val image = ThumbHash.decode(Base64.getDecoder().decode("mwgOHJhgdndwiIiGiIbyow/3hw=="))
        assertEquals(32 to 18, image.width to image.height)
        assertEquals(255 shl 24 or (0 shl 16) or (3 shl 8) or 0, image.argb.first())
        assertEquals(255 shl 24 or (242 shl 16) or (246 shl 8) or 113, image.argb.last())
    }

    @Test
    fun textRules() {
        assertEquals("https://a.b/c", trimLink("https://a.b/c)."))
        assertEquals("https://a.b/x_(y)", trimLink("https://a.b/x_(y)"))
        for (s in listOf("👍", "❤️ 🎉", "👨‍👩‍👧", "🇸🇰")) assertTrue(s, isBigEmoji(s))
        for (s in listOf("", "ok 👍", "1", "👍👍👍👍", "…", "->")) assertFalse(s, isBigEmoji(s))
    }

    @Test
    fun onlyASingleLinkGetsAPreview() {
        assertEquals("https://a.b/c?d=e#f", onlyLink(" https://a.b/c?d=e#f\n"))
        assertEquals("https://www.a.b", onlyLink("www.a.b"))
        for (s in listOf("", "hello", "see https://a.b", "https://a.b https://c.d", "https://a.b\nnote", "ftp://a.b", "`https://a.b`", "https://a.b.")) assertEquals(s, null, onlyLink(s))
    }

    /** The same pages as in desktop/src/preview.rs. */
    @Test
    fun theHeadOfAPageIsRead() {
        fun page(html: String) = readHead(html) { it.replace("&quot;", "\"").replace("&amp;", "&") }?.run { "$title|$description" }
        assertEquals("Žltý kôň &|", page("<html><TITLE lang=sk>Žltý\n  kôň &amp;</Title>"))
        assertEquals(
            "It\"s > \"it\"|Long one",
            page(
                """<!-- <title>no</title> --><script>"<title>no</title><meta name=description content=no>"</script>
                <title>Plain</title><meta charset=utf-8><meta content='It&quot;s > "it"' property="og:title"/>
                <META NAME=description CONTENT=short><meta property=og:description content="Long one"><body><title>no</title>""",
            ),
        )
        assertEquals("Same|", page("<title>Same</title><meta name=description content=Same>"))
        for (s in listOf("", "<", "<meta", "<meta =", "<meta content=\"ž", "<title>ž", "<title", "<!--", "<title>\ufffd</title>", "<title> </title>")) assertEquals(s, null, page(s))
        assertEquals(201, readHead("<title>${"ž".repeat(300)}</title>") { it }!!.title.length)
        assertEquals("Big|", page("<script>${"x<y'\"".repeat(200_000)}</script><title>Big</title>"))
    }

    @Test
    fun privateAddressesAreRefused() {
        for (ip in listOf("127.0.0.1", "10.1.2.3", "192.168.1.1", "172.17.0.1", "169.254.169.254", "100.100.1.1", "0.0.0.0", "255.255.255.255", "::1", "::", "fd00::1", "fe80::1", "::ffff:127.0.0.1", "64:ff9b::7f00:1", "2002:7f00:1::")) {
            assertFalse(ip, isPublic(InetAddress.getByName(ip)))
        }
        for (ip in listOf("1.1.1.1", "100.128.0.1", "2606:4700:4700::1111")) assertTrue(ip, isPublic(InetAddress.getByName(ip)))
    }

    /** The same values as in web/tests/crypto.spec.ts. */
    @Test
    fun encryptionMatchesTheWebApp() = runBlocking {
        val key = "07".repeat(32)
        val k = fromPassword("00112233445566778899aabbccddeeff", " Me", "password1")
        assertEquals("61800f824f13315c4e29f70d4d8bb3f5e8b64b1548162248eceabcbc162fdaab", k.auth)
        assertEquals(key, unwrapKey(k.wrap, "GC+WCwgD/H39kKsGO/8+pHxadA6s2rv8y9MkmN1ui9YD7PgD0vXH+MCCI4NqFEpf8AaktFdfNtu/bwW1"))
        assertEquals(null, unwrapKey(ByteArray(32), wrapKey(k.wrap, key)))
        assertEquals("61c8374effe66cae3d2fe355f181a4a45621ffae860b879e6540b6df0aee8580", legacyHash("password1", "000102030405060708090a0b0c0d0e0f"))

        val id = "00000000-0000-7000-8000-000000000001"
        val note = "CyXmIsvqOfFkF5oQz30ZcnXZcNsW9IG4CNus2gfyC4EkGw7W6QCadindULPs9nIYOF/fubso9bkuvTi1yb3hd5LHoQ=="
        assertEquals(Content("Žltý kôň 🐎"), Notes(key).open(id, note))
        assertEquals(Content("x"), Notes(key).run { open(id, seal(id, Content("x"))) })
        assertEquals(null, Notes(key).open("another", note))

        val data = ByteArray(150_000) { (it % 251).toByte() }
        fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).toHexString()
        val sealed = data.asList().chunked(FRAME).flatMapIndexed { i, frame -> sealFrame(key, 0, i.toLong(), frame.toByteArray()).asList() }.toByteArray()
        assertEquals(sealedSize(150_000), sealed.size.toLong())
        assertEquals("c74b51dc2e9c9501456dd003770d8dab3b8945c4c5717e387ad673d4b1b2ae53", sha256(sealed))
        assertEquals("d86fbbebeeb2678cc1c585b8bee1cb69d32666fe53fe2cb27b16516c8c431194", sha256(sealFrame(key, 1, 0, data.copyOf(100))))

        fun open(from: Long, to: Long, sealed: ByteArray) =
            OpenedFile(Buffer().write(sealed, (from / FRAME * SEALED_FRAME).toInt(), sealed.size - (from / FRAME * SEALED_FRAME).toInt()), key, 150_000, from, to).buffer().readByteArray()
        for ((from, to) in listOf(0L to 150_000L, 0L to 2L, 65_535L to 65_537L, 65_536L to 131_072L, 149_999L to 150_000L)) {
            assertArrayEquals(data.copyOfRange(from.toInt(), to.toInt()), open(from, to, sealed))
        }
        assertThrows(IOException::class.java) { open(0, 150_000, sealed.copyOf(2 * SEALED_FRAME)) } // the last piece is missing
        assertThrows(IOException::class.java) { open(0, 10, sealed.copyOfRange(SEALED_FRAME, sealed.size)) }
        Unit
    }

    @Test
    fun searchIgnoresAccents() {
        assertTrue(matcher("  zlt KO ")("Žltý kôň"))
        assertTrue(matcher("fakt")("text\nFaktúra 2026.pdf"))
        assertFalse(matcher("ltý")("Žltý kôň"))
        assertFalse(matcher("\"*()")("anything"))
    }

    @Test
    fun bareAddresses() {
        for (a in listOf("192.168.1.20:8080", "nas", "nas:8080", "nas.local:8080", "[fd00::1]:8080", "notes.home.arpa")) assertEquals("http://$a", withScheme("$a/"))
        for (a in listOf("notes.example.com", "notes.example.com:8443", "example.com/local", "192.168.1.20.example.com")) assertEquals("https://$a", withScheme(" $a"))
        for (a in listOf("http://notes.example.com", "HTTPS://nas")) assertEquals(a, withScheme(a))
    }

    @Test
    fun matchesAreHighlighted() {
        fun found(text: String, query: String) = matches(text, query).map(text::substring)
        assertEquals(listOf("IBAN", "iban"), found("IBANs, liban a iban", "iban"))
        assertEquals(listOf("Môj", "kôň"), found("Môj žltý kôň", "kon MOJ"))
        assertEquals(listOf("Mo\u0302j"), found("Mo\u0302j", "moj"))
        assertEquals(emptyList<String>(), found("anything", " ()"))
        val long = message("a", 1, "filler ".repeat(30) + "the iban\nis here")
        assertTrue(snippet(long, "iban").startsWith("…filler "))
        assertTrue(snippet(long, "iban").endsWith("the iban is here"))
        assertEquals("short iban", snippet(message("a", 1, "short iban"), "iban"))
    }
}
