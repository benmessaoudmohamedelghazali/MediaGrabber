package com.mediahub.grabber

import java.io.File

/** Executables are installed as native libraries; the ZIPs contain shared libraries only. */
object NativeBinaries {
    fun find(nativeDir: File, name: String): String {
        if (name !in setOf("libffmpeg.so", "libaria2c.so")) return ""
        val file = File(nativeDir, name)
        return if (file.isFile && file.canExecute()) file.absolutePath else ""
    }
}
