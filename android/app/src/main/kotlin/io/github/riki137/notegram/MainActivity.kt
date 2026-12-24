package io.github.riki137.notegram

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import io.github.riki137.notegram.ui.Main
import io.github.riki137.notegram.ui.PairLink
import io.github.riki137.notegram.ui.SignIn
import io.github.riki137.notegram.ui.Theme
import io.github.riki137.notegram.ui.Ui
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val ui: Ui by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        Repo.ready()
        // After an update from version 0.1, or when signing in was not finished. Unsent messages stay.
        if (Repo.me.value != null && !Repo.signedIn) ui.expired = true
        ui.restore(getPreferences(MODE_PRIVATE))
        if (savedInstanceState == null) take(intent)
        lifecycleScope.launch { Repo.signedOut.collect { ui.expired = true } }
        setContent {
            Theme {
                val me by Repo.me.collectAsState()
                if (me == null || ui.expired || ui.link != null) {
                    SignIn(ui.link, { ui.link = null }) {
                        ui.expired = false
                        ui.link = null
                    }
                } else {
                    Main(ui)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        Repo.start()
    }

    override fun onStop() {
        super.onStop()
        ui.save(getPreferences(MODE_PRIVATE))
        Repo.stop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    /** Something shared from another app, or a pairing link from the camera. */
    private fun take(intent: Intent) {
        // Reopening from the list of recent apps delivers the old intent again.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        when (intent.action) {
            Intent.ACTION_VIEW -> {
                val u = intent.data ?: return
                ui.link = PairLink(u.getQueryParameter("server") ?: return, u.getQueryParameter("code") ?: return)
            }
            Intent.ACTION_SEND -> share(intent, listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)))
            Intent.ACTION_SEND_MULTIPLE ->
                share(intent, IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty())
        }
    }

    private fun share(intent: Intent, files: List<Uri>) {
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)
        if (!text.isNullOrBlank()) ui.append(text.toString())
        // Another app must not be able to make us read, and upload, our own private files.
        val foreign = files.filter { it.scheme == "content" && it.authority != "$packageName.files" }
        ui.add(applicationContext, foreign)
    }
}
