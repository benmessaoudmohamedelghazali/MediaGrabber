package com.mediahub.grabber

/** New catalog records use exact job-relative paths; older releases have filenames only. */
object PublicationRecovery {
    fun published(entries: List<SavedMedia>, path: String): Boolean = entries.any {
        if (it.sourcePath.isNotEmpty()) it.sourcePath == path else it.name == path.substringAfterLast('/')
    }
}
