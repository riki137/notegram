package io.github.riki137.notegram.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The same palette as web/src/app.css. */
class Palette(
    val canvas: Color, val staff: Color, val bar: Color, val field: Color, val note: Color, val noteCode: Color,
    val ink: Color, val quiet: Color, val quietOnNote: Color, val link: Color, val danger: Color,
)

val Marigold = Color(0xFFF6B21B)
val OnMarigold = Color(0xFF1C2326)
val Scrim = Color(0x9E1C2326)

private val light = Palette(
    Color(0xFFDFE5E7), Color(0xFFCDD6D9), Color(0xFFF7F9F9), Color(0xFFE9EEEF), Color(0xFFFFF3C9), Color(0xFFF3DFA0),
    Color(0xFF1C2326), Color(0xFF5C686C), Color(0xFF7A6420), Color(0xFF7D5000), Color(0xFFB3261E),
)
private val dark = Palette(
    Color(0xFF13181A), Color(0xFF1D2427), Color(0xFF1E2427), Color(0xFF2A3236), Color(0xFF2F3538), Color(0xFF22282B),
    Color(0xFFE8EDEE), Color(0xFF98A5AA), Color(0xFFA2ADB1), Color(0xFFFFC74D), Color(0xFFFF8A80),
)

val LocalPalette = staticCompositionLocalOf { light }

@Composable
fun Theme(content: @Composable () -> Unit) {
    val night = isSystemInDarkTheme()
    val c = if (night) dark else light
    val scheme = (if (night) darkColorScheme() else lightColorScheme()).copy(
        primary = c.link, onPrimary = c.bar, background = c.canvas, onBackground = c.ink, surface = c.bar, onSurface = c.ink,
        onSurfaceVariant = c.quiet, surfaceContainer = c.bar, surfaceContainerHigh = c.bar, surfaceContainerHighest = c.field,
        error = c.danger, outline = c.quiet, outlineVariant = c.staff,
    )
    val context = LocalContext.current
    val links = object : UriHandler {
        override fun openUri(uri: String) {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri))) }.onFailure { say(context, "No app on this phone can open it") }
        }
    }
    CompositionLocalProvider(LocalPalette provides c, LocalUriHandler provides links, LocalContentColor provides c.ink) {
        MaterialTheme(scheme, typography = Typography(bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 22.sp)), content = content)
    }
}

/** The same drawings as web/src/ui/Icon.svelte. */
object Icons {
    val send = icon("M2.5 13 18.5 5l-5 16-3.5-6.5zM10 14.5 18.5 5")
    val attach = icon("m20 11-8.5 8.5a5 5 0 0 1-7-7L13 4a3.3 3.3 0 0 1 4.7 4.7l-8.5 8.5a1.7 1.7 0 0 1-2.4-2.4L14.5 7")
    val search = icon("M10.5 17a6.5 6.5 0 1 0 0-13 6.5 6.5 0 0 0 0 13M20 20l-4.8-4.8")
    val settings = icon("M4 7h9M17 7h3M4 17h3M11 17h9M15 9.2a2.2 2.2 0 1 0 0-4.4 2.2 2.2 0 0 0 0 4.4M9 19.2a2.2 2.2 0 1 0 0-4.4 2.2 2.2 0 0 0 0 4.4")
    val close = icon("M6 6l12 12M18 6 6 18")
    val back = icon("M19 12H5M11 6l-6 6 6 6")
    val next = icon("M9 6l6 6-6 6")
    val down = icon("M12 5v14M6 13l6 6 6-6")
    val older = icon("M5 15.5l7-7 7 7")
    val newer = icon("M5 8.5l7 7 7-7")
    val calendar = icon("M4 6h16v14H4zM4 10.5h16M8.5 3.5V8M15.5 3.5V8")
    val check = icon("m5 12.5 4.5 4.5L19 7.5")
    val clock = icon("M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18M12 7v5l3 2")
    val alert = icon("M12 8v5M12 16.5v.01M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18")
    val copy = icon("M9 9h11v11H9zM15 9V4H4v11h5")
    val edit = icon("M4 20l1-4L16.5 4.5l3 3L8 19z")
    val trash = icon("M5 7h14M10 7V4h4v3M7 7l1 13h8l1-13")
    val download = icon("M12 4v11M7 11l5 5 5-5M5 20h14")
    val select = icon("M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18M8 12.5l3 3 5-6")
    val file = icon("M6 3h8l4 4v14H6zM14 3v4h4")
    val share = icon("M12 15V4M8 8l4-4 4 4M6 12v8h12v-8")
    val photo = icon("M4 5h16v14H4zM4 16l5-5 4 4 3-3 4 4M15.5 9.5v.01")
    val camera = icon("M4 8h3l2-3h6l2 3h3v11H4zM12 16.500a3.500 3.500 0 1 0 0-7 3.500 3.500 0 0 0 0 7")
    val play = icon("M8 5v14l11-7z", filled = true)

    private fun icon(path: String, filled: Boolean = false) = lazy(LazyThreadSafetyMode.NONE) {
        val brush = SolidColor(Color.Black)
        ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .addPath(
                addPathNodes(path),
                fill = brush.takeIf { filled },
                stroke = brush,
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ).build()
    }
}
