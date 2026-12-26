package com.zoxua.zorig

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

class MainActivity : Activity() {
    lateinit var prefs: SharedPreferences
    private lateinit var web: WebView

    fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    fun updateNotifyOn(): Boolean = prefs.getBoolean("updateNotify", true)

    class ProgressHandle(val dialog: AlertDialog, val status: TextView)
    fun showProgress(title: String): ProgressHandle {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 40, 60, 20)
        }
        val status = TextView(this).apply { text = "Menyiapkan…" }
        layout.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
        })
        layout.addView(status)
        val dlg = AlertDialog.Builder(this).setTitle(title).setView(layout)
            .setCancelable(false).show()
        return ProgressHandle(dlg, status)
    }

    inner class Bridge {
        @JavascriptInterface
        fun checkUpdate() = runOnUiThread { checkUpdate(manual = true) }

        @JavascriptInterface
        fun saveFile(name: String, mime: String, base64: String) {
            Thread {
                try {
                    val bytes = Base64.decode(base64, Base64.DEFAULT)
                    if (Build.VERSION.SDK_INT >= 29) {
                        val values = ContentValues().apply {
                            put(MediaStore.Downloads.DISPLAY_NAME, name)
                            put(MediaStore.Downloads.MIME_TYPE, mime)
                            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                        }
                        val uri = contentResolver.insert(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                            ?: throw Exception("gagal membuat file")
                        contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    } else {
                        val dir = Environment.getExternalStoragePublicDirectory(
                            Environment.DIRECTORY_DOWNLOADS)
                        dir.mkdirs()
                        FileOutputStream(File(dir, name)).use { it.write(bytes) }
                    }
                    runOnUiThread { toast("Tersimpan di Download: $name") }
                } catch (e: Exception) {
                    runOnUiThread { toast("Gagal menyimpan: ${e.message}") }
                }
            }.start()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("zorig", MODE_PRIVATE)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        web = WebView(this)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            mediaPlaybackRequiresUserGesture = false
        }
        web.addJavascriptInterface(Bridge(), "AndroidBridge")
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView, request: WebResourceRequest
            ): WebResourceResponse? {
                val url = request.url.toString()
                return when {
                    url.startsWith("https://appassets/index.html") ->
                        WebResourceResponse("text/html", "utf-8",
                            assets.open("www/index.html"))
                    url.startsWith("https://appassets/pack.zip") ->
                        WebResourceResponse("application/zip", null, packStream())
                    else -> null
                }
            }
        }
        setContentView(web)
        web.loadUrl("https://appassets/index.html")
        checkUpdate(manual = false)
    }

    // Pack asset disimpan sekali di penyimpanan internal supaya update
    // berikutnya cukup APK inti kecil tanpa pack 42 MB.
    private fun packStream(): java.io.InputStream {
        val stored = File(filesDir, "pack.zip")
        if (!stored.exists() || stored.length() == 0L) {
            try {
                assets.open("pack.zip").use { input ->
                    stored.outputStream().use { input.copyTo(it) }
                }
            } catch (e: Exception) {
                // APK inti tanpa pack: pakai salinan tersimpan bila ada.
                if (!stored.exists()) throw e
            }
        }
        return if (stored.exists() && stored.length() > 0) FileInputStream(stored)
        else assets.open("pack.zip")
    }

    override fun onResume() {
        super.onResume()
        if (::prefs.isInitialized) maybeResumePendingInstall()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }
}
