package de.mm20.launcher2.spotify

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.core.content.ContextCompat
import de.mm20.launcher2.icons.ColorLayer
import de.mm20.launcher2.icons.StaticLauncherIcon
import de.mm20.launcher2.icons.TintedIconLayer
import de.mm20.launcher2.ktx.tryStartActivity
import de.mm20.launcher2.search.Article
import de.mm20.launcher2.search.SavableSearchable
import de.mm20.launcher2.search.SearchableDeserializer
import de.mm20.launcher2.search.SearchableSerializer
import org.json.JSONObject
import org.koin.core.component.KoinComponent
import org.koin.core.component.get

internal data class SpotifyItem(
    override val label: String,
    /** spotify: URI, or [CONNECT] for the login entry. */
    val uri: String,
    override val text: String,
    override val imageUrl: String?,
    override val sourceUrl: String,
    override val labelOverride: String? = null,
) : Article, KoinComponent {

    override val sourceName: String = "Spotify"
    override val domain: String = Domain
    override val key = "$domain://$uri"
    override val canShare: Boolean = false

    override fun overrideLabel(label: String): SpotifyItem = copy(labelOverride = label)

    override fun getPlaceholderIcon(context: Context): StaticLauncherIcon {
        return StaticLauncherIcon(
            foregroundLayer = TintedIconLayer(
                icon = ContextCompat.getDrawable(context, R.drawable.ic_spotify)!!,
                scale = 1f,
                color = 0xFFFFFFFF.toInt(),
            ),
            backgroundLayer = ColorLayer(0xFF1DB954.toInt())
        )
    }

    override fun launch(context: Context, options: Bundle?): Boolean {
        return try {
            if (uri == CONNECT) return get<SpotifyAuth>().startLogin(context)
            val app = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage("com.spotify.music")
            context.tryStartActivity(app, options) ||
                    context.tryStartActivity(Intent(Intent.ACTION_VIEW, Uri.parse(sourceUrl)), options)
        } catch (e: Exception) {
            false
        }
    }

    override fun getSerializer(): SearchableSerializer = SpotifySerializer()

    companion object {
        const val Domain = "spotify"
        const val CONNECT = "connect"
    }
}

internal class SpotifySerializer : SearchableSerializer {
    override fun serialize(searchable: SavableSearchable): String {
        searchable as SpotifyItem
        return JSONObject()
            .put("label", searchable.label)
            .put("text", searchable.text)
            .put("uri", searchable.uri)
            .put("image", searchable.imageUrl)
            .put("url", searchable.sourceUrl)
            .toString()
    }

    override val typePrefix: String
        get() = SpotifyItem.Domain
}

internal class SpotifyDeserializer : SearchableDeserializer {
    override suspend fun deserialize(serialized: String): SavableSearchable? {
        val json = JSONObject(serialized)
        return SpotifyItem(
            label = json.getString("label"),
            text = json.optString("text"),
            uri = json.getString("uri"),
            imageUrl = json.optString("image").takeIf { it.isNotBlank() && it != "null" },
            sourceUrl = json.optString("url").ifBlank { "https://open.spotify.com" },
        )
    }
}
