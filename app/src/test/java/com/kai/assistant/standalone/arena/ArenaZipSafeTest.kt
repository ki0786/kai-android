package com.kai.assistant.standalone.arena

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ArenaZipSafeTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun safeResolveRejectsZipSlip() {
        val root = tmp.newFolder("root")
        assertFalse(ArenaZipSafe.isPathSafe(root, "../evil.txt"))
        assertFalse(ArenaZipSafe.isPathSafe(root, "/etc/passwd"))
        assertFalse(ArenaZipSafe.isPathSafe(root, "foo/../../evil"))
        assertTrue(ArenaZipSafe.isPathSafe(root, "preview/index.html"))
    }

    @Test
    fun extractRejectsParentEscapeEntry() {
        val root = tmp.newFolder("dest")
        val zip = File(tmp.root, "evil.zip")
        ZipOutputStream(zip.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("../evil.txt"))
            zos.write("nope".toByteArray())
            zos.closeEntry()
        }
        try {
            ArenaZipSafe.extractZip(zip, root)
            org.junit.Assert.fail("expected unsafe path")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("Unsafe") || e.message!!.contains("escape"))
        }
        assertFalse(File(tmp.root, "evil.txt").exists())
    }

    @Test
    fun extractAndZipRoundTrip() {
        val source = tmp.newFolder("pkg")
        File(source, "preview").mkdirs()
        File(source, "preview/index.html").writeText("<html>ok</html>")
        val zip = File(tmp.root, "out.zip")
        ArenaZipSafe.zipDirectory(source, zip)
        val dest = tmp.newFolder("out")
        val names = ArenaZipSafe.extractZip(zip, dest)
        assertTrue(names.any { it.contains("index.html") })
        assertEquals("<html>ok</html>", File(dest, "preview/index.html").readText())
        assertEquals(File(dest, "preview"), ArenaZipSafe.findPreviewDir(dest))
    }
}
