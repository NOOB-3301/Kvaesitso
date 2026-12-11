package de.mm20.launcher2.spotify

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.forms.submitForm
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import io.ktor.http.parameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class TokenResponse(
    val access_token: String? = null,
    val refresh_token: String? = null,
    val expires_in: Long = 3600,
)

internal class SpotifyAuth(context: Context) {
    // shortcut: plain private SharedPreferences; move to EncryptedSharedPreferences/Keystore if tokens must survive root/backup extraction.
    private val prefs = context.applicationContext.getSharedPreferences("spotify_auth", Context.MODE_PRIVATE)
    private val http = HttpClient(OkHttp) {
        install(HttpTimeout) { requestTimeoutMillis = 3000; connectTimeoutMillis = 3000 }
    }
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()

    val clientId: String get() = BuildConfig.SPOTIFY_CLIENT_ID
    val isLoggedIn: Boolean get() = prefs.getString("refresh_token", null) != null

    fun startLogin(context: Context): Boolean {
        if (clientId.isBlank()) return false
        val verifier = randomUrlSafe()
        val state = randomUrlSafe(16)
        prefs.edit().putString("verifier", verifier).putString("state", state).apply()
        val uri = Uri.parse("https://accounts.spotify.com/authorize").buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("scope", SCOPES)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", pkceChallenge(verifier))
            .appendQueryParameter("state", state)
            .build()
        return try {
            val tab = CustomTabsIntent.Builder().build()
            tab.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            tab.launchUrl(context, uri)
            true
        } catch (e: Exception) {
            false
        }
    }

    /** Called by SpotifyAuthActivity with the redirect URI. */
    suspend fun handleCallback(data: Uri) {
        val code = data.getQueryParameter("code") ?: return
        if (data.getQueryParameter("state") != prefs.getString("state", null)) return
        val verifier = prefs.getString("verifier", null) ?: return
        token(
            "grant_type" to "authorization_code", "code" to code,
            "redirect_uri" to REDIRECT_URI, "client_id" to clientId, "code_verifier" to verifier,
        )
        prefs.edit().remove("verifier").remove("state").apply()
    }

    /** Valid access token (refreshing if needed) or null when logged out / on any failure. */
    suspend fun accessToken(): String? = mutex.withLock {
        val access = prefs.getString("access_token", null)
        if (access != null && System.currentTimeMillis() < prefs.getLong("expires_at", 0) - 60_000) return access
        val refresh = prefs.getString("refresh_token", null) ?: return null
        token("grant_type" to "refresh_token", "refresh_token" to refresh, "client_id" to clientId)
        prefs.getString("access_token", null)
    }

    fun logout() = prefs.edit().clear().apply()

    private suspend fun token(vararg form: Pair<String, String>) {
        try {
            val resp = http.submitForm("https://accounts.spotify.com/api/token", parameters {
                form.forEach { append(it.first, it.second) }
            })
            if (!resp.status.isSuccess()) {
                // Revoked refresh token: drop it so we show "Connect Spotify" again.
                if (resp.status.value == 400 && form.any { it.second == "refresh_token" }) logout()
                return
            }
            val t = json.decodeFromString<TokenResponse>(resp.bodyAsText())
            prefs.edit()
                .putString("access_token", t.access_token)
                .apply { t.refresh_token?.let { putString("refresh_token", it) } }
                .putLong("expires_at", System.currentTimeMillis() + t.expires_in * 1000)
                .apply()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // offline etc.: keep stored state
        }
    }

    companion object {
        const val REDIRECT_URI = "dev.arka.quark://spotify-callback"
        const val SCOPES = "playlist-read-private playlist-read-collaborative user-library-read"
    }
}
