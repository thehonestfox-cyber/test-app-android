package it.mio.iptv

import android.app.Activity
import android.app.ProgressDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** Controlla l'ultima release GitHub e propone l'aggiornamento. */
object Updater {
    private const val REPO = "thehonestfox-cyber/test-app-android"

    fun check(act: Activity, manual: Boolean = false) {
        thread {
            try {
                val c = URL("https://api.github.com/repos/$REPO/releases/latest")
                    .openConnection() as HttpURLConnection
                c.connectTimeout = 8000
                c.readTimeout = 8000
                c.setRequestProperty("Accept", "application/vnd.github+json")
                val json = JSONObject(c.inputStream.bufferedReader().readText())
                val remote = json.getString("tag_name").removePrefix("build-").toLongOrNull() ?: return@thread
                val local = act.packageManager.getPackageInfo(act.packageName, 0).longVersionCode
                if (remote <= local) {
                    if (manual) act.runOnUiThread {
                        if (!act.isFinishing && !act.isDestroyed) {
                            android.widget.Toast.makeText(act, "Hai già l'ultima versione (build $local)", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                    return@thread
                }
                val assets = json.getJSONArray("assets")
                if (assets.length() == 0) return@thread
                val (apkUrl, expectedSize) = pickApkAsset(assets) ?: return@thread
                val notes = json.optString("body", "").trim()
                // Se il corpo è vuoto o "null", mostra un messaggio predefinito invece di "null"
                val displayNotes = if (notes.isEmpty() || notes == "null") "Nessuna nota di rilascio disponibile." else notes
                act.runOnUiThread { if (!act.isFinishing) ask(act, remote, displayNotes, apkUrl, expectedSize) }
            } catch (_: Exception) {
                if (manual) act.runOnUiThread {
                    if (!act.isFinishing && !act.isDestroyed) {
                        android.widget.Toast.makeText(act, "Impossibile verificare aggiornamenti", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun pickApkAsset(assets: JSONArray): Pair<String, Long>? {
        val is64BitRuntime = android.os.Process.is64Bit()
        val preferredName = if (is64BitRuntime) "pez8.apk" else "pez8_armv7.apk"
        var fallback: Pair<String, Long>? = null
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            val name = a.optString("name", "")
            val url = a.optString("browser_download_url", "")
            val size = a.optLong("size", 0L)
            if (url.isEmpty()) continue
            if (name.equals(preferredName, ignoreCase = true)) return url to size
            if (fallback == null && name.endsWith(".apk", ignoreCase = true)) fallback = url to size
        }
        val first = assets.optJSONObject(0)
        val firstUrl = first?.optString("browser_download_url")?.takeIf { it.isNotEmpty() }
        return fallback ?: (firstUrl?.let { it to first.optLong("size", 0L) })
    }

    private fun ask(act: Activity, build: Long, notes: String, apkUrl: String, expectedSize: Long) {
        if (act.isFinishing || act.isDestroyed) return
        AlertDialog.Builder(act)
            .setTitle("Nuovo aggiornamento")
            .setMessage(if (notes.isNotEmpty()) "Build $build\n\n$notes" else "È disponibile la build $build.")
            .setPositiveButton("Aggiorna") { _, _ -> download(act, apkUrl, expectedSize) }
            .setNegativeButton("Più tardi", null)
            .show()
    }

    private const val PREFS = "updater"
    private const val PENDING = "pending_url"
    private const val PENDING_SIZE = "pending_size"

    /** Se l'utente era andato a concedere il permesso, riparte da solo il download. */
    fun resumePending(act: Activity): Boolean {
        val p = act.getSharedPreferences(PREFS, Activity.MODE_PRIVATE)
        val url = p.getString(PENDING, null) ?: return false
        val expectedSize = p.getLong(PENDING_SIZE, 0L)
        p.edit().remove(PENDING).remove(PENDING_SIZE).apply()
        if (!act.packageManager.canRequestPackageInstalls()) return false
        download(act, url, expectedSize)
        return true
    }

    private fun isValidApkArchive(f: File, expectedSize: Long): Boolean {
        if (!f.exists() || f.length() < 64 * 1024L) return false
        if (expectedSize > 0L && f.length() != expectedSize) return false
        return try {
            java.util.zip.ZipFile(f).use { zip ->
                zip.getEntry("AndroidManifest.xml") != null && zip.getEntry("classes.dex") != null
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun download(act: Activity, apkUrl: String, expectedSize: Long = 0L) {
        if (!act.packageManager.canRequestPackageInstalls()) {
            // serve il permesso "installa app sconosciute" per PEZ8 (una volta sola)
            act.getSharedPreferences(PREFS, Activity.MODE_PRIVATE)
                .edit().putString(PENDING, apkUrl).putLong(PENDING_SIZE, expectedSize).apply()
            act.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${act.packageName}"))
            )
            return
        }
        @Suppress("DEPRECATION")
        val dlg = ProgressDialog(act).apply {
            setMessage("Scarico l'aggiornamento…")
            setCancelable(false)
            show()
        }
        thread {
            val dir = File(act.cacheDir, "updates").apply { mkdirs() }
            val tmp = File(dir, "pez8.apk.part")
            val f = File(dir, "pez8.apk")
            try {
                tmp.delete()
                val c = URL(apkUrl).openConnection() as HttpURLConnection
                c.instanceFollowRedirects = true
                c.connectTimeout = 15000
                c.readTimeout = 45000
                val code = c.responseCode
                if (code !in 200..299) throw IllegalStateException("HTTP $code")
                val headerLen = c.contentLengthLong
                val targetLen = if (expectedSize > 0L) expectedSize else if (headerLen > 0L) headerLen else 0L
                c.inputStream.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                if (!isValidApkArchive(tmp, targetLen)) {
                    tmp.delete()
                    throw IllegalStateException("APK incompleto o corrotto")
                }
                f.delete()
                if (!tmp.renameTo(f)) {
                    tmp.copyTo(f, overwrite = true)
                    tmp.delete()
                }
                act.runOnUiThread {
                    if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                    dlg.dismiss()
                    val uri = FileProvider.getUriForFile(act, "${act.packageName}.fileprovider", f)
                    act.startActivity(
                        Intent(Intent.ACTION_VIEW)
                            .setDataAndType(uri, "application/vnd.android.package-archive")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            } catch (_: Exception) {
                tmp.delete()
                act.runOnUiThread {
                    if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                    dlg.dismiss()
                    AlertDialog.Builder(act).setMessage("Download aggiornamento interrotto o incompleto. Riprova tra poco.")
                        .setPositiveButton("OK", null).show()
                }
            }
        }
    }
}
