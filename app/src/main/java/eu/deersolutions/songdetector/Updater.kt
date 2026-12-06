package eu.deersolutions.songdetector

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Kontrola nové verze na GitHub Releases. Volá se jen při otevření aplikace uživatelem, ne na pozadí.
 * Posílá se jen běžný dotaz na veřejné API GitHubu, žádná data o uživateli.
 */
object Updater {
    private const val TAG = "SongDetector"

    fun enabled(ctx: Context) =
        ctx.getSharedPreferences("detector", Context.MODE_PRIVATE).getBoolean("checkUpdates", true)

    fun setEnabled(ctx: Context, on: Boolean) =
        ctx.getSharedPreferences("detector", Context.MODE_PRIVATE).edit().putBoolean("checkUpdates", on).apply()

    class Release(val version: String, val apkUrl: String, val apkName: String, val notes: String)

    /** Nejnovější vydání, nebo null (bez internetu, chyba, žádné APK). Volat mimo hlavní vlákno. */
    fun latest(): Release? = try {
        val c = URL("https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest")
            .openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 8000
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("User-Agent", "SongDetector-Android")
        try {
            if (c.responseCode != 200) null
            else {
                val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                val assets = j.getJSONArray("assets")
                var url: String? = null; var name = ""
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.getString("name").endsWith(".apk")) {
                        url = a.getString("browser_download_url"); name = a.getString("name"); break
                    }
                }
                url?.let { Release(j.getString("tag_name").removePrefix("v"), it, name, j.optString("body", "")) }
            }
        } finally { c.disconnect() }
    } catch (e: Exception) {
        Log.w(TAG, "kontrola aktualizace selhala: $e"); null
    }

    /** true, když je [remote] vyšší než [local] (porovnání po číslech: 1.10.0 > 1.9.2). */
    fun isNewer(remote: String, local: String): Boolean {
        val r = remote.split('.', '-').map { it.toIntOrNull() ?: 0 }
        val l = local.split('.', '-').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(r.size, l.size)) {
            val a = r.getOrElse(i) { 0 }; val b = l.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    /** Stáhne APK do Stažených souborů; po dokončení ho systémové oznámení nabídne k instalaci. */
    fun download(ctx: Context, rel: Release): Long {
        val req = DownloadManager.Request(Uri.parse(rel.apkUrl))
            .setTitle("Song Detector ${rel.version}")
            .setDescription(ctx.getString(R.string.update_dl_desc))
            .setMimeType("application/vnd.android.package-archive")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, rel.apkName)
        return ctx.getSystemService(DownloadManager::class.java).enqueue(req)
    }
}
