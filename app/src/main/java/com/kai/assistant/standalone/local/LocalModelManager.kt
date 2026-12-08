package com.kai.assistant.standalone.local

import android.content.Context
import android.net.Uri
import android.os.StatFs
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import kotlin.math.ceil

enum class LocalModelStatus {
    NOT_DOWNLOADED,
    DOWNLOADING,
    READY,
    LOADED,
    UNLOADED,
    ERROR,
}

data class LocalModelSnapshot(
    val status: LocalModelStatus,
    val path: String?,
    val bytesOnDisk: Long,
    val expectedBytes: Long,
    val freeBytes: Long,
    val storageBlocked: Boolean,
    val progressPercent: Int,
    val message: String,
)

/**
 * Download / import / delete .litertlm weights under filesDir/local_models.
 * Never bundles multi-GB weights into the APK.
 */
class LocalModelManager(
    context: Context,
    private val prefs: LocalModelPrefs = LocalModelPrefs(context),
) {
    private val appContext = context.applicationContext

    fun snapshot(
        loaded: Boolean = false,
        progressPercent: Int = 0,
        downloading: Boolean = false,
        error: String? = null,
    ): LocalModelSnapshot {
        val file = prefs.modelFile()
        val bytes = if (file.exists()) file.length() else 0L
        val free = freeBytes(prefs.modelsDir())
        val expected = prefs.expectedBytes.coerceAtLeast(1L)
        val need = storageRequiredBytes(expected)
        val blocked = free < need && !file.exists()
        val status = when {
            error != null -> LocalModelStatus.ERROR
            downloading -> LocalModelStatus.DOWNLOADING
            !file.exists() || bytes < expected * 0.95 -> LocalModelStatus.NOT_DOWNLOADED
            loaded -> LocalModelStatus.LOADED
            else -> LocalModelStatus.READY
        }
        val displayStatus = when {
            status == LocalModelStatus.READY && !loaded -> LocalModelStatus.UNLOADED
            else -> status
        }
        return LocalModelSnapshot(
            status = displayStatus,
            path = file.takeIf { it.exists() }?.absolutePath,
            bytesOnDisk = bytes,
            expectedBytes = expected,
            freeBytes = free,
            storageBlocked = blocked,
            progressPercent = progressPercent.coerceIn(0, 100),
            message = when {
                blocked -> "Need ~${formatGb(need)} free (1.5× model). Free storage, then retry."
                error != null -> error
                displayStatus == LocalModelStatus.NOT_DOWNLOADED -> "Not downloaded"
                displayStatus == LocalModelStatus.LOADED -> "Loaded"
                displayStatus == LocalModelStatus.UNLOADED -> "Unloaded"
                displayStatus == LocalModelStatus.DOWNLOADING -> "Downloading $progressPercent%"
                else -> "Ready"
            },
        )
    }

    fun canStartDownload(): Boolean {
        val expected = prefs.expectedBytes.coerceAtLeast(1L)
        return freeBytes(prefs.modelsDir()) >= storageRequiredBytes(expected)
    }

    fun enqueueWifiDownload() {
        if (!canStartDownload()) return
        val request = OneTimeWorkRequestBuilder<LocalModelDownloadWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.UNMETERED)
                    .build(),
            )
            .setInputData(
                workDataOf(
                    LocalModelDownloadWorker.KEY_SLOT to prefs.activeSlot,
                ),
            )
            .build()
        WorkManager.getInstance(appContext).enqueueUniqueWork(
            LocalModelDownloadWorker.UNIQUE_WORK,
            ExistingWorkPolicy.KEEP,
            request,
        )
    }

    fun cancelDownload() {
        WorkManager.getInstance(appContext).cancelUniqueWork(LocalModelDownloadWorker.UNIQUE_WORK)
    }

    fun importLocalFile(uri: Uri): Result<File> = runCatching {
        val dest = prefs.modelFile()
        dest.parentFile?.mkdirs()
        appContext.contentResolver.openInputStream(uri).use { input ->
            requireNotNull(input) { "Could not open selected file" }
            dest.outputStream().use { output -> input.copyTo(output) }
        }
        verifyFile(dest).getOrThrow()
        dest
    }

    fun deleteModel(slot: String = prefs.activeSlot): Boolean {
        val file = prefs.modelFile(slot)
        return if (file.exists()) file.delete() else true
    }

    fun verifyFile(file: File = prefs.modelFile()): Result<File> {
        if (!file.exists()) return Result.failure(IllegalStateException("Model file missing"))
        val expected = prefs.expectedBytes
        if (expected > 0 && file.length() < expected * 0.90) {
            return Result.failure(
                IllegalStateException(
                    "Model size ${file.length()} is below expected $expected",
                ),
            )
        }
        val wantSha = prefs.expectedSha256
        if (wantSha.isNotBlank()) {
            val got = sha256(file)
            if (!got.equals(wantSha, ignoreCase = true)) {
                return Result.failure(IllegalStateException("SHA-256 mismatch"))
            }
        }
        return Result.success(file)
    }

    companion object {
        fun storageRequiredBytes(modelBytes: Long): Long =
            ceil(modelBytes * 1.5).toLong()

        fun freeBytes(dir: File): Long = try {
            val stat = StatFs(dir.absolutePath)
            stat.availableBlocksLong * stat.blockSizeLong
        } catch (_: Exception) {
            0L
        }

        fun formatGb(bytes: Long): String =
            String.format("%.1f GB", bytes / 1_000_000_000.0)

        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buf = ByteArray(1024 * 256)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    digest.update(buf, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
