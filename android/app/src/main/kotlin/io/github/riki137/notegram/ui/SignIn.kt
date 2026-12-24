package io.github.riki137.notegram.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.riki137.notegram.ApiException
import io.github.riki137.notegram.Login
import io.github.riki137.notegram.R
import io.github.riki137.notegram.Repo
import io.github.riki137.notegram.Session
import io.github.riki137.notegram.Status
import io.github.riki137.notegram.obj
import io.github.riki137.notegram.withScheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** What to tell the user when a request failed. */
fun explain(e: Exception): String = when (e) {
    is CancellationException -> throw e
    is ApiException -> e.message!!
    is IllegalArgumentException -> "This isn't a valid address."
    else -> "The server can't be reached. Check the address and your connection."
}

@Composable
fun SignIn(link: PairLink?, dismiss: () -> Unit, done: () -> Unit) {
    val c = LocalPalette.current
    val scope = rememberCoroutineScope()
    val saved = Repo.api.session.url
    var url by rememberSaveable { mutableStateOf(saved) }
    var name by rememberSaveable { mutableStateOf(Repo.me.value?.name.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var known by rememberSaveable { mutableStateOf(false) }
    var setup by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    fun run(f: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try {
                f()
            } catch (e: Exception) {
                error = explain(e)
            }
            busy = false
        }
    }

    suspend fun accept(path: String, vararg fields: Pair<String, Any?>) {
        val device = "${Build.MANUFACTURER.replaceFirstChar(Char::uppercase)} ${Build.MODEL}"
        val login = Repo.api.call<Login>("POST", path, obj(*fields, "device" to device, "native" to true))
        Repo.signedIn(Session(Repo.api.session.url, login.token, login.media_key, login.user))
        done()
    }

    fun useServer(address: String) {
        // Only the address changes here. The account stays known, in case someone else signs in.
        Repo.api.session = Session(address, me = Repo.api.session.me)
    }

    fun check() = run {
        val address = withScheme(url)
        useServer(address)
        url = address
        val s = Repo.api.call<Status>("GET", "/api/status")
        if (s.app != "notegram") throw ApiException(0, "There is no Notegram server at this address.")
        setup = s.needs_setup
        known = true
    }

    fun submit() = run { accept(if (setup) "/api/setup" else "/api/login", "name" to name.trim(), "password" to password) }

    LaunchedEffect(Unit) { if (link == null && saved.isNotEmpty() && !known) check() }
    BackHandler(link != null || known) { if (link != null) dismiss() else known = false }

    Box(Modifier.fillMaxSize().background(c.bar).safeDrawingPadding().verticalScroll(rememberScrollState()), Alignment.Center) {
        Column(Modifier.widthIn(max = 380.dp).fillMaxWidth().padding(24.dp), Arrangement.spacedBy(16.dp)) {
            Logo(72.dp)
            Text(if (setup) "Create your account" else "Notegram", color = c.ink, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
            when {
                link != null -> {
                    Text("Sign in to ${link.server} on this phone?", color = c.quiet)
                    Primary("Sign in", busy) {
                        run {
                            useServer(link.server.trimEnd('/'))
                            accept("/api/pair/claim", "code" to link.code)
                        }
                    }
                    TextButton(dismiss) { Text("Cancel") }
                }
                !known -> {
                    Field("Server address", url, KeyboardType.Uri, ImeAction.Go, "notes.example.com", go = ::check) { url = it }
                    Primary("Continue", busy || url.isBlank(), ::check)
                }
                else -> {
                    if (setup) Text("This is the first account on this server. You can add more people later in Settings.", color = c.quiet)
                    Field("Name", name, KeyboardType.Text, ImeAction.Next, type = ContentType.Username) { name = it }
                    Field(
                        "Password", password, KeyboardType.Password, ImeAction.Go, go = ::submit,
                        type = if (setup) ContentType.NewPassword else ContentType.Password,
                    ) { password = it }
                    Primary(if (setup) "Create account" else "Sign in", busy || name.isBlank() || password.length < if (setup) 8 else 1, ::submit)
                    TextButton({ known = false }) { Text("Use another server") }
                }
            }
            if (setup && known && password.length in 1..7) Text("The password needs at least 8 characters.", color = c.quiet, fontSize = 14.sp)
            if (error.isNotEmpty()) Text(error, color = c.danger)
        }
    }
}

@Composable
fun Logo(size: Dp) = Box(Modifier.size(size).clip(RoundedCornerShape(size * .23f)).background(Marigold)) {
    // The drawing has the wide margins of a launcher icon.
    Image(painterResource(R.drawable.note), null, Modifier.fillMaxSize().scale(1.5f))
}

@Composable
fun Primary(label: String, disabled: Boolean = false, click: () -> Unit) = Button(
    click,
    enabled = !disabled,
    shape = RoundedCornerShape(12.dp),
    colors = ButtonDefaults.buttonColors(Marigold, OnMarigold),
) { Text(label, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }

@Composable
fun Field(
    label: String, value: String, keyboard: KeyboardType, action: ImeAction,
    hint: String? = null, type: ContentType? = null, shown: Boolean = false, focus: Boolean = false, go: () -> Unit = {}, change: (String) -> Unit,
) {
    val first = remember { FocusRequester() }
    if (focus) LaunchedEffect(Unit) { first.requestFocus() }
    OutlinedTextField(
        value,
        change,
        Modifier.fillMaxWidth().focusRequester(first).semantics { if (type != null) contentType = type },
        label = { Text(label) },
        placeholder = hint?.let { { Text(it) } },
        singleLine = true,
        visualTransformation = if (keyboard == KeyboardType.Password && !shown) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = keyboard, imeAction = action),
        keyboardActions = KeyboardActions(onGo = { go() }),
    )
}
