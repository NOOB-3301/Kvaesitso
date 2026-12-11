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

internal enum class CatalogType { Song, Album, Artist }

internal data class CatalogEntry(
    val type: CatalogType,
    val title: String,
    val artist: String,
    val album: String? = null,
    val artwork: String? = null,
)

internal fun catalogKey(e: CatalogEntry): String =
    e.type.name + "|" + e.title.replace(Regex("\\([^)]*\\)|\\[[^]]*]"), "").trim().lowercase() +
            "|" + e.artist.split(",", "&").first().trim().lowercase()

/** Songs, then albums, then artists; iTunes wins duplicates; capped at [limit]. */
internal fun mergeCatalog(itunes: List<CatalogEntry>, deezer: List<CatalogEntry>, limit: Int = 6, query: String = ""): List<CatalogEntry> {
    // Catalogues fuzzy-match ("kesariya" -> artist "Kariya"); keep only entries containing every query word.
    val words = query.lowercase().split(' ').filter { it.isNotBlank() }
    return (itunes + deezer).filter { it.title.isNotBlank() }
        .filter { e -> val hay = "${e.title} ${e.artist}".lowercase(); words.all { it in hay } }
        .distinctBy { catalogKey(it) }
        .sortedBy { it.type.ordinal }.take(limit)
}

internal fun CatalogEntry.toItem(): MusicCatalogItem {
    val search = if (type == CatalogType.Artist) title else "$title $artist".trim()
    val text = when (type) {
        CatalogType.Song -> listOfNotNull("Song", artist.ifBlank { null }, album?.ifBlank { null })
        CatalogType.Album -> listOfNotNull("Album", artist.ifBlank { null })
        CatalogType.Artist -> listOf("Artist")
    }.joinToString(" · ")
    return MusicCatalogItem(title, text, artwork, search)
}

internal data class MusicCatalogItem(
    override val label: String,
    override val text: String,
    override val imageUrl: String?,
    /** Text passed to Spotify search. */
    val searchText: String,
    override val labelOverride: String? = null,
) : Article {

    override val sourceName: String = "Spotify"
    override val domain: String = Domain
    override val key = "$domain://$text|$label|$searchText"
    override val canShare: Boolean = false
    override val sourceUrl: String get() = "https://open.spotify.com/search/" + Uri.encode(searchText)

    override fun overrideLabel(label: String): MusicCatalogItem = copy(labelOverride = label)

    override fun getPlaceholderIcon(context: Context): StaticLauncherIcon = StaticLauncherIcon(
        foregroundLayer = TintedIconLayer(
            icon = ContextCompat.getDrawable(context, R.drawable.ic_spotify)!!,
            scale = 1f,
            color = 0xFFFFFFFF.toInt(),
        ),
        backgroundLayer = ColorLayer(0xFF1DB954.toInt())
    )

    override fun launch(context: Context, options: Bundle?): Boolean = try {
        val app = Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:" + Uri.encode(searchText)))
            .setPackage("com.spotify.music").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.tryStartActivity(app, options) ||
                context.tryStartActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(sourceUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options
                )
    } catch (e: Exception) {
        false
    }

    override fun getSerializer(): SearchableSerializer = MusicCatalogSerializer()

    companion object {
        const val Domain = "spotifycatalog"
    }
}

internal class MusicCatalogSerializer : SearchableSerializer {
    override fun serialize(searchable: SavableSearchable): String {
        searchable as MusicCatalogItem
        return JSONObject().put("label", searchable.label).put("text", searchable.text)
            .put("image", searchable.imageUrl).put("search", searchable.searchText).toString()
    }

    override val typePrefix: String get() = MusicCatalogItem.Domain
}

internal class MusicCatalogDeserializer : SearchableDeserializer {
    override suspend fun deserialize(serialized: String): SavableSearchable? {
        val j = JSONObject(serialized)
        return MusicCatalogItem(
            label = j.getString("label"),
            text = j.optString("text"),
            imageUrl = j.optString("image").takeIf { it.isNotBlank() && it != "null" },
            searchText = j.getString("search"),
        )
    }
}
