package io.github.riki137.notegram.ui

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.riki137.notegram.FileInfo
import io.github.riki137.notegram.Message
import io.github.riki137.notegram.Repo
import io.github.riki137.notegram.json
import io.github.riki137.notegram.prepare
import kotlinx.coroutines.launch

class PairLink(val server: String, val code: String)

/** Screen state shared between the composables. Only what is being written is stored. */
class Ui : ViewModel() {
    var link by mutableStateOf<PairLink?>(null)
    var expired by mutableStateOf(false)
    val text = TextFieldState()
    val staged = mutableStateListOf<FileInfo>()
    var preparing by mutableIntStateOf(0)
        private set
    var editing by mutableStateOf<Message?>(null)
        private set
    var selected by mutableStateOf<Set<String>>(emptySet())
    var menu by mutableStateOf<Pair<Message, FileInfo?>?>(null)
    var viewing by mutableStateOf<FileInfo?>(null)
    var settings by mutableStateOf(false)
    var highlight by mutableStateOf("")

    private var aside = ""
    private var restored = false
    val ready get() = if (editing != null) text.text.isNotBlank() || editing!!.files.isNotEmpty() else preparing == 0 && (text.text.isNotBlank() || staged.isNotEmpty())

    fun restore(prefs: SharedPreferences) {
        if (restored) return
        restored = true
        text.setTextAndPlaceCursorAtEnd(prefs.getString("draft", null).orEmpty())
        prefs.getString("staged", null)?.let { staged += json.decodeFromString<List<FileInfo>>(it).filter { f -> Repo.original(f.id).exists() }.map(FileInfo::withKey) }
        Repo.tidy(staged.map { it.id })
    }

    fun save(prefs: SharedPreferences) = prefs.edit()
        .putString("draft", if (editing != null) aside else text.text.toString())
        .putString("staged", json.encodeToString(staged.toList()))
        .apply()

    fun clear() {
        edit(null)
        text.setTextAndPlaceCursorAtEnd("")
        staged.toList().forEach(::unstage)
        selected = emptySet()
    }

    fun toggle(id: String) {
        selected = if (id in selected) selected - id else selected + id
    }

    /** Starting an edit sets the draft aside, and gives it back afterwards. */
    fun edit(m: Message?) {
        if (m != null) {
            if (editing == null) aside = text.text.toString()
            editing = m
            text.setTextAndPlaceCursorAtEnd(m.body)
        } else if (editing != null) {
            editing = null
            text.setTextAndPlaceCursorAtEnd(aside)
        }
    }

    fun append(s: String) {
        edit(null)
        text.setTextAndPlaceCursorAtEnd(if (text.text.isBlank()) s else "${text.text}\n$s")
    }

    fun add(context: Context, uris: List<Uri>) {
        if (uris.isEmpty()) return
        edit(null)
        preparing++
        viewModelScope.launch {
            // One after another: decoding many photos at once can exhaust a phone's memory.
            var failed = 0
            for (u in uris) {
                val f = prepare(context, u)
                if (f != null) staged += f else failed++
            }
            preparing--
            if (failed > 0) say(context, if (failed == 1) "A file couldn't be read" else "$failed files couldn't be read")
        }
    }

    fun unstage(f: FileInfo) {
        staged.remove(f)
        Repo.original(f.id).delete()
        Repo.thumbnail(f.id).delete()
    }

    /** True if a new message was sent. */
    fun submit(): Boolean {
        val body = text.text.trim().toString()
        editing?.let { m ->
            if (body != m.body && ready) Repo.edit(m.id, body)
            edit(null)
            return false
        }
        if (!ready) return false
        // Ten to an album, like a contact sheet. The text belongs to the first.
        if (staged.isEmpty()) Repo.send(body) else staged.chunked(10).forEachIndexed { i, files -> Repo.send(if (i == 0) body else "", files) }
        staged.clear()
        text.setTextAndPlaceCursorAtEnd("")
        return true
    }
}

fun say(context: Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
