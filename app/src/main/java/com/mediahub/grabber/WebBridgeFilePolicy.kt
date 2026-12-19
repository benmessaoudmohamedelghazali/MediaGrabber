package com.mediahub.grabber

import java.io.File

/**
 * Files exposed through the local WebView bridge must be canonical, existing
 * regular files and must match an entry already owned by the app.
 */
internal object WebBridgeFilePolicy {
    fun canonicalFile(path: String): File? {
        if (path.isBlank()) return null
        return runCatching { File(path).canonicalFile.takeIf { it.isFile } }.getOrNull()
    }

    fun isExactMatch(registeredPath: String, candidate: File): Boolean {
        if (registeredPath.isBlank()) return false
        return runCatching { File(registeredPath).canonicalFile == candidate.canonicalFile }.getOrDefault(false)
    }

    fun isChildOf(root: File, candidate: File): Boolean {
        return runCatching {
            val rootPath = root.canonicalPath
            val candidatePath = candidate.canonicalPath
            candidatePath.startsWith(rootPath + File.separator)
        }.getOrDefault(false)
    }
}
