package com.mediahub.grabber

import com.yausername.youtubedl_android.mapper.VideoInfo
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

/** Exercise the engine's existing binary-facing APIs against security-constrained dependencies.
 * Reflection intentionally keeps transitive runtime libraries out of the direct compile API.
 */
class SecurityDependencyCompatibilityTest {
    @Test fun patched_jackson_still_maps_engine_video_info() {
        val json = javaClass.classLoader!!.getResourceAsStream("ytdlp_video.json")!!
            .bufferedReader().use { it.readText() }
        val type = Class.forName("com.fasterxml.jackson.databind.ObjectMapper")
        val mapper = type.getConstructor().newInstance()
        val info = type.getMethod("readValue", String::class.java, Class::class.java)
            .invoke(mapper, json, VideoInfo::class.java) as VideoInfo
        val parsed = MediaInfo.fromVideoInfo(info)
        assertTrue(parsed.title.isNotBlank())
        assertTrue(parsed.videos.isNotEmpty())
        assertTrue(parsed.audios.isNotEmpty())
    }

    @Test fun patched_archive_and_io_keep_engine_apis() {
        val bytes = "engine archive payload".toByteArray()
        val output = ByteArrayOutputStream()
        Class.forName("org.apache.commons.io.IOUtils")
            .getMethod("copy", InputStream::class.java, OutputStream::class.java)
            .invoke(null, ByteArrayInputStream(bytes), output)
        assertArrayEquals(bytes, output.toByteArray())

        val tarType = Class.forName("org.apache.commons.compress.archivers.tar.TarArchiveInputStream")
        val tar = tarType.getConstructor(InputStream::class.java)
            .newInstance(ByteArrayInputStream(ByteArray(1024))) as InputStream
        tar.use {
            assertNull(tarType.getMethod("getNextTarEntry").invoke(it))
        }
    }
}
