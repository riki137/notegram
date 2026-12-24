package io.github.riki137.notegram.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.content.MediaType
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.content.hasMediaType
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.riki137.notegram.ApiException
import io.github.riki137.notegram.FileInfo
import io.github.riki137.notegram.Kind
import io.github.riki137.notegram.Message
import io.github.riki137.notegram.Repo
import io.github.riki137.notegram.openFile
import io.github.riki137.notegram.overlay
import java.io.IOException
import java.util.Calendar
import kotlin.math.max
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Main(ui: Ui) {
    val c = LocalPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val stored by Repo.messages.collectAsState()
    val outbox by Repo.outbox.collectAsState()
    val online by Repo.online.collectAsState()
    // Newest first, because the list is laid out from the bottom.
    val messages = remember(stored, outbox) { overlay(stored, outbox).asReversed() }
    // Not saved: opening the app always starts at the newest message.
    val list = remember { LazyListState() }
    val query = remember { TextFieldState() }
    var searching by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<Message>?>(null) }
    var searchFailed by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf<Question?>(null) }

    fun closeSearch() {
        searching = false
        query.edit { replace(0, length, "") }
        results = null
    }

    fun open(f: FileInfo) {
        if (f.isVisual) {
            ui.viewing = f
            return
        }
        scope.launch {
            try {
                if (!openFile(context, f)) say(context, "No app on this phone can open it")
            } catch (e: IOException) {
                say(context, "The server can't be reached")
            } catch (e: ApiException) {
                say(context, e.message!!)
            }
        }
    }

    fun delete(ids: Collection<String>) {
        val text = if (ids.size == 1) "Delete this message on all your devices?" else "Delete ${ids.size} messages on all your devices?"
        ask = Question(text, "Delete") {
            ids.forEach(Repo::delete)
            ui.selected = emptySet()
        }
    }

    suspend fun jump(m: Message) {
        closeSearch()
        fun at() = overlay(Repo.messages.value, Repo.outbox.value).asReversed().indexOfFirst { it.id == m.id }
        while (at() < 0 && Repo.loadOlder()) {
            // loading
        }
        val i = at().takeIf { it >= 0 } ?: return
        withTimeoutOrNull(1000) { snapshotFlow { list.layoutInfo.totalItemsCount }.first { it > i } }
        list.scrollToItem(i, -list.layoutInfo.viewportSize.height / 3)
        ui.highlight = m.id
        delay(1700)
        ui.highlight = ""
    }

    // Your own new message always scrolls into view. One from another device doesn't move what you are reading.
    val newest = messages.firstOrNull()?.id
    LaunchedEffect(newest) { if (list.firstVisibleItemIndex <= 1 && !list.isScrollInProgress) list.scrollToItem(0) }
    LaunchedEffect(list) {
        snapshotFlow { list.layoutInfo.run { (visibleItemsInfo.lastOrNull()?.index ?: 0) >= totalItemsCount - 25 } to list.layoutInfo.totalItemsCount }
            .distinctUntilChanged().filter { it.first }.collect { Repo.loadOlder() }
    }
    LaunchedEffect(searching) {
        if (!searching) return@LaunchedEffect
        snapshotFlow { query.text.trim().toString() }.distinctUntilChanged().collect { q ->
            // collect waits for each search to finish, so results can't arrive out of order.
            if (q.isEmpty()) {
                results = null
                return@collect
            }
            delay(150)
            if (q != query.text.trim().toString()) return@collect
            try {
                results = Repo.search(q)
                searchFailed = false
            } catch (e: Exception) {
                explain(e)
                results = emptyList()
                searchFailed = true
            }
        }
    }

    BackHandler(searching) { closeSearch() }
    BackHandler(ui.editing != null) { ui.edit(null) }
    BackHandler(ui.selected.isNotEmpty()) { ui.selected = emptySet() }
    ask?.let { Ask(it) { ask = null } }

    // Pasted images, GIFs from the keyboard, and files dropped anywhere in the window.
    val receive = Modifier.contentReceiver { content ->
        if (!content.hasMediaType(MediaType.All) && content.clipEntry.clipData.itemCount == 0) return@contentReceiver content
        val uris = ArrayList<Uri>()
        val rest = content.consume { item -> item.uri?.takeIf { it.scheme == "content" && it.authority != "${context.packageName}.files" }?.let(uris::add) ?: false }
        ui.add(context.applicationContext, uris)
        rest
    }

    Column(Modifier.fillMaxSize().background(c.bar).windowInsetsPadding(WindowInsets.safeDrawing).then(receive), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.widthIn(max = 760.dp).fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (ui.selected.isNotEmpty()) {
                IconButton({ ui.selected = emptySet() }) { Icon(Icons.close.value, "Cancel selection") }
                Title("${ui.selected.size} selected", Modifier.weight(1f))
                IconButton({
                    copy(context, messages.asReversed().filter { it.id in ui.selected && it.body.isNotEmpty() }.joinToString("\n\n") { it.body })
                    ui.selected = emptySet()
                }) { Icon(Icons.copy.value, "Copy text") }
                IconButton({ delete(ui.selected) }) { Icon(Icons.trash.value, "Delete") }
            } else if (searching) {
                IconButton(::closeSearch) { Icon(Icons.back.value, "Close search") }
                SearchField(query, Modifier.weight(1f))
            } else {
                Box(Modifier.padding(start = 10.dp)) { Logo(30.dp) }
                Title("Notegram", Modifier.padding(start = 10.dp))
                Box(Modifier.weight(1f).padding(start = 10.dp)) { if (!online) Connecting() }
                IconButton({ searching = true }) { Icon(Icons.search.value, "Search") }
                IconButton({ ui.settings = true }) { Icon(Icons.settings.value, "Settings") }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().background(c.canvas).staff(c.staff), Alignment.TopCenter) {
            val found = results
            if (found != null) {
                if (found.isEmpty()) Empty(if (searchFailed) "Search needs a connection to the server." else "Nothing found")
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    itemsIndexed(found, { _, m -> m.id }) { _, m ->
                        Column(Modifier.widthIn(max = 760.dp)) {
                            Day(m.created_at)
                            val go: () -> Unit = { scope.launch { jump(m) } }
                            Bubble(m, null, emptyMap(), true, false, BubbleActions(go, { go() }, { go() }, { go() }))
                        }
                    }
                }
            } else {
                if (messages.isEmpty()) Empty("Write something down, or share a file here. It shows up on all your devices.")
                Stream(ui, messages, list, ::open) { ids -> delete(ids) }
                FloatingDay(list, messages)
                val away by remember { derivedStateOf { list.firstVisibleItemIndex > 3 } }
                if (away) {
                    SmallFloatingActionButton(
                        { scope.launch { list.scrollToItem(0) } },
                        Modifier.align(Alignment.BottomEnd).padding(12.dp),
                        containerColor = c.bar, contentColor = c.ink,
                    ) { Icon(Icons.down.value, "Go to the newest message") }
                }
            }
        }
        Composer(ui) { scope.launch { list.scrollToItem(0) } }
    }

    ui.viewing?.let { first ->
        val waiting = outbox.mapTo(HashSet()) { it.id }
        val gallery = messages.asReversed().filter { it.id !in waiting }.flatMap { m -> m.files.filter { it.isVisual } }
        Viewer(gallery.ifEmpty { listOf(first) }, first) { ui.viewing = null }
    }
    if (ui.settings) Settings(ui::clear) { ui.settings = false }
}

@Composable
private fun Stream(ui: Ui, messages: List<Message>, list: LazyListState, open: (FileInfo) -> Unit, delete: (List<String>) -> Unit) {
    val context = LocalContext.current
    val outbox by Repo.outbox.collectAsState()
    val progress by Repo.progress.collectAsState()
    // A create decides how the bubble looks. An edit under way shows the clock too.
    val ops = remember(outbox) { outbox.filter { it.kind != Kind.Delete }.associateBy { it.id } }
    LazyColumn(
        Modifier.fillMaxSize(), list, PaddingValues(vertical = 8.dp),
        reverseLayout = true, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        itemsIndexed(messages, { _, m -> m.id }) { i, m ->
            Column(Modifier.widthIn(max = 760.dp)) {
                val previous = messages.getOrNull(i + 1)
                if (previous == null || day(previous.created_at) != day(m.created_at)) Day(m.created_at)
                val op = ops[m.id]
                val actions = BubbleActions(
                    tap = { ui.toggle(m.id) },
                    press = { f -> if (ui.selected.isEmpty()) ui.menu = m to f else ui.toggle(m.id) },
                    openFile = { f -> if (op == null) open(f) },
                    saveFile = { save(context, it) },
                )
                Bubble(m, op, progress, ui.selected.isNotEmpty(), m.id in ui.selected || m.id == ui.highlight, actions)
                if (ui.menu?.first?.id == m.id) {
                    Box(Modifier.align(Alignment.End).padding(end = 16.dp)) { Menu(ui, m, ui.menu?.second, op == null, open, delete) }
                }
            }
        }
    }
}

@Composable
private fun Menu(ui: Ui, m: Message, file: FileInfo?, sent: Boolean, open: (FileInfo) -> Unit, delete: (List<String>) -> Unit) {
    val context = LocalContext.current
    fun choose(run: () -> Unit) = {
        ui.menu = null
        run()
    }
    DropdownMenu(true, { ui.menu = null }) {
        val target = file ?: m.files.singleOrNull()
        val link = remember(m.body) { Regex("""https?://[^\s<>"]+""").find(m.body)?.value?.let(::trimLink) }
        if (m.body.isNotEmpty()) Item(Icons.copy, if (link == m.body) "Copy link" else "Copy text", choose { copy(context, m.body) })
        if (link != null && link != m.body) Item(Icons.copy, "Copy link", choose { copy(context, link) })
        if (sent && target != null) {
            Item(Icons.file, "Open", choose { open(target) })
            Item(Icons.download, "Save file", choose { save(context, target) })
        }
        if (sent && m.files.size > 1) Item(Icons.download, "Save all ${m.files.size} files", choose { m.files.forEach { save(context, it) } })
        Item(Icons.edit, if (m.body.isEmpty()) "Add a caption" else "Edit", choose { ui.edit(m) })
        Item(Icons.select, "Select", choose { ui.toggle(m.id) })
        Item(Icons.trash, "Delete", choose { delete(listOf(m.id)) }, danger = true)
    }
}

private fun copy(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Note", text))
    // Newer Android versions show their own confirmation.
    if (android.os.Build.VERSION.SDK_INT < 33) say(context, "Copied")
}

@Composable
private fun Title(text: String, modifier: Modifier) = Text(text, modifier, LocalPalette.current.ink, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)

/** Only worth mentioning when it takes a while. */
@Composable
private fun Connecting() {
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(1000)
        show = true
    }
    if (show) Text("Connecting…", color = LocalPalette.current.quiet, fontSize = 14.sp)
}

@Composable
private fun SearchField(query: TextFieldState, modifier: Modifier) {
    val c = LocalPalette.current
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    BasicTextField(
        query,
        modifier.focusRequester(focus).padding(end = 8.dp).background(c.field, RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 9.dp),
        textStyle = LocalTextStyle.current.merge(color = c.ink, fontSize = 16.sp),
        cursorBrush = SolidColor(c.link),
        lineLimits = TextFieldLineLimits.SingleLine,
        decorator = { field ->
            if (query.text.isEmpty()) Text("Search messages and files", color = c.quiet, fontSize = 16.sp)
            field()
        },
    )
}

@Composable
private fun Empty(text: String) = Text(
    text, Modifier.padding(top = 160.dp).widthIn(max = 280.dp), LocalPalette.current.quiet, fontSize = 16.sp, lineHeight = 22.sp, textAlign = TextAlign.Center,
)

private fun day(time: Long): Int = Calendar.getInstance().run {
    timeInMillis = time
    get(Calendar.YEAR) * 1000 + get(Calendar.DAY_OF_YEAR)
}

private fun dayLabel(context: Context, time: Long): String {
    val now = System.currentTimeMillis()
    return when {
        DateUtils.isToday(time) || day(time) == day(now) -> "Today"
        DateUtils.isToday(time + DateUtils.DAY_IN_MILLIS) -> "Yesterday"
        day(time) / 1000 == day(now) / 1000 -> DateUtils.formatDateTime(context, time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_YEAR)
        else -> DateUtils.formatDateTime(context, time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR)
    }
}

@Composable
private fun Day(time: Long) = Box(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp), Alignment.Center) { DayPill(time) }

@Composable
private fun DayPill(time: Long) {
    val context = LocalContext.current
    Text(
        remember(day(time)) { dayLabel(context, time) },
        Modifier.background(Color(0xB83C4A50), RoundedCornerShape(12.dp)).padding(horizontal = 11.dp, vertical = 3.dp),
        Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium,
    )
}

/** The date of the topmost message, while scrolling. */
@Composable
private fun FloatingDay(list: LazyListState, messages: List<Message>) {
    val top by remember(messages) { derivedStateOf { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let(messages::getOrNull)?.created_at } }
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(list.isScrollInProgress) {
        if (!list.isScrollInProgress) delay(900)
        show = list.isScrollInProgress
    }
    val time = top
    if (show && time != null) Box(Modifier.padding(top = 6.dp)) { DayPill(time) }
}

/** Five staff lines, the one decoration in the app. The same curve as web/public/staff.svg. */
private fun Modifier.staff(color: Color): Modifier {
    val line = Path().apply {
        moveTo(-20f, 610f)
        cubicTo(260f, 420f, 470f, 380f, 760f, 500f)
        relativeCubicTo(290f, 120f, 560f, 170f, 880f, -110f)
    }
    return drawBehind {
        val scale = max(size.width / 1600, size.height / 1000)
        withTransform({
            clipRect()
            translate((size.width - 1600 * scale) / 2, (size.height - 1000 * scale) / 2)
            scale(scale, scale, androidx.compose.ui.geometry.Offset.Zero)
        }) {
            for (i in 0..4) withTransform({ translate(0f, 34f * i) }) { drawPath(line, color, style = Stroke(3f)) }
        }
    }
}
