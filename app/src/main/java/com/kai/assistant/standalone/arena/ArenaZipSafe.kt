package com.kai.assistant.standalone.arena

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Zip-slip hardened extract/pack for filesDir/arena_jobs/.
 * Rejects absolute paths, parent escapes, null bytes, and oversized archives.
 */
object ArenaZipSafe {
    const val MAX_ENTRIES = 2_000
    const val MAX_TOTAL_BYTES = 200_000_000L
    const val MAX_ENTRY_BYTES = 80_000_000L

    fun safeResolve(root: File, name: String): File {
        val raw = name.replace('\\', '/')
        require('\u0000' !in raw) { "Unsafe path" }
        require(!raw.startsWith("/")) { "Unsafe path" }
        require(!Regex("""^[A-Za-z]:""").containsMatchIn(raw)) { "Unsafe path" }
        val parts = raw.split('/').filter { it.isNotEmpty() && it != "." }
        require(parts.none { it == ".." || it.endsWith(":") }) { "Unsafe path" }
        val rootCanon = root.canonicalFile
        val target = parts.fold(rootCanon) { acc, part -> File(acc, part) }.canonicalFile
        require(target.path == rootCanon.path || target.path.startsWith(rootCanon.path + File.separator)) {
            "Path escapes workspace"
        }
        return target
    }

    fun extractZip(zipFile: File, destination: File): List<String> {
        destination.mkdirs()
        val written = mutableListOf<String>()
        var total = 0L
        var count = 0
        ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                count++
                require(count <= MAX_ENTRIES) { "Archive too large" }
                val name = entry.name.replace('\\', '/')
                if (name.isBlank() || name.endsWith("/")) {
                    if (name.isNotBlank()) {
                        safeResolve(destination, name.trimEnd('/')).mkdirs()
                    }
                    zis.closeEntry()
                    continue
                }
                // Symlink bit in external attrs is not reliably available via ZipInputStream;
                // still reject suspicious names.
                require(!name.contains("..")) { "Unsafe path" }
                val target = safeResolve(destination, name)
                target.parentFile?.mkdirs()
                var entryBytes = 0L
                BufferedOutputStream(FileOutputStream(target)).use { out ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = zis.read(buf)
                        if (n <= 0) break
                        entryBytes += n
                        total += n
                        require(entryBytes <= MAX_ENTRY_BYTES) { "Entry too large" }
                        require(total <= MAX_TOTAL_BYTES) { "Archive too large" }
                        out.write(buf, 0, n)
                    }
                }
                written += name
                zis.closeEntry()
            }
        }
        return written
    }

    fun extractZipBytes(bytes: ByteArray, destination: File): List<String> {
        val tmp = File.createTempFile("arena-zip-", ".zip")
        return try {
            tmp.writeBytes(bytes)
            extractZip(tmp, destination)
        } finally {
            tmp.delete()
        }
    }

    fun zipDirectory(sourceDir: File, zipFile: File): File {
        require(sourceDir.isDirectory) { "source must be a directory" }
        zipFile.parentFile?.mkdirs()
        ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zos ->
            sourceDir.walkTopDown().filter { it.isFile }.forEach { file ->
                val rel = file.relativeTo(sourceDir).path.replace('\\', '/')
                // Skip nesting escapes
                safeResolve(sourceDir, rel)
                zos.putNextEntry(ZipEntry(rel))
                FileInputStream(file).use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
        return zipFile
    }

    fun findPreviewDir(root: File): File? {
        val candidates = listOf(
            File(root, "preview/index.html"),
            File(root, "dist/index.html"),
            File(root, "build/index.html"),
            File(root, "index.html"),
        ) + (root.listFiles()?.filter { it.isDirectory }?.flatMap { sub ->
            listOf(File(sub, "dist/index.html"), File(sub, "index.html"), File(sub, "preview/index.html"))
        }.orEmpty())
        return candidates.firstOrNull { it.isFile }?.parentFile
    }

    fun isPathSafe(root: File, name: String): Boolean =
        runCatching { safeResolve(root, name); true }.getOrDefault(false)
}
