package com.kai.assistant.standalone.arena

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.content.FileProvider
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import java.io.File

/**
 * Offline playable preview via WebViewAssetLoader over filesDir/arena_jobs/<job>/preview.
 * Also supports Mode A live arena.ai WebView when EXTRA_ARENA_URL is set.
 */
class ArenaPreviewActivity : ComponentActivity() {
    private lateinit var webView: WebView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val jobPath = intent.getStringExtra(EXTRA_JOB_DIR).orEmpty()
        val arenaUrl = intent.getStringExtra(EXTRA_ARENA_URL).orEmpty()
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "Arena Preview" }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 16, 16, 16)
        }
        val titleView = TextView(this).apply {
            text = title
            textSize = 18f
        }
        val shareBtn = Button(this).apply { text = "Share / Save" }
        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        }
        root.addView(titleView)
        root.addView(shareBtn)
        root.addView(webView)
        setContentView(root)

        if (arenaUrl.isNotBlank()) {
            webView.webViewClient = WebViewClient()
            webView.webChromeClient = WebChromeClient()
            webView.loadUrl(arenaUrl)
            shareBtn.setOnClickListener {
                shareText(arenaUrl, "Arena.ai link")
            }
            return
        }

        val jobDir = File(jobPath)
        if (!jobDir.isDirectory) {
            Toast.makeText(this, "Job folder missing", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val previewDir = when {
            File(jobDir, "preview/index.html").isFile -> File(jobDir, "preview")
            else -> ArenaZipSafe.findPreviewDir(jobDir)
        }
        if (previewDir == null || !File(previewDir, "index.html").isFile) {
            Toast.makeText(this, "No preview/index.html", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler(
                "/preview/",
                WebViewAssetLoader.InternalStoragePathHandler(this, previewDir),
            )
            .build()

        webView.webViewClient = object : WebViewClientCompat() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ) = assetLoader.shouldInterceptRequest(request.url)
        }
        webView.webChromeClient = WebChromeClient()
        webView.loadUrl("https://appassets.androidplatform.net/preview/index.html")

        shareBtn.setOnClickListener {
            shareJobArtifacts(jobDir, previewDir)
        }
    }

    private fun shareJobArtifacts(jobDir: File, previewDir: File) {
        val candidates = listOf(
            File(jobDir, "package.zip"),
            File(previewDir, "index.html"),
            File(jobDir, "response.md"),
            File(jobDir, "report.md"),
        ) + (jobDir.listFiles()?.filter {
            it.isFile && it.extension.lowercase() in setOf("mp4", "png", "jpg", "jpeg", "webp", "gif")
        }.orEmpty())

        val file = candidates.firstOrNull { it.isFile }
        if (file == null) {
            Toast.makeText(this, "Nothing to share", Toast.LENGTH_SHORT).show()
            return
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val mime = when (file.extension.lowercase()) {
            "html", "htm" -> "text/html"
            "md" -> "text/markdown"
            "zip" -> "application/zip"
            "mp4" -> "video/mp4"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            else -> "application/octet-stream"
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Share Arena artifact"))
    }

    private fun shareText(text: String, subject: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(intent, subject))
    }

    override fun onDestroy() {
        webView.destroy()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_JOB_DIR = "job_dir"
        const val EXTRA_ARENA_URL = "arena_url"
        const val EXTRA_TITLE = "title"

        fun intentOffline(context: Context, jobDir: File, title: String): Intent =
            Intent(context, ArenaPreviewActivity::class.java).apply {
                putExtra(EXTRA_JOB_DIR, jobDir.absolutePath)
                putExtra(EXTRA_TITLE, title)
            }

        fun intentArenaAi(context: Context, url: String, title: String): Intent =
            Intent(context, ArenaPreviewActivity::class.java).apply {
                putExtra(EXTRA_ARENA_URL, url)
                putExtra(EXTRA_TITLE, title)
            }
    }
}
