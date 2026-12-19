package com.mediahub.grabber

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class WebBridgeFilePolicyTest {
    @Test
    fun canonicalPathPolicyRejectsSiblingPrefixAndTraversal() {
        val temp = Files.createTempDirectory("mediagrabber-bridge").toFile()
        try {
            val root = File(temp, "MediaGrabber").apply { mkdirs() }
            val valid = File(root, "video.mp4").apply { writeText("media") }
            val sibling = File(temp, "MediaGrabber-private").apply { mkdirs() }
            val outside = File(sibling, "secret.txt").apply { writeText("secret") }

            assertTrue(WebBridgeFilePolicy.isChildOf(root, valid))
            assertFalse(WebBridgeFilePolicy.isChildOf(root, outside))
            assertFalse(WebBridgeFilePolicy.isChildOf(root, File(root, "../MediaGrabber-private/secret.txt")))
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test
    fun onlyExactRegisteredFilesCanBeMatched() {
        val temp = Files.createTempDirectory("mediagrabber-owned").toFile()
        try {
            val owned = File(temp, "owned.mp4").apply { writeText("media") }
            val unowned = File(temp, "unowned.mp4").apply { writeText("other") }
            val canonical = WebBridgeFilePolicy.canonicalFile(owned.path) ?: error("Expected regular file")

            assertTrue(WebBridgeFilePolicy.isExactMatch(owned.path, canonical))
            assertFalse(WebBridgeFilePolicy.isExactMatch(unowned.path, canonical))
            assertFalse(WebBridgeFilePolicy.isExactMatch("", canonical))
            assertNull(WebBridgeFilePolicy.canonicalFile(File(temp, "missing.mp4").path))
        } finally {
            temp.deleteRecursively()
        }
    }
}
