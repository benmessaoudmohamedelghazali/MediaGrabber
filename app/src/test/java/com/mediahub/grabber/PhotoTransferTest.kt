package com.mediahub.grabber

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.file.Files

/** Deterministic HTTP stand-ins: no live networking, credentials, browser or Android resolver. */
class PhotoTransferTest {
    private val jpeg = byteArrayOf(-1, -40, -1) + ByteArray(100) { 42 }
    private class Connection(val bytes: ByteArray, private val status: Int = 200, private val declared: Long = bytes.size.toLong(), private val location: String? = null) : HttpURLConnection(URL("https://cdn.example/image")) {
        var closed = false
        override fun connect() {}
        override fun disconnect() { closed = true }
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getContentLengthLong() = declared
        override fun getInputStream() = ByteArrayInputStream(bytes)
        override fun getHeaderField(name: String?) = if (name == "Location") location else null
    }
    private fun directory(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("photo-http").toFile()
        try { block(dir) } finally { dir.deleteRecursively() }
    }
    private fun failure(block: () -> Unit) {
        try { block(); fail("Expected transfer rejection") } catch (_: IllegalStateException) { }
    }
    @Test fun valid_image_uses_sniffed_extension_and_atomic_completion() = directory { dir ->
        val c = Connection(jpeg); var progress=0f
        PhotoTransfer.transfer("https://cdn.example/opaque", dir, "photo-1", {true}, {progress=it}, {c}, {true})
        assertArrayEquals(jpeg, File(dir,"photo-1.jpg").readBytes())
        assertFalse(File(dir,"photo-1.part").exists()); assertTrue(c.closed); assertEquals(100f,progress)
        assertNull(c.getRequestProperty("Cookie")); assertNull(c.getRequestProperty("Authorization"))
        assertFalse(c.instanceFollowRedirects)
    }
    @Test fun chunked_image_without_length_can_finish() = directory { dir ->
        val c=Connection(jpeg,declared=-1)
        PhotoTransfer.transfer("https://cdn.example/i",dir,"photo",{true},{},{c},{true})
        assertTrue(File(dir,"photo.jpg").exists())
    }
    @Test fun html_login_body_never_published() = directory { dir ->
        failure { PhotoTransfer.transfer("https://cdn.example/i",dir,"photo",{true},{},{Connection("<html>please login</html>".toByteArray())},{true}) }
        assertTrue(dir.listFiles()!!.isEmpty())
    }
    @Test fun truncated_transfer_never_published() = directory { dir ->
        failure { PhotoTransfer.transfer("https://cdn.example/i",dir,"photo",{true},{},{Connection(jpeg,declared=1000)},{true}) }
        assertTrue(dir.listFiles()!!.isEmpty())
    }
    @Test fun oversized_content_length_rejected_before_read() = directory { dir ->
        failure { PhotoTransfer.transfer("https://cdn.example/i",dir,"photo",{true},{},{Connection(jpeg,declared=PhotoTransfer.MAX_BYTES+1)},{true}) }
        assertTrue(dir.listFiles()!!.isEmpty())
    }
    @Test fun paused_transfer_does_not_publish_or_leave_partial_image() = directory { dir ->
        var active=true
        val c=Connection(jpeg)
        failure { PhotoTransfer.transfer("https://cdn.example/i",dir,"photo",{active},{active=false},{c},{true}) }
        assertTrue(dir.listFiles()!!.isEmpty()); assertTrue(c.closed)
    }
    @Test fun error_response_is_not_treated_as_image() = directory { dir ->
        failure { PhotoTransfer.transfer("https://cdn.example/i",dir,"photo",{true},{},{Connection(jpeg,status=403)},{true}) }
        assertTrue(dir.listFiles()!!.isEmpty())
    }
    @Test fun redirect_revalidated_and_does_not_forward_auth() = directory { dir ->
        val a=Connection(byteArrayOf(),302,location="https://other.example/image")
        val b=Connection(jpeg)
        val visited=mutableListOf<String>()
        PhotoTransfer.transfer("https://cdn.example/i",dir,"photo",{true},{},{u -> visited.add(u.host); if(u.host=="cdn.example") a else b},{true})
        assertEquals(listOf("cdn.example","other.example"),visited)
        assertTrue(a.closed); assertTrue(b.closed); assertNull(b.getRequestProperty("Cookie"))
    }
    @Test fun private_network_redirect_rejected_before_open() = directory { dir ->
        var opens=0
        failure { PhotoTransfer.transfer("https://cdn.example/i",dir,"photo",{true},{},{opens++;Connection(byteArrayOf(),302,location="https://127.0.0.1/private")},{it!="127.0.0.1"}) }
        assertEquals(1,opens); assertTrue(dir.listFiles()!!.isEmpty())
    }
    @Test fun redirect_limit_bounded_and_http_downgrades_rejected() = directory { dir ->
        var opens=0
        failure { PhotoTransfer.transfer("https://cdn.example/i",dir,"photo",{true},{},{opens++;Connection(byteArrayOf(),302,location="https://cdn.example/again")},{true}) }
        assertEquals(5,opens)
        failure { PhotoTransfer.transfer("https://cdn.example/i",dir,"photo",{true},{},{Connection(byteArrayOf(),302,location="http://cdn.example/i")},{true}) }
        assertTrue(dir.listFiles()!!.isEmpty())
    }
}
