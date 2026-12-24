package io.github.riki137.notegram.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import io.github.riki137.notegram.fold
import io.github.riki137.notegram.word
import io.github.riki137.notegram.words

/** The same rules as web/src/lib/text.ts. */
private val token = Regex("""```(?:[\w+-]*\n)?([\s\S]+?)```|`([^`\n]+)`|((?:https?://|www\.)[^\s<>"]+)""")

/** Runs of text with links and inline code, and code blocks between them. */
sealed interface Part {
    data class Rich(val text: AnnotatedString) : Part
    data class Block(val text: String) : Part
}

fun parse(body: String, c: Palette, links: Boolean): List<Part> {
    val parts = ArrayList<Part>()
    var rich = AnnotatedString.Builder()
    fun flush() {
        val t = rich.toAnnotatedString()
        if (t.isNotEmpty()) parts += Part.Rich(t)
        rich = AnnotatedString.Builder()
    }
    var at = 0
    for (m in token.findAll(body)) {
        if (m.range.first < at) continue
        rich.append(body, at, m.range.first)
        at = m.range.last + 1
        val (block, code, link) = m.destructured
        when {
            block.isNotEmpty() -> {
                flush()
                parts += Part.Block(block.removeSuffix("\n"))
                if (body.getOrNull(at) == '\n') at++
            }
            code.isNotEmpty() -> rich.append(
                buildAnnotatedString {
                    withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = c.noteCode)) { append(code) }
                },
            )
            else -> {
                val url = trimLink(link)
                at -= link.length - url.length
                val style = TextLinkStyles(SpanStyle(color = c.link, textDecoration = TextDecoration.Underline))
                val target = LinkAnnotation.Url(if (url.startsWith("www.")) "https://$url" else url, style)
                rich.append(buildAnnotatedString { if (links) withLink(target) { append(url) } else withStyle(style.style!!) { append(url) } })
            }
        }
    }
    rich.append(body, at, body.length)
    flush()
    return parts
}

/** "(see https://a.b/c)." links to https://a.b/c, while https://a.b/x_(y) keeps its bracket. */
fun trimLink(link: String): String {
    var url = link
    while (url.last() in ".,;:!?'\"*" || (url.last() == ')' && url.count { it == ')' } > url.count { it == '(' })) url = url.dropLast(1)
    return url
}

private val link = Regex("""(?:https?://|www\.)[^\s<>"]+""")

/** The address, when the message is a single link and nothing else. */
fun onlyLink(body: String): String? {
    val url = body.trim()
    if (!link.matches(url) || trimLink(url) != url) return null
    return if (url.startsWith("www.")) "https://$url" else url
}

/** One to three emoji and nothing else are shown large. */
fun isBigEmoji(body: String): Boolean {
    val s = body.filterNot(Char::isWhitespace)
    if (s.isEmpty() || s.length > 40 || s.any { it.code < 0x2000 && it != '\u00a9' && it != '\u00ae' }) return false
    val emoji = s.codePoints().allMatch {
        it >= 0x1F000 || it in 0x2190..0x2BFF || it == 0x200D || it == 0xFE0F || it == 0x20E3 || it == 0x3030 || it == 0x303D
    }
    return emoji && Regex("""\X""").findAll(s).count() <= 3
}

/** Where the search matched. The same rules as [io.github.riki137.notegram.matcher]. */
fun matches(text: String, query: String): List<IntRange> {
    val terms = words(query).sortedByDescending { it.length }
    if (terms.isEmpty()) return emptyList()
    return word.findAll(text).mapNotNull { w ->
        val folded = fold(w.value)
        val term = terms.firstOrNull(folded::startsWith) ?: return@mapNotNull null
        var end = w.value.length
        while (fold(w.value.take(end)).length > term.length) end--
        w.range.first until w.range.first + end
    }.toList()
}

/** What to highlight in the note that the search is showing. */
val LocalSearch = compositionLocalOf { "" }

@Composable
fun marked(text: AnnotatedString): AnnotatedString {
    val query = LocalSearch.current
    if (query.isEmpty()) return text
    return remember(text, query) {
        buildAnnotatedString {
            append(text)
            for (r in matches(text.text, query)) addStyle(SpanStyle(color = OnMarigold, background = Marigold), r.first, r.last + 1)
        }
    }
}

@Composable
fun marked(text: String) = marked(AnnotatedString(text))
