package com.ilkim.metaldedektor

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * GitHub Releases üzerinden kendini güncelleme.
 *
 * Her derlemede CI, "v<sayı>" etiketli bir sürüm ve içinde .apk yayınlar.
 * Uygulama açılışta en son sürümü sorar; sayı kendi versionCode'undan büyükse
 * indirir ve Android kurulum ekranını açar (Android güvenlik gereği son onayı kullanıcı verir).
 */
class Updater(private val activity: Activity, private val onStatus: (String) -> Unit) {

    private val main = Handler(Looper.getMainLooper())
    private var busy = false

    data class Release(val code: Int, val name: String, val notes: String, val apkUrl: String)

    fun check(manual: Boolean = false) {
        if (busy) return
        busy = true
        if (manual) onStatus("Güncelleme kontrol ediliyor…")
        Thread {
            try {
                val rel = fetchLatest()
                main.post {
                    busy = false
                    when {
                        rel == null -> if (manual) onStatus("Sürüm bilgisi bulunamadı.")
                        rel.code > BuildConfig.VERSION_CODE -> ask(rel)
                        else -> if (manual) onStatus("Güncel sürümdesin (${BuildConfig.VERSION_NAME}).")
                    }
                }
            } catch (e: Exception) {
                main.post { busy = false; if (manual) onStatus("Kontrol edilemedi: ${e.message}") }
            }
        }.start()
    }

    private fun fetchLatest(): Release? {
        val conn = (URL("https://api.github.com/repos/${BuildConfig.GITHUB_REPO}/releases/latest")
            .openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000; readTimeout = 10000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "MetalDedektoru")
        }
        try {
            if (conn.responseCode != 200) return null
            val json = JSONObject(conn.inputStream.bufferedReader().readText())
            val code = json.optString("tag_name").removePrefix("v").toIntOrNull() ?: return null
            val assets = json.optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").endsWith(".apk")) {
                    return Release(code, json.optString("name", "v$code"),
                        json.optString("body", ""), a.getString("browser_download_url"))
                }
            }
            return null
        } finally { conn.disconnect() }
    }

    private fun ask(rel: Release) {
        if (activity.isFinishing || activity.isDestroyed) return
        AlertDialog.Builder(activity)
            .setTitle("Yeni sürüm: ${rel.name}")
            .setMessage(rel.notes.ifBlank { "Yeni bir sürüm hazır." }.take(1200))
            .setPositiveButton("Güncelle") { _, _ -> download(rel) }
            .setNegativeButton("Sonra", null)
            .show()
    }

    private fun download(rel: Release) {
        onStatus("İndiriliyor… %0")
        Thread {
            try {
                val dir = File(activity.cacheDir, "updates").apply { mkdirs() }
                dir.listFiles()?.forEach { it.delete() }
                val out = File(dir, "metal-dedektoru-${rel.code}.apk")
                var url = URL(rel.apkUrl)
                lateinit var conn: HttpURLConnection
                // GitHub indirmeleri başka bir sunucuya yönlendirir
                var hops = 0
                while (true) {
                    conn = url.openConnection() as HttpURLConnection
                    conn.instanceFollowRedirects = false
                    conn.connectTimeout = 15000; conn.readTimeout = 30000
                    conn.setRequestProperty("User-Agent", "MetalDedektoru")
                    val rc = conn.responseCode
                    val loc = conn.getHeaderField("Location")
                    if (rc in 300..399 && loc != null && hops++ < 5) {
                        url = URL(url, loc); conn.disconnect(); continue
                    }
                    if (rc != 200) throw Exception("HTTP $rc")
                    break
                }
                val total = conn.contentLengthLong
                conn.inputStream.use { input ->
                    out.outputStream().use { output ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L; var lastPct = -1
                        while (true) {
                            val n = input.read(buf); if (n < 0) break
                            output.write(buf, 0, n); done += n
                            if (total > 0) {
                                val pct = (done * 100 / total).toInt()
                                if (pct != lastPct) { lastPct = pct; main.post { onStatus("İndiriliyor… %$pct") } }
                            }
                        }
                    }
                }
                conn.disconnect()
                main.post { onStatus("İndirildi. Kurulum açılıyor…"); install(out) }
            } catch (e: Exception) {
                main.post { onStatus("İndirme başarısız: ${e.message}") }
            }
        }.start()
    }

    private var pending: File? = null

    private fun install(apk: File) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            pending = apk
            AlertDialog.Builder(activity)
                .setTitle("İzin gerekli")
                .setMessage("Güncellemeyi kurabilmek için bu uygulamaya \"Bilinmeyen uygulamaları yükle\" izni ver, sonra geri dön.")
                .setPositiveButton("Ayarları aç") { _, _ ->
                    activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${activity.packageName}")))
                }
                .setNegativeButton("İptal", null)
                .show()
            return
        }
        try {
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", apk)
            activity.startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } catch (e: Exception) {
            onStatus("Kurulum açılamadı: ${e.message}")
        }
    }

    /** Ayarlardan izin verilip dönülünce bekleyen kurulumu sürdür. */
    fun onResume() {
        val apk = pending ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            activity.packageManager.canRequestPackageInstalls()
        ) { pending = null; install(apk) }
    }
}
