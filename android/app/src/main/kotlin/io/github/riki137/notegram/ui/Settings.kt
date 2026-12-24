package io.github.riki137.notegram.ui

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.riki137.notegram.Device
import io.github.riki137.notegram.Me
import io.github.riki137.notegram.Repo
import io.github.riki137.notegram.obj
import io.nayuki.qrcodegen.QrCode
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

@Serializable private data class PairCode(val code: String)

private enum class Page(val title: String) { Menu("Settings"), Devices("Devices"), People("People"), Person("Add person"), Password("Change password") }

@Composable
fun Settings(signedOut: () -> Unit, close: () -> Unit) {
    val c = LocalPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val me = Repo.me.value ?: return
    val server = Repo.api.session.url
    var page by remember { mutableStateOf(Page.Menu) }
    var devices by remember { mutableStateOf<List<Device>?>(null) }
    var people by remember { mutableStateOf<List<Me>?>(null) }
    var qr by remember { mutableStateOf<QrCode?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf("") }
    var ask by remember { mutableStateOf<Question?>(null) }
    var old by remember { mutableStateOf("") }
    var fresh by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf(false) }

    suspend fun attempt(f: suspend () -> Unit) {
        val from = page
        failed = ""
        try {
            f()
        } catch (e: Exception) {
            val text = explain(e)
            if (page == from) failed = text
        }
    }
    fun run(f: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            attempt(f)
            busy = false
        }
    }
    suspend fun load() {
        if (page == Page.Devices) devices = Repo.api.call<List<Device>>("GET", "/api/sessions").sortedByDescending { it.current }
        if (page == Page.People) people = Repo.api.call("GET", "/api/users")
    }
    fun go(to: Page) {
        page = to
        qr = null
        old = ""
        fresh = ""
        name = ""
        shown = false
        scope.launch { attempt(::load) }
    }
    fun back() = when (page) {
        Page.Menu -> close()
        Page.Person -> go(Page.People)
        else -> go(Page.Menu)
    }
    fun changePassword() = run {
        Repo.api.call<Unit>("POST", "/api/password", obj("old" to old, "new" to fresh))
        go(Page.Menu)
        say(context, "Password changed. Other devices were signed out.")
    }
    fun addPerson() = run {
        val added = name.trim()
        Repo.api.call<Unit>("POST", "/api/users", obj("name" to added, "password" to fresh))
        go(Page.People)
        say(context, "Added $added")
    }
    fun signOut() {
        val out: () -> Unit = {
            close()
            signedOut()
            Repo.leave()
        }
        if (Repo.outbox.value.isEmpty()) out()
        else ask = Question("Some messages haven't been saved to the server yet and will be lost. Sign out anyway?", "Sign out", out)
    }

    // The code disappears when it expires, or as soon as the other device has used it.
    LaunchedEffect(qr) {
        if (qr == null) return@LaunchedEffect
        val before = devices?.map { it.id }
        withTimeoutOrNull(300_000) {
            while (true) {
                delay(2000)
                try {
                    load()
                } catch (e: Exception) {
                    explain(e) // lets a cancellation through
                }
                val added = devices?.find { before != null && it.id !in before } ?: continue
                say(context, "${added.device.ifEmpty { "The other device" }} is signed in")
                break
            }
        }
        qr = null
    }
    BackHandler(onBack = ::back)
    ask?.let { Ask(it) { ask = null } }

    @Composable
    fun Problem() {
        if (failed.isEmpty()) return
        // Sent from the keyboard, the message could be further down than what is on the screen.
        val view = remember { BringIntoViewRequester() }
        LaunchedEffect(failed) { view.bringIntoView() }
        Text(failed, Modifier.bringIntoViewRequester(view).semantics { liveRegion = LiveRegionMode.Polite }, c.danger, fontSize = 15.sp)
    }

    @Composable
    fun Waiting() = if (failed.isEmpty()) Quiet("Loading…") else Secondary("Try again") { scope.launch { attempt(::load) } }

    @Composable
    fun NewPassword(label: String, go: () -> Unit) {
        Field("$label, at least 8 characters", fresh, KeyboardType.Password, ImeAction.Go, type = ContentType.NewPassword, shown = shown, go = go) { fresh = it }
        Row(Modifier.toggleable(shown, role = Role.Checkbox) { shown = it }.heightIn(min = 48.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Checkbox(shown, null)
            Text("Show password", color = c.ink)
        }
    }

    Column(Modifier.fillMaxSize().background(c.bar).safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(::back) { Icon(Icons.back.value, "Back") }
            Text(page.title, Modifier.padding(start = 6.dp).semantics { heading() }, c.ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        }
        // Every page starts at its top.
        key(page) {
            Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(rememberScrollState())) {
                when (page) {
                    Page.Menu -> {
                        Box(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) { Quiet("Signed in to $server as ${me.name}") }
                        Item("Devices", "Add another device, or sign one out") { go(Page.Devices) }
                        if (me.is_admin) Item("People", "Who can use this server") { go(Page.People) }
                        Item("Change password", "Signs out your other devices") { go(Page.Password) }
                        Item("Sign out", click = ::signOut)
                    }

                    Page.Devices -> {
                        Section("Add another device") {
                            val code = qr
                            if (code != null) {
                                Qr(code)
                                Quiet("Scan it with the other device's camera. The code works once, for 5 minutes.")
                            } else {
                                Quiet("Sign in on another device by scanning a code instead of typing the address and password.")
                                Primary("Show code", busy) {
                                    run {
                                        val pair = Repo.api.call<PairCode>("POST", "/api/pair").code
                                        qr = QrCode.encodeText("$server/pair#$pair", QrCode.Ecc.MEDIUM)
                                    }
                                }
                            }
                            Problem()
                        }
                        HorizontalDivider(color = c.staff)
                        Section("Signed in") {
                            val all = devices
                            if (all == null) Waiting()
                            for (d in all.orEmpty()) {
                                val device = d.device.ifEmpty { "Unknown device" }
                                Entry(device, if (d.current) "This device" else "Last used ${seen(d.last_seen)}", "Sign out".takeUnless { d.current }, busy) {
                                    ask = Question("Sign out $device?", "Sign out") {
                                        run {
                                            Repo.api.call<Unit>("DELETE", "/api/sessions/${d.id}")
                                            load()
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Page.People -> Section {
                        Quiet("Everyone has their own private notes.")
                        Problem()
                        val all = people
                        if (all == null) Waiting()
                        for (p in all.orEmpty()) {
                            Entry(p.name, "Admin".takeIf { p.is_admin }, "Remove".takeUnless { p.id == me.id }, busy) {
                                ask = Question("Remove ${p.name} and delete all their notes and files?", "Remove") {
                                    run {
                                        Repo.api.call<Unit>("DELETE", "/api/users/${p.id}")
                                        load()
                                    }
                                }
                            }
                        }
                        if (all != null) Primary("Add person") { go(Page.Person) }
                    }

                    Page.Person -> Section {
                        val ready = name.isNotBlank() && fresh.length >= 8
                        Quiet("They sign in at $server with this name and password.")
                        Field("Name", name, KeyboardType.Text, ImeAction.Next, focus = true) { name = it }
                        NewPassword("Password") { if (ready) addPerson() }
                        Primary("Add person", busy || !ready, ::addPerson)
                        Problem()
                    }

                    Page.Password -> Section {
                        val ready = old.isNotEmpty() && fresh.length >= 8
                        Field("Current password", old, KeyboardType.Password, ImeAction.Next, type = ContentType.Password, focus = true) { old = it }
                        NewPassword("New password") { if (ready) changePassword() }
                        Quiet("Your other devices will be signed out.")
                        Primary("Change password", busy || !ready, ::changePassword)
                        Problem()
                    }
                }
            }
        }
    }
}

/** A row of the menu. Without a [detail] it does something right away, instead of opening a page. */
@Composable
private fun Item(title: String, detail: String? = null, click: () -> Unit) {
    val c = LocalPalette.current
    HorizontalDivider(color = c.staff)
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = click).heightIn(min = 64.dp).padding(horizontal = 20.dp, vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = if (detail == null) c.danger else c.ink)
            if (detail != null) Text(detail, color = c.quiet, fontSize = 13.sp)
        }
        if (detail != null) Icon(Icons.next.value, null, Modifier.size(20.dp), c.quiet)
    }
}

private fun seen(at: Long): String {
    val now = System.currentTimeMillis()
    if (now - at < DateUtils.MINUTE_IN_MILLIS) return "just now"
    return DateUtils.getRelativeTimeSpanString(at, now, DateUtils.MINUTE_IN_MILLIS).toString()
}

class Question(val text: String, val yes: String, val run: () -> Unit)

@Composable
fun Ask(q: Question, close: () -> Unit) = AlertDialog(
    close,
    confirmButton = {
        TextButton({
            close()
            q.run()
        }) { Text(q.yes, color = LocalPalette.current.danger) }
    },
    dismissButton = { TextButton(close) { Text("Cancel") } },
    text = { Text(q.text, color = LocalPalette.current.ink, fontSize = 16.sp) },
)

@Composable
private fun Section(title: String? = null, content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), Arrangement.spacedBy(10.dp)) {
        if (title != null) Text(title, color = LocalPalette.current.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        content()
    }

@Composable
private fun Quiet(text: String) = Text(text, color = LocalPalette.current.quiet, fontSize = 15.sp)

@Composable
private fun Secondary(label: String, disabled: Boolean = false, click: () -> Unit) = Button(
    click,
    enabled = !disabled,
    shape = RoundedCornerShape(12.dp),
    colors = ButtonDefaults.buttonColors(LocalPalette.current.field, LocalPalette.current.ink),
    contentPadding = PaddingValues(horizontal = 16.dp),
) { Text(label, fontSize = 16.sp, fontWeight = FontWeight.Normal) }

@Composable
private fun Entry(title: String, detail: String?, action: String?, busy: Boolean, run: () -> Unit) {
    val c = LocalPalette.current
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = c.ink)
            if (detail != null) Text(detail, color = c.quiet, fontSize = 13.sp)
        }
        if (action != null) Secondary(action, busy, run)
    }
}

@Composable
private fun Qr(code: QrCode) = Canvas(Modifier.size(220.dp).semantics { contentDescription = "Code to scan with another device" }) {
    drawRect(Color.White)
    val cell = size.width / (code.size + 4)
    for (y in 0 until code.size) for (x in 0 until code.size) {
        if (code.getModule(x, y)) drawRect(Color.Black, Offset((x + 2) * cell, (y + 2) * cell), Size(cell + .5f, cell + .5f))
    }
}
