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
        fun json(digest: String, name: String = "UpVoice-1.3.apk") = """{"tag_name":"v1.3","body":"Новое\r\n","assets":[{"name":"notes.txt"},
            {"name":"$name","size":5,"digest":$digest,"browser_download_url":"https://github.com/a.apk"}]}"""
        val r = Release.parse(json("\"sha256:ab\""))
        assertEquals(listOf("1.3", "Новое", "https://github.com/a.apk", 5L, "ab"), listOf(r.version, r.notes, r.url, r.size, r.sha256))
        assertEquals(r.toJson(), Release.fromJson(r.toJson()).toJson())
        assertThrows(Exception::class.java) { Release.parse(json("null")) }
        assertThrows(Exception::class.java) { Release.parse(json("\"sha256:ab\"", "x.zip")) }
    }
}
