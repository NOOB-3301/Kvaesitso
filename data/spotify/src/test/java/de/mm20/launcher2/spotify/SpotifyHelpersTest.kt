package de.mm20.launcher2.spotify

import org.junit.Assert.assertEquals
import org.junit.Test

class SpotifyHelpersTest {
    @Test
    fun cacheKeyNormalizes() = assertEquals("daft punk", queryCacheKey("  Daft Punk "))

    @Test
    fun pickImageSmallestAtLeast64() {
        val imgs = listOf(SpotifyImage("big", 640), SpotifyImage("mid", 300), SpotifyImage("tiny", 40))
        assertEquals("mid", pickImage(imgs))
        assertEquals("tiny", pickImage(listOf(SpotifyImage("tiny", 40))))
    }

    @Test
    fun pkceMatchesRfc7636Vector() = assertEquals(
        "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
        pkceChallenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
    )
}

class MusicCatalogTest {
    private fun e(t: CatalogType, title: String, artist: String) = CatalogEntry(t, title, artist)

    @Test
    fun dedupePrefersItunesAndIgnoresBrackets() {
        val it = listOf(e(CatalogType.Song, "Get Lucky", "Daft Punk"))
        val dz = listOf(e(CatalogType.Song, "Get Lucky (Radio Edit)", "daft punk"), e(CatalogType.Album, "Discovery", "Daft Punk"))
        val m = mergeCatalog(it, dz)
        assertEquals(listOf("Get Lucky", "Discovery"), m.map { it.title })
    }

    @Test
    fun orderSongsAlbumsArtistsAndCap() {
        val list = listOf(e(CatalogType.Artist, "A", "A")) + (1..5).map { e(CatalogType.Album, "Al$it", "x") } + (1..5).map { e(CatalogType.Song, "S$it", "x") }
        val m = mergeCatalog(list, emptyList())
        assertEquals(6, m.size)
        assertEquals(CatalogType.Song, m.first().type)
        assertEquals(CatalogType.Album, m.last().type)
    }

    @Test
    fun dropsFuzzyMatches() {
        val kariya = CatalogEntry(CatalogType.Artist, "Kariya", "", null, null)
        val song = CatalogEntry(CatalogType.Song, "Kesariya", "Arijit Singh", null, null)
        assertEquals(listOf(song), mergeCatalog(listOf(song), listOf(kariya), query = "Kesariya"))
        assertEquals(listOf(song), mergeCatalog(listOf(song), emptyList(), query = "arijit kes"))
    }
}
