package de.mm20.launcher2.files.index

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileRankingTest {
    private val skip = DEFAULT_SKIP.split(',')

    @Test
    fun ranking() {
        val p = "/storage/emulated/0/docs/"
        assertEquals(SCORE_EXACT, rankScore("report", p + "report", "report"))
        assertEquals(SCORE_PREFIX, rankScore("report.pdf", p + "report.pdf", "rep"))
        assertEquals(SCORE_TOKEN, rankScore("my annual report.pdf", p, "rep ann"))
        assertEquals(SCORE_SUBSTRING, rankScore("myreport.pdf", p, "report"))
        assertEquals(SCORE_PATH, rankScore("a.txt", p + "a.txt", "docs"))
        assertEquals(0, rankScore("a.txt", p + "a.txt", "zzz"))
    }

    @Test
    fun skipList() {
        assertTrue(shouldSkip("/storage/emulated/0/Android/data/x/f.txt", skip))
        assertTrue(shouldSkip("/storage/emulated/0/.hidden/f.txt", skip))
        assertTrue(shouldSkip("/storage/emulated/0/a/.f.txt", skip))
        assertTrue(shouldSkip("/storage/emulated/0/app/node_modules/x.js", skip))
        assertFalse(shouldSkip("/storage/emulated/0/Documents/f.txt", skip))
    }
}
