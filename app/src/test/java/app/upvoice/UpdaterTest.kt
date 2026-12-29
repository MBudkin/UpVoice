package app.upvoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterTest {
    @Test fun versions() {
        assertTrue(Release.newer("1.10", "1.9"))
        assertTrue(Release.newer("2", "1.9.9"))
        assertTrue(Release.newer("1.2.1", "1.2"))
        assertFalse(Release.newer("1.2", "1.2.0"))
        assertFalse(Release.newer("1.1", "1.2"))
    }

    @Test fun release() {
        fun json(url: String = "https://a/b.apk", sha: String = "a".repeat(64)) =
            """{"version":"1.3","notes":"Новое\nи ещё","url":"$url","size":5,"sha256":"$sha"}"""
        val r = Release.parse(json())
        assertEquals(listOf("1.3", "Новое\nи ещё", "https://a/b.apk", 5L), listOf(r.version, r.notes, r.url, r.size))
        assertEquals(r.toJson(), Release.fromJson(r.toJson()).toJson())
        assertThrows(Exception::class.java) { Release.parse(json(url = "http://a/b.apk")) }
        assertThrows(Exception::class.java) { Release.parse(json(sha = "ab")) }
        assertThrows(Exception::class.java) { Release.parse("{}") }
    }
}
