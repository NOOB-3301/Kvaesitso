package de.mm20.launcher2.files.index

internal const val DEFAULT_SKIP = "/Android/data/,/Android/obb/,/.thumbnails/,/.cache/,/cache/,/node_modules/"

/** Pure helpers: skip list and ranking. Higher score = better. */
internal fun shouldSkip(path: String, patterns: Collection<String>): Boolean {
    if (patterns.any { path.contains(it, ignoreCase = true) }) return true
    return path.split('/').any { it.startsWith(".") && it.length > 0 }
}

internal fun tokens(s: String): List<String> =
    s.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

internal const val SCORE_EXACT = 5
internal const val SCORE_PREFIX = 4
internal const val SCORE_TOKEN = 3
internal const val SCORE_SUBSTRING = 2
internal const val SCORE_PATH = 1

/** All arguments lowercase. Returns 0 if no match. */
internal fun rankScore(nameLower: String, pathLower: String, queryLower: String): Int {
    if (nameLower == queryLower) return SCORE_EXACT
    if (nameLower.startsWith(queryLower)) return SCORE_PREFIX
    val qt = tokens(queryLower)
    if (qt.isNotEmpty()) {
        val nt = tokens(nameLower)
        if (qt.all { q -> nt.any { it.startsWith(q) } }) return SCORE_TOKEN
    }
    if (nameLower.contains(queryLower)) return SCORE_SUBSTRING
    if (pathLower.contains(queryLower)) return SCORE_PATH
    return 0
}
