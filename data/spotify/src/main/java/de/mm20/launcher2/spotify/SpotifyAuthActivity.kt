package de.mm20.launcher2.spotify

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

class SpotifyAuthActivity : Activity() {
    private val auth: SpotifyAuth by inject()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        val data = intent?.data
        if (data != null) scope.launch { runCatching { auth.handleCallback(data) } }
        finish()
    }

    private companion object {
        // Outlives the activity, which finishes immediately.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
