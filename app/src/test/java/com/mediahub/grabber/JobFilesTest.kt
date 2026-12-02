package com.mediahub.grabber

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class JobFilesTest {
    @Test fun concurrentJobsGetDifferentWorkspaces() {
        val root = File("/tmp/media")
        assertNotEquals(JobFiles.directory(root, "job-a"), JobFiles.directory(root, "job-b"))
        assertEquals(File(root, "jobs/job-a"), JobFiles.directory(root, "job-a"))
    }
    @Test fun invalidJobIdsCannotEscapeRoot() {
        listOf("", "../other", "a/b", ".", "\\evil").forEach { id ->
            try { JobFiles.directory(File("/tmp/media"), id); fail("Accepted $id") }
            catch (_: IllegalArgumentException) { }
        }
    }
}
