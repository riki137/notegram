package io.github.riki137.notegram.ui

import android.net.Uri
import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import io.github.riki137.notegram.FileInfo
import io.github.riki137.notegram.Message
import io.github.riki137.notegram.Op
import io.github.riki137.notegram.Preview
import io.github.riki137.notegram.Repo
import io.github.riki137.notegram.blur
import io.github.riki137.notegram.formatDuration
import io.github.riki137.notegram.formatSize
import java.util.Date
import kotlin.math.ceil
import kotlin.math.max

private val noteShape = RoundedCornerShape(14.dp, 14.dp, 4.dp, 14.dp)

class BubbleActions(
    val tap: () -> Unit,
    val press: (FileInfo?) -> Unit,
    val openFile: (FileInfo) -> Unit,
    val saveFile: (FileInfo) -> Unit,
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Bubble(m: Message, op: Op?, progress: Map<String, Float>, selecting: Boolean, highlighted: Boolean, actions: BubbleActions) {
    val c = LocalPalette.current
    val visuals = remember(m.files) { m.files.filter { it.isVisual } }
    val others = remember(m.files) { m.files.filterNot { it.isVisual } }
    val parts = remember(m.body, c, selecting) { parse(m.body, c, links = !selecting) }
    val big = remember(m.body) { m.files.isEmpty() && isBigEmoji(m.body) }
    val bare = visuals.isNotEmpty() && m.body.isEmpty() && others.isEmpty()

    fun Modifier.press(f: FileInfo?) = combinedClickable(
        onClick = { if (selecting) actions.tap() else if (f != null) actions.openFile(f) },
        onLongClick = { actions.press(f) },
    )

    Row(
        Modifier.fillMaxWidth()
            .background(if (highlighted) Marigold.copy(alpha = .3f) else Color.Transparent)
            .then(if (selecting) Modifier.combinedClickable(onClick = actions.tap) else Modifier)
            .padding(horizontal = 12.dp, vertical = 2.dp),
        Arrangement.End,
    ) {
        BoxWithConstraints(contentAlignment = Alignment.TopEnd) {
            val limit = minOf(480.dp, maxWidth * .86f)
            // The picture decides the width and the caption wraps under it.
            val width = when {
                visuals.size > 1 -> Modifier.width(minOf(limit, 400.dp))
                visuals.size == 1 -> Modifier.width(pictureWidth(visuals[0], limit))
                else -> Modifier.widthIn(max = limit)
            }
            Box(
                Modifier.then(width).clip(noteShape)
                    .background(if (big || bare) Color.Transparent else c.note)
                    .then(if (selecting) Modifier else Modifier.press(null)),
            ) {
                Column {
                    if (visuals.isNotEmpty()) Album(visuals, op != null, progress) { f -> Modifier.press(f) }
                    if (!bare) {
                        // As wide as the widest part, so that the time can sit at the right edge.
                        Column((if (visuals.isEmpty()) Modifier.width(IntrinsicSize.Max) else Modifier.fillMaxWidth()).padding(horizontal = 11.dp, vertical = 7.dp)) {
                            for (f in others) FileCard(f, op == null, progress[f.id], Modifier.press(f)) { actions.saveFile(f) }
                            val stamp = @Composable { Stamp(m, op, if (big) Color.White else c.quietOnNote, if (big) Scrim else null) }
                            val link = remember(m) { if (m.preview?.title.isNullOrEmpty()) null else onlyLink(m.body) }
                            if (big) {
                                Text(m.body.trim(), Modifier.align(Alignment.End), fontSize = 46.sp, lineHeight = 54.sp)
                                Box(Modifier.align(Alignment.End)) { stamp() }
                            } else if (link != null) {
                                val uri = LocalUriHandler.current
                                val press = Modifier.combinedClickable(
                                    onClick = { if (selecting) actions.tap() else uri.openUri(link) },
                                    onLongClick = { actions.press(null) },
                                )
                                LinkCard(m.preview!!, link, press, stamp)
                            } else {
                                val last = parts.lastOrNull()
                                val long = { actions.press(null) }.takeUnless { selecting }
                                for (p in parts) when {
                                    p is Part.Block -> CodeBlock(p.text)
                                    p === last -> WithStamp((p as Part.Rich).text, long, stamp)
                                    else -> Body((p as Part.Rich).text, long)
                                }
                                if (last !is Part.Rich) Box(Modifier.align(Alignment.End).padding(top = 2.dp)) { stamp() }
                            }
                            if (op?.error != null) {
                                Text(op.error, color = c.danger, fontSize = 14.sp)
                                TextButton({ Repo.retry(m.id) }) { Text("Try again", color = c.danger, fontWeight = FontWeight.SemiBold) }
                            }
                        }
                    }
                }
                if (bare) {
                    Column(Modifier.align(Alignment.BottomEnd).padding(8.dp)) {
                        Stamp(m, op, Color.White, Scrim)
                        if (op?.error != null) TextButton({ Repo.retry(m.id) }) { Text("Try again", color = Color.White) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Body(text: AnnotatedString, long: (() -> Unit)?, onLayout: (TextLayoutResult) -> Unit = {}) {
    val haptic = LocalHapticFeedback.current
    // Links take every touch for themselves and would open after a long press too. This gets there first.
    val first = if (long == null || !text.hasLinkAnnotations(0, text.length)) Modifier else Modifier.pointerInput(long) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, PointerEventPass.Initial)
            try {
                withTimeout(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation(PointerEventPass.Initial) }
            } catch (_: PointerEventTimeoutCancellationException) {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                long()
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        }
    }
    Text(marked(text), first, LocalPalette.current.ink, fontSize = 16.sp, lineHeight = 22.sp, onTextLayout = onLayout)
}

/** Puts the time after the last word if it fits there, and under the text if it doesn't. */
@Composable
private fun WithStamp(text: AnnotatedString, long: (() -> Unit)?, stamp: @Composable () -> Unit) {
    val lines = remember { arrayOfNulls<TextLayoutResult>(1) }
    Layout({ Body(text, long) { lines[0] = it }; stamp() }, Modifier.fillMaxWidth(), object : MeasurePolicy {
        override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int) =
            measurables.sumOf { it.maxIntrinsicWidth(height) } + 12.dp.roundToPx()

        override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
            val b = measurables[0].measure(constraints.copy(minWidth = 0))
            val t = measurables[1].measure(constraints.copy(minWidth = 0, minHeight = 0))
            val end = lines[0]?.let { ceil(it.getLineRight(it.lineCount - 1)).toInt() } ?: b.width
            val inline = end + 12.dp.roundToPx() + t.width
            val fits = inline <= constraints.maxWidth
            val width = if (constraints.hasBoundedWidth) constraints.maxWidth else inline
            val height = if (fits) b.height else b.height + t.height
            return layout(width, height) {
                b.place(0, 0)
                t.place(width - t.width, height - t.height)
            }
        }
    })
}

@Composable
private fun LinkCard(p: Preview, url: String, press: Modifier, stamp: @Composable () -> Unit) {
    val c = LocalPalette.current
    Column(press) {
        Text(marked(p.title), color = c.link, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (p.description.isNotEmpty()) {
            Text(marked(p.description), Modifier.padding(top = 2.dp), c.ink, fontSize = 15.sp, lineHeight = 21.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.Bottom) {
            val site = remember(url) { Uri.parse(url).host.orEmpty().removePrefix("www.") }
            Text(site, Modifier.weight(1f), c.quietOnNote, fontSize = 13.sp, lineHeight = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            stamp()
        }
    }
}

@Composable
private fun CodeBlock(text: String) {
    val c = LocalPalette.current
    Text(
        marked(text),
        Modifier.padding(vertical = 4.dp).clip(RoundedCornerShape(5.dp)).background(c.noteCode).padding(horizontal = 10.dp, vertical = 8.dp),
        color = c.ink, fontFamily = FontFamily.Monospace, fontSize = 14.sp, lineHeight = 20.sp,
    )
}

@Composable
private fun Stamp(m: Message, op: Op?, color: Color, background: Color?) {
    val context = LocalContext.current
    val time = remember(m.created_at) { DateFormat.getTimeFormat(context).format(Date(m.created_at)) }
    val (icon, meaning) = when {
        op?.error != null -> Icons.alert to "Not saved"
        op != null -> Icons.clock to "Waiting to be saved"
        else -> Icons.check to "Saved"
    }
    Row(
        if (background == null) Modifier else Modifier.clip(CircleShape).background(background).padding(horizontal = 7.dp, vertical = 1.dp),
        Arrangement.spacedBy(4.dp),
        Alignment.CenterVertically,
    ) {
        Text(if (m.edited_at != null) "edited $time" else time, color = color, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1)
        Icon(icon.value, meaning, Modifier.size(14.dp), if (op?.error != null) LocalPalette.current.danger else color)
    }
}

private fun ratio(f: FileInfo) = (f.width!!.toFloat() / f.height!!).coerceIn(.6f, 2.4f)
private fun pictureWidth(f: FileInfo, limit: Dp) = minOf(limit, 420.dp, 460.dp * ratio(f)).coerceAtMost(max(220, f.width!!).dp)

@Composable
private fun Album(files: List<FileInfo>, pending: Boolean, progress: Map<String, Float>, press: @Composable (FileInfo) -> Modifier) {
    if (files.size == 1) return Picture(files[0], pending, progress[files[0].id], press(files[0]).fillMaxWidth().aspectRatio(ratio(files[0])))
    val odd = files.size % 2
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (odd == 1) Picture(files[0], pending, progress[files[0].id], press(files[0]).fillMaxWidth().aspectRatio(2f))
        for (pair in files.drop(odd).chunked(2)) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                for (f in pair) Picture(f, pending, progress[f.id], press(f).weight(1f).aspectRatio(1f))
            }
        }
    }
}

@Composable
private fun Picture(f: FileInfo, pending: Boolean, part: Float?, modifier: Modifier) {
    // While it is being sent, the picture comes from this phone. It stays the source afterwards, so nothing flickers.
    val model: Any = remember(f.id) {
        val local = Repo.thumbnail(f.id).takeIf { it.exists() } ?: Repo.original(f.id)
        when {
            pending && local.exists() -> local
            f.has_thumb || f.isVideo -> Repo.api.thumb(f)
            else -> Repo.api.file(f)
        }
    }
    Box(modifier, Alignment.Center) {
        blur(f.thumbhash)?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        AsyncImage(model, f.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        if (part != null) {
            Box(Modifier.size(50.dp).clip(CircleShape).background(Scrim), Alignment.Center) { Ring(part) }
        } else if (f.isVideo) {
            Box(Modifier.size(50.dp).clip(CircleShape).background(Scrim), Alignment.Center) { Icon(Icons.play.value, "Video", tint = Color.White) }
        }
        f.duration?.let {
            Text(
                formatDuration(it),
                Modifier.align(Alignment.TopStart).padding(8.dp).clip(CircleShape).background(Scrim).padding(horizontal = 7.dp),
                color = Color.White, fontSize = 12.sp,
            )
        }
    }
}

@Composable
private fun Ring(part: Float) = Canvas(Modifier.size(34.dp).graphicsLayer()) {
    drawArc(Color.White.copy(alpha = .25f), 0f, 360f, false, style = Stroke(3.dp.toPx()))
    drawArc(Color.White, -90f, 360f * part, false, style = Stroke(3.dp.toPx()))
}

@Composable
private fun FileCard(f: FileInfo, sent: Boolean, part: Float?, press: Modifier, save: () -> Unit) {
    val c = LocalPalette.current
    Row(Modifier.width(300.dp).then(press).padding(vertical = 4.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Box(Modifier.size(46.dp).clip(RoundedCornerShape(10.dp)).background(Marigold), Alignment.Center) {
            val label = if (part != null && part < 1) "${(part * 100).toInt()}%" else f.name.substringAfterLast('.').take(4).lowercase()
            Text(label, color = OnMarigold, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
        Column(Modifier.weight(1f)) {
            Text(marked(f.name), color = c.ink, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 20.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(formatSize(f.size), color = c.quietOnNote, fontSize = 13.sp)
        }
        if (sent) IconButton(save) { Icon(Icons.download.value, "Save ${f.name}", Modifier.size(20.dp), c.quietOnNote) }
    }
}
