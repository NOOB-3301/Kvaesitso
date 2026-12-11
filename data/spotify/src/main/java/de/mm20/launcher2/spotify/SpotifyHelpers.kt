package de.mm20.launcher2.spotify

import java.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom

internal fun randomUrlSafe(bytes: Int = 48): String {
    val b = ByteArray(bytes).also { SecureRandom().nextBytes(it) }
    return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
}

/** PKCE S256: BASE64URL(SHA256(verifier)) without padding. */
internal fun pkceChallenge(verifier: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
    return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
}

internal fun queryCacheKey(query: String): String = query.trim().lowercase()

/** Smallest image that is at least 64px wide; falls back to the largest one. */
internal fun pickImage(images: List<SpotifyImage>?): String? {
    val sorted = images.orEmpty().filter { it.url != null }.sortedBy { it.width ?: Int.MAX_VALUE }
    return (sorted.firstOrNull { (it.width ?: 64) >= 64 } ?: sorted.lastOrNull())?.url
}
