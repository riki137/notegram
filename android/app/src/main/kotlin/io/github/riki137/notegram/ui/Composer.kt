package io.github.riki137.notegram.ui

import android.net.Uri
import android.view.WindowManager.LayoutParams
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.TakePicture
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.DropdownMenuPopupPositionProvider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.PopupProperties
import androidx.core.content.FileProvider
import coil3.compose.AsyncImage
import io.github.riki137.notegram.FileInfo
import io.github.riki137.notegram.Repo
import io.github.riki137.notegram.blur
import io.github.riki137.notegram.formatSize
import java.io.File

@Composable
fun Composer(ui: Ui, sent: () -> Unit) {
    val c = LocalPalette.current
    val context = LocalContext.current
    val focus = remember { FocusRequester() }
    fun add(uris: List<Uri>) = ui.add(context.applicationContext, uris)
    fun submit() {
        if (ui.submit()) sent()
    }

    LaunchedEffect(ui.editing) { if (ui.editing != null) focus.requestFocus() }

    Column(Modifier.widthIn(max = 760.dp).fillMaxWidth()) {
        ui.editing?.let { m ->
            Row(Modifier.padding(start = 16.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Icon(Icons.edit.value, null, Modifier.size(20.dp), c.link)
                Text("Editing: ${m.body}", Modifier.weight(1f), c.link, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton({ ui.edit(null) }) { Icon(Icons.close.value, "Cancel editing", Modifier.size(20.dp), c.link) }
            }
        }
        if (ui.staged.isNotEmpty() || ui.preparing > 0) {
            LazyRow(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp)) {
                items(ui.staged, { it.id }) { Staged(it) { ui.unstage(it) } }
                if (ui.preparing > 0) item { Tile { Text("Reading…", Modifier.align(Alignment.Center), c.quiet, fontSize = 12.sp) } }
            }
        }
        Row(Modifier.padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.Bottom) {
            Attach(::add)
            BasicTextField(
                ui.text,
                Modifier.weight(1f).heightIn(min = 48.dp, max = 240.dp).padding(horizontal = 4.dp, vertical = 13.dp)
                    .focusRequester(focus)
                    .semantics { contentDescription = "Note" }
                    .onPreviewKeyEvent {
                        // Only hardware keyboards get here. The one on the screen adds a line, as people expect on a phone.
                        if (it.key != Key.Enter || it.isShiftPressed) return@onPreviewKeyEvent false
                        if (it.type == KeyEventType.KeyDown) submit()
                        true
                    },
                // The same style as the placeholder has, or the height would change with the first letter.
                textStyle = LocalTextStyle.current.merge(color = c.ink, fontSize = 16.sp),
                cursorBrush = SolidColor(c.link),
                lineLimits = TextFieldLineLimits.MultiLine(),
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
                decorator = { field ->
                    if (ui.text.text.isEmpty()) Text(if (ui.staged.isEmpty()) "Write a note" else "Add a caption", color = c.quiet, fontSize = 16.sp)
                    field()
                },
            )
            IconButton(
                ::submit,
                enabled = ui.ready,
                colors = IconButtonDefaults.iconButtonColors(Marigold, OnMarigold, Color.Transparent, c.quiet),
            ) { Icon((if (ui.editing != null) Icons.check else Icons.send).value, if (ui.editing != null) "Save changes" else "Save") }
        }
    }
}

@Composable
private fun Attach(add: (List<Uri>) -> Unit) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var photo by rememberSaveable { mutableStateOf<Uri?>(null) }
    val pictures = rememberLauncherForActivityResult(PickMultipleVisualMedia(), add)
    val files = rememberLauncherForActivityResult(OpenMultipleDocuments(), add)
    val camera = rememberLauncherForActivityResult(TakePicture()) { ok -> if (ok) photo?.let { add(listOf(it)) } }
    Box {
        IconButton({ open = true }) { Icon(Icons.attach.value, "Add files", tint = LocalPalette.current.quiet) }
        DropdownMenuPopup(open, { open = false }, popupPositionProvider = Above, properties = KeepsKeyboard) {
            Surface(shape = MenuDefaults.shape, color = MenuDefaults.containerColor, shadowElevation = MenuDefaults.ShadowElevation) {
                Column(Modifier.width(IntrinsicSize.Max).padding(vertical = 8.dp)) {
                    fun choose(run: () -> Unit) = {
                        open = false
                        run()
                    }
                    Item(Icons.photo, "Photos and videos", choose { pictures.launch(PickVisualMediaRequest()) })
                    Item(Icons.file, "Files", choose { files.launch(arrayOf("*/*")) })
                    Item(Icons.camera, "Camera", choose {
                        val dir = File(context.cacheDir, "camera").apply { deleteRecursively(); mkdirs() }
                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", File(dir, "photo-${System.currentTimeMillis()}.jpg"))
                        photo = uri
                        runCatching { camera.launch(uri) }.onFailure { say(context, "There is no camera app") }
                    })
                }
            }
        }
    }
}

/** Right on top of the button. The usual menu measures the window without the system bars, but the button with them, and ends up too high. */
private object Above : DropdownMenuPopupPositionProvider {
    override val transformOrigin = TransformOrigin(0f, 1f)
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize) = IntOffset(
        if (layoutDirection == LayoutDirection.Ltr) anchorBounds.left else anchorBounds.right - popupContentSize.width,
        anchorBounds.top - popupContentSize.height,
    )
}

/** Closing the keyboard would move the button away from under the menu. */
private val KeepsKeyboard = PopupProperties(LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or LayoutParams.FLAG_ALT_FOCUSABLE_IM)

@Composable
fun Item(icon: Lazy<androidx.compose.ui.graphics.vector.ImageVector>, label: String, click: () -> Unit, danger: Boolean = false) {
    val color = if (danger) LocalPalette.current.danger else LocalPalette.current.ink
    DropdownMenuItem({ Text(label, color = color, fontSize = 16.sp) }, click, leadingIcon = { Icon(icon.value, null, Modifier.size(20.dp), color) })
}

@Composable
private fun Tile(content: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit) =
    Box(Modifier.size(84.dp).clip(RoundedCornerShape(10.dp)).background(LocalPalette.current.field), content = content)

@Composable
private fun Staged(f: FileInfo, remove: () -> Unit) = Tile {
    val c = LocalPalette.current
    if (f.isVisual) {
        blur(f.thumbhash)?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        AsyncImage(Repo.thumbnail(f.id).takeIf { it.exists() } ?: Repo.original(f.id), f.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    } else {
        Column(Modifier.align(Alignment.BottomStart).padding(8.dp)) {
            Text(f.name, color = c.ink, fontSize = 12.sp, lineHeight = 15.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(formatSize(f.size), color = c.quiet, fontSize = 12.sp)
        }
    }
    IconButton(remove, Modifier.align(Alignment.TopEnd).size(32.dp)) {
        Icon(Icons.close.value, "Remove ${f.name}", Modifier.size(22.dp).background(Scrim, CircleShape).padding(4.dp), Color.White)
    }
}
