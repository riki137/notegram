package io.github.riki137.notessimo.ui

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.riki137.notessimo.Device
import io.github.riki137.notessimo.Me
import io.github.riki137.notessimo.Repo
import io.github.riki137.notessimo.obj
import io.nayuki.qrcodegen.QrCode
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable private data class PairCode(val code: String)

@Composable
fun Settings(signedOut: () -> Unit, close: () -> Unit) {
    val c = LocalPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val me = Repo.me.value ?: return
    val server = Repo.api.session.url
    var devices by remember { mutableStateOf<List<Device>>(emptyList()) }
    var people by remember { mutableStateOf<List<Me>>(emptyList()) }
    var qr by remember { mutableStateOf<QrCode?>(null) }
    var error by remember { mutableStateOf("") }
    var ask by remember { mutableStateOf<Question?>(null) }
    var old by remember { mutableStateOf("") }
    var fresh by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }

    fun run(f: suspend () -> Unit) {
        error = ""
        scope.launch {
            try {
                f()
            } catch (e: Exception) {
                error = explain(e)
            }
        }
    }
    suspend fun load() {
        devices = Repo.api.call("GET", "/api/sessions")
        if (me.is_admin) people = Repo.api.call("GET", "/api/users")
    }
    LaunchedEffect(Unit) { run { load() } }
    LaunchedEffect(qr) {
        delay(300_000)
        qr = null
    }
    BackHandler(onBack = close)
    ask?.let { Ask(it) { ask = null } }

    Column(Modifier.fillMaxSize().background(c.bar).safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(close) { Icon(Icons.back.value, "Close") }
            Text("Settings", Modifier.padding(start = 6.dp), c.ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        }
        Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            if (error.isNotEmpty()) Text(error, Modifier.padding(vertical = 8.dp), c.danger)

            Section("Add another device") {
                val code = qr
                if (code != null) {
                    Qr(code)
                    Quiet("Scan it with the other device's camera. The code works once, for 5 minutes.")
                } else {
                    Quiet("Sign in on another device by scanning a code instead of typing the address and password.")
                    Primary("Show code") {
                        run {
                            val pair = Repo.api.call<PairCode>("POST", "/api/pair").code
                            qr = QrCode.encodeText("$server/pair#$pair", QrCode.Ecc.MEDIUM)
                        }
                    }
                }
            }

            Section("Devices") {
                for (d in devices) {
                    val seen = if (d.current) "This device" else "Last used ${DateUtils.getRelativeTimeSpanString(d.last_seen)}"
                    Entry(d.device.ifEmpty { "Unknown device" }, seen, "Sign out".takeUnless { d.current }) {
                        run {
                            Repo.api.call<Unit>("DELETE", "/api/sessions/${d.id}")
                            load()
                        }
                    }
                }
            }

            Section("Password") {
                Field("Current password", old, KeyboardType.Password, ImeAction.Next, type = ContentType.Password) { old = it }
                Field("New password, at least 8 characters", fresh, KeyboardType.Password, ImeAction.Done, type = ContentType.NewPassword) { fresh = it }
                TextButton(
                    {
                        run {
                            Repo.api.call<Unit>("POST", "/api/password", obj("old" to old, "new" to fresh))
                            old = ""
                            fresh = ""
                            say(context, "Password changed. Other devices were signed out.")
                            load()
                        }
                    },
                    enabled = old.isNotEmpty() && fresh.length >= 8,
                ) { Text("Change password") }
            }

            if (me.is_admin) {
                Section("People") {
                    Quiet("Everyone has their own private notes.")
                    for (p in people) {
                        Entry(p.name, "Admin".takeIf { p.is_admin }, "Remove".takeUnless { p.id == me.id }) {
                            ask = Question("Remove ${p.name} and delete all their notes and files?", "Remove") {
                                run {
                                    Repo.api.call<Unit>("DELETE", "/api/users/${p.id}")
                                    load()
                                }
                            }
                        }
                    }
                    Field("Name", name, KeyboardType.Text, ImeAction.Next) { name = it }
                    Field("Password, at least 8 characters", password, KeyboardType.Password, ImeAction.Done, type = ContentType.NewPassword) { password = it }
                    TextButton(
                        {
                            run {
                                Repo.api.call<Unit>("POST", "/api/users", obj("name" to name.trim(), "password" to password))
                                say(context, "Added ${name.trim()}")
                                name = ""
                                password = ""
                                load()
                            }
                        },
                        enabled = name.isNotBlank() && password.length >= 8,
                    ) { Text("Add person") }
                }
            }

            Section(null) {
                Quiet("Signed in to $server as ${me.name}")
                TextButton({
                    val out: () -> Unit = {
                        close()
                        signedOut()
                        Repo.leave()
                    }
                    if (Repo.outbox.value.isEmpty()) out()
                    else ask = Question("Some messages haven't been saved to the server yet and will be lost. Sign out anyway?", "Sign out", out)
                }) { Text("Sign out", color = c.danger) }
            }
        }
    }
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
private fun Section(title: String?, content: @Composable ColumnScope.() -> Unit) {
    val c = LocalPalette.current
    if (title != "Add another device") HorizontalDivider(color = c.staff)
    Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), Arrangement.spacedBy(10.dp)) {
        if (title != null) Text(title, color = c.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        content()
    }
}

@Composable
private fun Quiet(text: String) = Text(text, color = LocalPalette.current.quiet, fontSize = 15.sp)

@Composable
private fun Entry(title: String, detail: String?, action: String?, run: () -> Unit) {
    val c = LocalPalette.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = c.ink)
            if (detail != null) Text(detail, color = c.quiet, fontSize = 13.sp)
        }
        if (action != null) TextButton(run) { Text(action) }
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
