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
