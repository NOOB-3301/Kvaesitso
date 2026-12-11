package de.mm20.launcher2.spotify

import de.mm20.launcher2.search.Article
import de.mm20.launcher2.search.SearchableRepository
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.util.Locale
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class SpotifyImage(val url: String? = null, val width: Int? = null)

@Serializable
private data class Named(val name: String? = null, val display_name: String? = null)

@Serializable
private data class Urls(val spotify: String? = null)

@Serializable
private data class Item(
    val name: String? = null,
    val uri: String? = null,
    val external_urls: Urls? = null,
    val images: List<SpotifyImage>? = null,
    val artists: List<Named>? = null,
    val album: Item? = null,
    val owner: Named? = null,
)

@Serializable
private data class Page(val items: List<Item?>? = null)

@Serializable
private data class SearchResponse(
    val tracks: Page? = null,
    val artists: Page? = null,
    val albums: Page? = null,
    val playlists: Page? = null,
)

internal class SpotifyRepository(private val auth: SpotifyAuth) : SearchableRepository<Article> {

    private val http = HttpClient(OkHttp) {
        install(HttpTimeout) { requestTimeoutMillis = 3000; connectTimeoutMillis = 3000; socketTimeoutMillis = 3000 }
    }
    private val json = Json { ignoreUnknownKeys = true }

    private val cache = object : LinkedHashMap<String, Pair<Long, List<Article>>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, List<Article>>>?) = size > 20
    }
    private var playlists: Pair<Long, List<SpotifyItem>>? = null

    override fun search(query: String, allowNetwork: Boolean): Flow<List<Article>> = flow {
        val q = query.trim()
        if (!allowNetwork || q.length < 3) {
            emit(emptyList())
            return@flow
        }
        if (!auth.isLoggedIn) {
            val connect = if (auth.clientId.isNotBlank() && q.startsWith("spot", ignoreCase = true)) listOf(connectItem) else emptyList()
            val key = "cat:" + queryCacheKey(q)
            val cached = synchronized(cache) { cache[key] }?.takeIf { System.currentTimeMillis() - it.first < 5 * 60_000 }
            if (cached != null) {
                emit(connect + cached.second)
                return@flow
            }
            delay(300)
            val result = catalogSearch(q)
            if (result.isNotEmpty()) synchronized(cache) { cache[key] = System.currentTimeMillis() to result }
            emit(connect + result)
            return@flow
        }
        if (auth.clientId.isBlank()) {
            emit(emptyList())
            return@flow
        }
        val key = queryCacheKey(q)
        synchronized(cache) { cache[key] }?.takeIf { System.currentTimeMillis() - it.first < 5 * 60_000 }?.let {
            emit(it.second)
            return@flow
        }
        delay(300)
        val result = try {
            fetch(q)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        if (result.isNotEmpty()) synchronized(cache) { cache[key] = System.currentTimeMillis() to result }
        emit(result)
    }

    private suspend fun catalogSearch(q: String): List<Article> = coroutineScope {
        val country = Locale.getDefault().country.ifBlank { "IN" }
        suspend fun get(url: String, params: Map<String, String>): JsonObject? = withTimeoutOrNull(2500) {
            runCatchingNonCancel {
                val resp = http.get(url) { params.forEach { (k, v) -> parameter(k, v) } }
                if (resp.status.isSuccess()) json.parseToJsonElement(resp.bodyAsText()).jsonObject else null
            }
        }
        val itunes = listOf("song" to 4, "album" to 2, "musicArtist" to 2).map { (entity, limit) ->
            async {
                val r = get("https://itunes.apple.com/search", mapOf("term" to q, "media" to "music", "country" to country, "entity" to entity, "limit" to "$limit"))
                parseItunes(r)
            }
        }
        val deezer = listOf("track" to 3, "album" to 2, "artist" to 2).map { (kind, limit) ->
            async { parseDeezer(kind, get("https://api.deezer.com/search/$kind", mapOf("q" to q, "limit" to "$limit"))) }
        }
        mergeCatalog(itunes.awaitAll().flatten(), deezer.awaitAll().flatten(), query = q).map { it.toItem() }
    }

    private fun JsonObject?.str(k: String) = (this?.get(k) as? JsonPrimitive)?.contentOrNull
    private fun JsonObject?.obj(k: String) = this?.get(k) as? JsonObject

    private fun parseItunes(r: JsonObject?): List<CatalogEntry> =
        (r?.get("results") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject) }.mapNotNull { o ->
            val art = o.str("artworkUrl100")?.replace("100x100bb", "200x200bb")
            when {
                o.str("kind") == "song" -> CatalogEntry(CatalogType.Song, o.str("trackName") ?: return@mapNotNull null, o.str("artistName").orEmpty(), o.str("collectionName"), art)
                o.str("wrapperType") == "collection" -> CatalogEntry(CatalogType.Album, o.str("collectionName") ?: return@mapNotNull null, o.str("artistName").orEmpty(), null, art)
                o.str("wrapperType") == "artist" -> CatalogEntry(CatalogType.Artist, o.str("artistName") ?: return@mapNotNull null, o.str("artistName").orEmpty())
                else -> null
            }
        }

    private fun parseDeezer(kind: String, r: JsonObject?): List<CatalogEntry> =
        (r?.get("data") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject) }.mapNotNull { o ->
            when (kind) {
                "track" -> CatalogEntry(CatalogType.Song, o.str("title") ?: return@mapNotNull null, o.obj("artist").str("name").orEmpty(), o.obj("album").str("title"), o.obj("album").str("cover_medium"))
                "album" -> CatalogEntry(CatalogType.Album, o.str("title") ?: return@mapNotNull null, o.obj("artist").str("name").orEmpty(), null, o.str("cover_medium"))
                else -> CatalogEntry(CatalogType.Artist, o.str("name") ?: return@mapNotNull null, o.str("name").orEmpty(), null, o.str("picture_medium"))
            }
        }

    private suspend fun fetch(q: String): List<Article> = coroutineScope {
        val own = async { runCatchingNonCancel { ownPlaylists().filter { it.label.contains(q, ignoreCase = true) } } ?: emptyList() }
        val found = async { runCatchingNonCancel { searchApi(q) } ?: emptyList() }
        (own.await() + found.await()).distinctBy { it.key }
    }

    private suspend inline fun <T> runCatchingNonCancel(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private suspend fun api(path: String, params: Map<String, String>): String? {
        val token = auth.accessToken() ?: return null
        val resp = http.get("https://api.spotify.com/v1/$path") {
            bearerAuth(token)
            params.forEach { (k, v) -> parameter(k, v) }
        }
        return if (resp.status.isSuccess()) resp.bodyAsText() else null // 401 etc. -> silently nothing
    }

    private suspend fun searchApi(q: String): List<SpotifyItem> {
        val body = api("search", mapOf("type" to "track,artist,album,playlist", "limit" to "3", "q" to q)) ?: return emptyList()
        val r = json.decodeFromString<SearchResponse>(body)
        fun page(p: Page?, text: (Item) -> String) =
            p?.items.orEmpty().filterNotNull().mapNotNull { it.toSpotify(text(it)) }
        return page(r.tracks) { "Song · " + it.artists.names() } +
                page(r.artists) { "Artist" } +
                page(r.albums) { "Album · " + it.artists.names() } +
                page(r.playlists) { "Playlist · " + (it.owner?.display_name ?: "") }
    }

    private suspend fun ownPlaylists(): List<SpotifyItem> {
        playlists?.takeIf { System.currentTimeMillis() - it.first < 10 * 60_000 }?.let { return it.second }
        val body = api("me/playlists", mapOf("limit" to "50")) ?: return emptyList()
        val list = json.decodeFromString<Page>(body).items.orEmpty().filterNotNull()
            .mapNotNull { it.toSpotify("Playlist · " + (it.owner?.display_name ?: "")) }
        playlists = System.currentTimeMillis() to list
        return list
    }

    private fun List<Named>?.names() = orEmpty().mapNotNull { it.name }.joinToString(", ")

    private fun Item.toSpotify(text: String): SpotifyItem? {
        val uri = uri ?: return null
        val name = name ?: return null
        return SpotifyItem(
            label = name,
            uri = uri,
            text = text.trimEnd(' ', '·'),
            imageUrl = pickImage(images ?: album?.images),
            sourceUrl = external_urls?.spotify ?: "https://open.spotify.com",
        )
    }

    private val connectItem = SpotifyItem(
        label = "Connect Spotify",
        uri = SpotifyItem.CONNECT,
        text = "Sign in to search your music",
        imageUrl = null,
        sourceUrl = "https://open.spotify.com",
    )
}
