package com.mediahub.grabber

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.io.File

class PublicationPolicyTest {
    @Test fun direct_intermediates_and_control_files_are_never_publication_candidates() {
        val root = Files.createTempDirectory("direct-workspace").toFile()
        try {
            for (name in listOf(".direct/video.mp4", ".direct/audio.m4a", ".direct/final.mp4", ".direct/video.mp4.done",
                    ".direct/.identity", "video.mp4.aria2", "video.mp4.part", "job.ytdl", "copy.tmp")) {
                val f = File(root, name); f.parentFile.mkdirs(); f.writeText("not-final")
                assertFalse(name, JobFiles.publishable(root, f))
            }
            val completed = File(root, "Final.mp4").apply { writeText("complete") }
            assertTrue(JobFiles.publishable(root, completed))
        } finally { root.deleteRecursively() }
    }
}
