package io.github.riki137.notegram.ui

import android.app.DatePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.content.MediaType
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.content.hasMediaType
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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
import java.util.Date
import kotlin.math.max
import kotlinx.coroutines.Job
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
    val complete by Repo.complete.collectAsState()
    // Newest first, because the list is laid out from the bottom.
    val messages = remember(stored, outbox) { overlay(stored, outbox).asReversed() }
    // Not saved: opening the app always starts at the newest message.
    val list = remember { LazyListState() }
    val query = remember { TextFieldState() }
    var searching by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<Message>?>(null) }
    /** The match being shown, 0 is the newest. */
    var at by remember { mutableIntStateOf(0) }
    /** The list of matches is open. */
    var listing by remember { mutableStateOf(false) }
    var jumping by remember { mutableStateOf<Job?>(null) }
    val focus = LocalFocusManager.current
    var ask by remember { mutableStateOf<Question?>(null) }
    // The matches as they are on this phone now: with unsent edits, and without the deleted ones.
    val found = remember(results, messages) {
        val here = messages.associateBy { it.id }
        val oldest = stored.firstOrNull()?.created_at ?: Long.MAX_VALUE
        results.orEmpty().mapNotNull { m -> here[m.id] ?: m.takeIf { it.created_at < oldest } }
    }
    val index = minOf(at, found.lastIndex)
    val current by rememberUpdatedState(found.getOrNull(index)?.id)

    fun closeSearch() {
        searching = false
        query.edit { replace(0, length, "") }
        results = null
        jumping?.cancel()
        ui.highlight = ""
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

    /** Loads the history back to a note, and puts it where the list of matches doesn't cover it. */
    suspend fun jump(m: Message) {
        fun position() = overlay(Repo.messages.value, Repo.outbox.value).asReversed().indexOfFirst { it.id == m.id }
        while (position() < 0 && Repo.loadOlder()) {
            // loading
        }
        val i = position()
        if (i < 0) return
        withTimeoutOrNull(1000) { snapshotFlow { list.layoutInfo.totalItemsCount }.first { it > i } }
        withFrameNanos { } // the padding for the list of matches is there now
        list.scrollToItem(i, -list.layoutInfo.viewportSize.height / if (listing) 6 else 3)
        ui.highlight = m.id
        delay(1700)
        ui.highlight = ""
    }

    /** Shows a match in the chat. Higher numbers are older. */
    fun go(to: Int, matches: List<Message> = found) {
        at = to.coerceIn(0, maxOf(0, matches.lastIndex))
        val m = matches.getOrNull(at) ?: return
        jumping?.cancel()
        jumping = scope.launch { jump(m) }
    }

    fun pick(i: Int) {
        listing = false
        focus.clearFocus()
        go(i)
    }

    fun goToDay() {
        listing = false
        focus.clearFocus()
        val now = Calendar.getInstance()
        DatePickerDialog(context, { _, year, month, day ->
            val time = Calendar.getInstance().run {
                clear()
                set(year, month, day)
                timeInMillis
            }
            jumping?.cancel()
            jumping = scope.launch {
                while ((Repo.messages.value.firstOrNull()?.created_at ?: 0) >= time && Repo.loadOlder()) {
                    // loading
                }
                val all = overlay(Repo.messages.value, Repo.outbox.value).asReversed()
                (all.lastOrNull { it.created_at >= time } ?: all.firstOrNull())?.let { jump(it) }
            }
        }, now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH)).apply { datePicker.maxDate = now.timeInMillis }.show()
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
        var shown = ""
        // Searches again when the last of the older notes arrives.
        snapshotFlow { query.text.trim().toString() to complete }.distinctUntilChanged().collect { (q, _) ->
            // collect waits for each search to finish, so results can't arrive out of order.
            if (q.isEmpty()) {
                results = null
                return@collect
            }
            delay(150)
            if (q != query.text.trim().toString()) return@collect
            val newest = Repo.search(q)
            val same = if (q == shown && results != null) newest.indexOfFirst { it.id == current } else -1
            results = newest
            shown = q
            if (same >= 0) {
                at = same
                return@collect
            }
            listing = true
            go(0, newest)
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
                SearchField(query, Modifier.weight(1f), { listing = true }) { pick(maxOf(0, index)) }
                if (found.isNotEmpty()) {
                    IconButton({ go(index + 1) }, enabled = index < found.lastIndex) { Icon(Icons.older.value, "Older match") }
                    Text("${index + 1} of ${found.size}${if (complete) "" else "+"}", color = c.quiet, fontSize = 14.sp, maxLines = 1)
                    IconButton({ go(index - 1) }, enabled = index > 0) { Icon(Icons.newer.value, "Newer match") }
                } else {
                    IconButton(::goToDay) { Icon(Icons.calendar.value, "Go to a date") }
                }
            } else {
                Box(Modifier.padding(start = 10.dp)) { Logo(30.dp) }
                Title("Notegram", Modifier.padding(start = 10.dp))
                Box(Modifier.weight(1f).padding(start = 10.dp)) { if (!online) Connecting() }
                IconButton({ searching = true }) { Icon(Icons.search.value, "Search") }
                IconButton({ ui.settings = true }) { Icon(Icons.settings.value, "Settings") }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().background(c.canvas).staff(c.staff), Alignment.TopCenter) {
            if (messages.isEmpty()) Empty("Write something down, or share a file here. It shows up on all your devices.")
            // With the list of matches open, there is room to bring even the oldest note out from under it.
            val covered = searching && listing && results != null
            Stream(ui, messages, list, if (covered) LocalConfiguration.current.screenHeightDp.dp * .45f else 8.dp, found.getOrNull(index)?.id, query.text.toString(), ::open) { ids -> delete(ids) }
            FloatingDay(list, messages)
            val away by remember { derivedStateOf { list.firstVisibleItemIndex > 3 } }
            if (away) {
                SmallFloatingActionButton(
                    { scope.launch { list.scrollToItem(0) } },
                    Modifier.align(Alignment.BottomEnd).padding(12.dp),
                    containerColor = c.bar, contentColor = c.ink,
                ) { Icon(Icons.down.value, "Go to the newest message") }
            }
            if (covered) Matches(found, index, query.text.toString(), complete, ::pick)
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
private fun Stream(ui: Ui, messages: List<Message>, list: LazyListState, top: Dp, match: String?, query: String, open: (FileInfo) -> Unit, delete: (List<String>) -> Unit) {
    val context = LocalContext.current
    val outbox by Repo.outbox.collectAsState()
    val progress by Repo.progress.collectAsState()
    // A create decides how the bubble looks. An edit under way shows the clock too.
    val ops = remember(outbox) { outbox.filter { it.kind != Kind.Delete }.associateBy { it.id } }
    LazyColumn(
        Modifier.fillMaxSize(), list, PaddingValues(top = top, bottom = 8.dp),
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
                CompositionLocalProvider(LocalSearch provides if (m.id == match) query else "") {
                    Bubble(m, op, progress, ui.selected.isNotEmpty(), m.id in ui.selected || m.id == ui.highlight, actions)
                }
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

/** The matches over the top of the chat, one line each. */
@Composable
private fun Matches(found: List<Message>, index: Int, query: String, complete: Boolean, pick: (Int) -> Unit) {
    val c = LocalPalette.current
    val context = LocalContext.current
    val rows = rememberLazyListState()
    LaunchedEffect(index, found) {
        val shown = rows.layoutInfo.visibleItemsInfo
        if (index >= 0 && (index <= (shown.firstOrNull()?.index ?: 0) || index >= (shown.lastOrNull()?.index ?: 0))) rows.animateScrollToItem(maxOf(0, index - 1))
    }
    BoxWithConstraints(Modifier.fillMaxWidth(), Alignment.TopCenter) {
        val shape = RoundedCornerShape(bottomStart = 14.dp, bottomEnd = 14.dp)
        Box(Modifier.widthIn(max = 760.dp).fillMaxWidth().shadow(6.dp, shape).background(c.bar, shape)) {
            if (found.isEmpty()) {
                Text(if (complete) "Nothing found" else "Nothing found yet, older notes are still on their way to this phone.", Modifier.padding(16.dp, 14.dp), c.quiet)
            }
            LazyColumn(Modifier.heightIn(max = this@BoxWithConstraints.maxHeight * .45f), rows) {
                itemsIndexed(found, { _, m -> m.id }) { i, m ->
                    if (i > 0) HorizontalDivider(color = c.staff)
                    Row(
                        Modifier.fillMaxWidth().background(if (i == index) Marigold.copy(alpha = .26f) else Color.Transparent)
                            .semantics { selected = i == index }.clickable { pick(i) }.heightIn(min = 48.dp).padding(horizontal = 16.dp),
                        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
                    ) {
                        Text(remember(m, query) { snippet(m, query) }, Modifier.weight(1f), c.ink, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(remember(m.created_at) { (if (DateUtils.isToday(m.created_at)) DateFormat.getTimeFormat(context) else DateFormat.getDateFormat(context)).format(Date(m.created_at)) }, color = c.quiet, fontSize = 13.sp, maxLines = 1)
                    }
                }
                if (found.isNotEmpty() && !complete) item { Text("Older notes are still on their way to this phone.", Modifier.padding(16.dp, 14.dp), c.quiet) }
            }
        }
    }
}

/** One line that starts shortly before the match. */
fun snippet(m: Message, query: String): String {
    val all = listOfNotNull(m.preview?.title, m.preview?.description, m.body) + m.files.map { it.name }
    val s = all.filter { it.isNotEmpty() }.joinToString(" ").replace(Regex("\\s+"), " ")
    val from = (matches(s, query).firstOrNull()?.first ?: 0) - 24
    return if (from > 0) "…" + s.substring(s.indexOf(' ', from) + 1).take(240) else s.take(240)
}

@Composable
private fun SearchField(query: TextFieldState, modifier: Modifier, focused: () -> Unit, done: () -> Unit) {
    val c = LocalPalette.current
    val focus = remember { FocusRequester() }
    // Not when it comes back after a selection was cancelled.
    LaunchedEffect(Unit) { if (query.text.isEmpty()) focus.requestFocus() }
    BasicTextField(
        query,
        modifier.focusRequester(focus).onFocusChanged { if (it.isFocused) focused() }.padding(end = 8.dp).background(c.field, RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 9.dp),
        textStyle = LocalTextStyle.current.merge(color = c.ink, fontSize = 16.sp),
        cursorBrush = SolidColor(c.link),
        lineLimits = TextFieldLineLimits.SingleLine,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        onKeyboardAction = { done() },
        decorator = { field ->
            if (query.text.isEmpty()) Text("Search messages and files", color = c.quiet, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
