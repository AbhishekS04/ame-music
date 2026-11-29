package com.abhishek.ame.music

import com.abhishek.ame.music.data.AppUpdateChecker
import com.abhishek.ame.music.data.stats.Backup
import com.abhishek.ame.music.data.webdav.WebDavClient
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream

class AndroidHardeningTest {

    @Test
    fun webdavParseMultistatusRejectsXxeDoctype() {
        val xxeXml = """
            <?xml version="1.0" encoding="utf-8"?>
            <!DOCTYPE foo [
              <!ENTITY xxe SYSTEM "file:///etc/passwd">
            ]>
            <d:multistatus xmlns:d="DAV:">
              <d:response>
                <d:href>/music/&xxe;.mp3</d:href>
                <d:propstat><d:prop><d:displayname>&xxe;</d:displayname></d:prop></d:propstat>
              </d:response>
            </d:multistatus>
        """.trimIndent()

        val entries = WebDavClient.parseMultistatus(xxeXml, "https://dav.example.com/music/")
        assertTrue("XXE payload should be rejected and return empty list", entries.isEmpty())
    }

    @Test
    fun backupReadBoundedUtf8RejectsOversizedStream() {
        val data = ByteArray(1024) { 'a'.code.toByte() }
        val result = Backup.readBoundedUtf8(ByteArrayInputStream(data), maxBytes = 2048)
        assertEquals(1024, result.length)

        try {
            Backup.readBoundedUtf8(ByteArrayInputStream(data), maxBytes = 512)
            fail("Expected oversized stream to throw IllegalStateException")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message.orEmpty().contains("too large", ignoreCase = true))
        }
    }

    @Test
    fun appUpdateCheckerRejectsNonHttpsDownloadUrls() {
        assertTrue(AppUpdateChecker.isSafeDownloadUrl("https://github.com/AbhishekS04/ame-music/releases/download/v1.0.0/ame.apk"))
        assertFalse(AppUpdateChecker.isSafeDownloadUrl("http://github.com/ame.apk"))
        assertFalse(AppUpdateChecker.isSafeDownloadUrl("file:///sdcard/ame.apk"))
        assertFalse(AppUpdateChecker.isSafeDownloadUrl("javascript:alert(1)"))
        assertFalse(AppUpdateChecker.isSafeDownloadUrl(""))
    }

    @Test
    fun jsonPrimitiveEscapesJsInjectionPayloads() {
        val malicious = "song\"); process.exit(1); //\n\\"
        val quoted = JsonPrimitive(malicious).toString()
        assertTrue(quoted.startsWith("\"") && quoted.endsWith("\""))
        assertFalse(quoted.contains("\n"))
        assertTrue(quoted.contains("\\\""))
    }
}

