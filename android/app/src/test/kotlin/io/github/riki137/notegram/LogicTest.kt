package io.github.riki137.notegram

import io.github.riki137.notegram.ui.isBigEmoji
import io.github.riki137.notegram.ui.matches
import io.github.riki137.notegram.ui.snippet
import io.github.riki137.notegram.ui.trimLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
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
        val link = message("a", 1).copy(preview = Preview("https://a.b", "A", ""))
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
    fun bareAddresses() {
        for (a in listOf("192.168.1.20:8080", "nas", "nas:8080", "nas.local:8080", "[fd00::1]:8080", "notes.home.arpa")) assertEquals("http://$a", withScheme("$a/"))
        for (a in listOf("notes.example.com", "notes.example.com:8443", "example.com/local", "192.168.1.20.example.com")) assertEquals("https://$a", withScheme(" $a"))
        for (a in listOf("http://notes.example.com", "HTTPS://nas")) assertEquals(a, withScheme(a))
    }

    @Test
    fun matchesLikeTheServer() {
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
