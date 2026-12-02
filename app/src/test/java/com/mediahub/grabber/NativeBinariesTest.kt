package com.mediahub.grabber

import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class NativeBinariesTest {
    @Test fun findsActualInstalledNamesOnlyWhenExecutable() {
        val root = Files.createTempDirectory("native-bins").toFile()
        try {
            assertEquals("", NativeBinaries.find(root, "libaria2c.so"))
            val exe = root.resolve("libaria2c.so").apply { writeText("binary"); setExecutable(true) }
            assertEquals(exe.absolutePath, NativeBinaries.find(root, "libaria2c.so"))
            assertEquals("", NativeBinaries.find(root, "../libaria2c.so"))
            assertEquals("", NativeBinaries.find(root, "libffmpeg.so"))
        } finally { root.deleteRecursively() }
    }
}
