package com.kai.assistant.standalone.local

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/**
 * Resumable Wi-Fi downloader for .litertlm weights into filesDir/local_models.
 * Does not embed weights in the APK. HF token is read from encrypted prefs only.
 */
class LocalModelDownloadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val prefs = LocalModelPrefs(applicationContext)
        val manager = LocalModelManager(applicationContext, prefs)
        if (!manager.canStartDownload()) {
            return Result.failure(
                workDataOf(KEY_ERROR to "Insufficient free storage (need 1.5× model size)"),
            )
        }
        val dest = prefs.modelFile(inputData.getString(KEY_SLOT) ?: prefs.activeSlot)
        dest.parentFile?.mkdirs()
        val partial = File(dest.absolutePath + ".partial")
        val url = huggingfaceResolveUrl(prefs.hfRepo, LocalModelPrefs.DEFAULT_MODEL_FILE)
        val client = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()
        val existing = if (partial.exists()) partial.length() else 0L
        val requestBuilder = Request.Builder().url(url)
        val token = prefs.huggingFaceToken
        if (token.isNotBlank()) {
            requestBuilder.header("Authorization", "Bearer $token")
        }
        if (existing > 0) {
            requestBuilder.header("Range", "bytes=$existing-")
        }
        return try {
            client.newCall(requestBuilder.build()).execute().use { response ->
                if (!(response.isSuccessful || response.code == 206)) {
                    return Result.retry()
                }
                val body = response.body ?: return Result.failure(
                    workDataOf(KEY_ERROR to "Empty download body"),
                )
                val total = when {
                    response.code == 206 -> existing + (body.contentLength().takeIf { it >= 0 } ?: 0L)
                    body.contentLength() >= 0 -> body.contentLength()
                    else -> prefs.expectedBytes
                }
                val append = existing > 0 && response.code == 206
                FileOutputStream(partial, append).use { out ->
                    body.byteStream().use { input ->
                        val buf = ByteArray(1024 * 64)
                        var written = existing
                        while (true) {
                            if (isStopped) return Result.retry()
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            written += n
                            val pct = if (total > 0) ((written * 100) / total).toInt() else 0
                            setProgress(workDataOf(KEY_PROGRESS to pct.coerceIn(0, 100)))
                        }
                    }
                }
            }
            if (dest.exists()) dest.delete()
            if (!partial.renameTo(dest)) {
                partial.copyTo(dest, overwrite = true)
                partial.delete()
            }
            manager.verifyFile(dest).getOrElse {
                dest.delete()
                return Result.failure(workDataOf(KEY_ERROR to (it.message ?: "verify failed")))
            }
            Result.success()
        } catch (t: Throwable) {
            Result.retry()
        }
    }

    companion object {
        const val UNIQUE_WORK = "kai_local_model_download"
        const val KEY_SLOT = "slot"
        const val KEY_PROGRESS = "progress"
        const val KEY_ERROR = "error"

        fun huggingfaceResolveUrl(repo: String, fileName: String): String {
            val clean = repo.trim().trim('/')
            return "https://huggingface.co/$clean/resolve/main/$fileName"
        }
    }
}
