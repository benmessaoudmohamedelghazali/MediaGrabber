package com.mediahub.grabber

import java.io.File

/** Isolates retry cleanup and output discovery by queue job. */
object JobFiles {
    fun directory(root: File, id: String): File {
        require(id.isNotEmpty() && id.all { it.isLetterOrDigit() || it == '-' || it == '_' }) { "Invalid job ID" }
        return File(File(root, "jobs"), id)
    }
}
