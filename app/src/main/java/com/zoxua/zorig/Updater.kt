package com.zoxua.zorig

import android.app.AlertDialog
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.Settings
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Update di dalam aplikasi — permintaan Bos: "gw males download apk nya
 * mulu, jadi di dalam aplikasi nya bikin pemberitahuan update, update
 * jalan di aplikasi nya".
 *
 * Alur: aplikasi mengambil manifest JSON publik, membandingkan
 * versionCode, menawarkan update (tidak memaksa, versi yang ditolak
 * tidak ditawarkan lagi), mengunduh APK dengan progres persen,
 * memverifikasi ukuran + SHA-256 dari manifest, lalu memicu installer
 * Android. File rusak/hash beda tidak pernah dipasang.
 *
 * Manifest: {versionCode, versionName, apkUrl, sha256, sizeBytes, notes}
 * di https://zoxua-rig.pages.dev/update.json (diperbarui tiap rilis).
 */
internal const val UPDATE_MANIFEST_URL = "https://zoxua-rig.pages.dev/update.json"

internal data class UpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val sha256: String,
    val sizeBytes: Long,
    val notes: String
)

internal fun MainActivity.appVersionCode(): Int = try {
    val pi = packageManager.getPackageInfo(packageName, 0)
    if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode.toInt()
    else @Suppress("DEPRECATION") pi.versionCode
} catch (e: Exception) { 0 }

internal fun MainActivity.appVersionName(): String = try {
    packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
} catch (e: Exception) { "?" }

/** Logika perbandingan versi: tawarkan hanya yang lebih baru dari terpasang
 *  dan belum pernah ditolak pengguna untuk versi itu. */
internal fun shouldOfferUpdate(info: UpdateInfo, installedCode: Int, declinedCode: Int): Boolean =
    info.versionCode > installedCode && info.versionCode != declinedCode

private fun fetchManifest(): UpdateInfo {
    val conn = URL(UPDATE_MANIFEST_URL).openConnection() as HttpURLConnection
    conn.connectTimeout = 10000
    conn.readTimeout = 10000
    conn.instanceFollowRedirects = true
    conn.setRequestProperty("User-Agent", "ZoRig-Updater")
    try {
        if (conn.responseCode !in 200..299)
            throw Exception("server menjawab ${conn.responseCode}")
        val text = conn.inputStream.bufferedReader().use { it.readText() }
        val j = JSONObject(text)
        return UpdateInfo(
            versionCode = j.getInt("versionCode"),
            versionName = j.optString("versionName", "?"),
            apkUrl = j.getString("apkUrl"),
            sha256 = j.getString("sha256").lowercase(),
            sizeBytes = j.optLong("sizeBytes", -1),
            notes = j.optString("notes", "")
        )
    } finally {
        conn.disconnect()
    }
}

internal fun MainActivity.checkUpdate(manual: Boolean) {
    // Pengaturan: notifikasi update otomatis bisa dimatikan; manual tetap jalan
    if (!manual && !updateNotifyOn()) return
    Thread {
        try {
            val info = fetchManifest()
            val declined = prefs.getInt("declinedUpdateCode", -1)
            runOnUiThread {
                when {
                    shouldOfferUpdate(info, appVersionCode(), declined) -> offerUpdate(info)
                    manual && info.versionCode > appVersionCode() -> offerUpdate(info) // manual: tetap tawarkan walau pernah ditolak
                    manual -> toast("ZoRig sudah versi terbaru (v${appVersionName()}).")
                }
            }
        } catch (e: Exception) {
            if (manual) runOnUiThread {
                toast("Gagal cek update: ${e.message}. Cek koneksi internet, lalu coba lagi.")
            }
            // cek otomatis gagal = diam, tidak mengganggu
        }
    }.start()
}

private fun MainActivity.offerUpdate(info: UpdateInfo) {
    val sizeMb = if (info.sizeBytes > 0) " (±${info.sizeBytes / 1024 / 1024} MB)" else ""
    val msg = buildString {
        append("ZoRig v${info.versionName} sudah tersedia$sizeMb. Kamu sekarang di v${appVersionName()}.\n")
        if (info.notes.isNotBlank()) append("\nYang baru:\n${info.notes}\n")
        append("\nUnduh dan pasang langsung dari aplikasi ini, tidak perlu download manual.")
    }
    AlertDialog.Builder(this)
        .setTitle("Ada update ZoRig")
        .setMessage(msg)
        .setPositiveButton("Update sekarang") { _, _ -> downloadUpdate(info) }
        .setNegativeButton("Nanti") { _, _ ->
            prefs.edit().putInt("declinedUpdateCode", info.versionCode).apply()
        }
        .show()
}

private fun MainActivity.downloadUpdate(info: UpdateInfo) {
    val dlg = showProgress("Mengunduh update v${info.versionName}")
    Thread {
        try {
            val dir = File(cacheDir, "updates"); dir.mkdirs()
            val out = File(dir, "ZoRig-update.apk")
            val tmp = File(dir, "ZoRig-update.apk.part")
            val conn = URL(info.apkUrl).openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "ZoRig-Updater")
            try {
                if (conn.responseCode !in 200..299)
                    throw Exception("server menjawab ${conn.responseCode}")
                val total = if (info.sizeBytes > 0) info.sizeBytes else conn.contentLengthLong
                var done = 0L
                var lastPct = -1
                conn.inputStream.use { input ->
                    FileOutputStream(tmp).use { output ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            done += n
                            if (total > 0) {
                                val pct = (done * 100 / total).toInt()
                                if (pct != lastPct) {
                                    lastPct = pct
                                    runOnUiThread {
                                        dlg.status.text =
                                            "Mengunduh… $pct% (${done / 1024 / 1024} dari ${total / 1024 / 1024} MB)"
                                    }
                                }
                            }
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }
            // verifikasi ukuran + SHA-256 sebelum apa pun dipasang
            runOnUiThread { dlg.status.text = "Memverifikasi file…" }
            if (info.sizeBytes > 0 && tmp.length() != info.sizeBytes) {
                tmp.delete()
                throw Exception("ukuran file tidak cocok (${tmp.length()} vs ${info.sizeBytes} byte). Unduhan dibatalkan, file tidak dipasang.")
            }
            val digest = MessageDigest.getInstance("SHA-256")
            tmp.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            if (hash != info.sha256) {
                tmp.delete()
                throw Exception("SHA-256 tidak cocok, file mungkin rusak/diubah di jalan. Tidak dipasang.")
            }
            if (out.exists()) out.delete()
            if (!tmp.renameTo(out)) throw Exception("gagal menyiapkan file update.")
            prefs.edit().putString("pendingInstallPath", out.absolutePath).apply()
            runOnUiThread {
                dlg.dialog.dismiss()
                installApk(out)
            }
        } catch (e: Exception) {
            runOnUiThread {
                dlg.dialog.dismiss()
                toast("Update gagal: ${e.message}")
            }
        }
    }.start()
}

internal fun MainActivity.canInstallPackages(): Boolean =
    Build.VERSION.SDK_INT < 26 || packageManager.canRequestPackageInstalls()

internal fun MainActivity.installApk(file: File) {
    if (!canInstallPackages()) {
        AlertDialog.Builder(this)
            .setTitle("Izinkan pasang aplikasi")
            .setMessage(
                "Android butuh izin sekali saja supaya ZoRig bisa memasang update-nya sendiri. " +
                    "Ketuk \"Buka pengaturan\", aktifkan \"Izinkan dari sumber ini\" untuk ZoRig, " +
                    "lalu kembali ke aplikasi — pemasangan lanjut otomatis."
            )
            .setPositiveButton("Buka pengaturan") { _, _ ->
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:$packageName")
                        )
                    )
                } catch (e: Exception) {
                    toast("Tidak bisa membuka pengaturan: ${e.message}")
                }
            }
            .setNegativeButton("Nanti", null)
            .show()
        return
    }
    try {
        // nama file dari file aslinya: update lama (ZoRig-update.apk) yang
        // sudah terunduh sebelum rebrand tetap bisa dipasang
        val uri = Uri.parse("content://com.zoxua.zorig.files/" + file.name)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    } catch (e: Exception) {
        toast("Tidak bisa memulai pemasangan: ${e.message}")
    }
}

/** Setelah kembali dari pengaturan izin install, lanjutkan pemasangan
 *  update yang sudah terunduh & terverifikasi. */
internal fun MainActivity.maybeResumePendingInstall() {
    val path = prefs.getString("pendingInstallPath", null) ?: return
    val f = File(path)
    if (!f.exists()) {
        prefs.edit().remove("pendingInstallPath").apply()
        return
    }
    if (canInstallPackages()) {
        prefs.edit().remove("pendingInstallPath").apply()
        installApk(f)
    }
}

/**
 * Provider file update (pengganti FileProvider androidx, ditulis sendiri
 * supaya tanpa dependensi): hanya melayani file APK update di
 * cacheDir/updates, tidak ada path lain yang bisa dibaca.
 */
class UpdateFileProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val ctx = context ?: throw SecurityException("no context")
        val dir = File(ctx.cacheDir, "updates").canonicalFile
        val name = uri.lastPathSegment ?: throw SecurityException("no file")
        val f = File(dir, name).canonicalFile
        if (f.parentFile != dir || !f.name.endsWith(".apk"))
            throw SecurityException("path tidak diizinkan")
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = "application/vnd.android.package-archive"
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?): Int = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?): Int = 0
}
