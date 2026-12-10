package lt.strikkz.phevmonitor

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * In-app updates from the GitHub "Releases" page of strikkz/phev-monitor. Each build is published there
 * as tag v0.1.N with the APK attached; N is also the app's versionCode, so a higher N is a newer version.
 */
object Updater {

    private const val RELEASES_URL = "https://api.github.com/repos/strikkz/phev-monitor/releases?per_page=20"
    private const val CHECK_EVERY_MS = 6 * 60 * 60_000L

    data class Change(val name: String, val notes: String)
    data class Update(val code: Long, val name: String, val apkUrl: String, val changes: List<Change>)

    var available by mutableStateOf<Update?>(null)
        private set
    var checking by mutableStateOf(false)
        private set
    var checked by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    /** 0..1 while downloading, null otherwise. */
    var progress by mutableStateOf<Float?>(null)
        private set
    var needsPermission by mutableStateOf(false)
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    fun installedCode(ctx: Context): Long {
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
    }

    fun installedName(ctx: Context): String = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""

    /** Checks now, or only when the last check was long ago ([force] = false, e.g. when the app opens). */
    fun check(ctx: Context, force: Boolean = true) {
        val app = ctx.applicationContext
        val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (!force && checked && System.currentTimeMillis() - prefs.getLong("update_checked", 0) < CHECK_EVERY_MS) return
        if (job?.isActive == true) return
        job = scope.launch {
            checking = true; failed = false
            val result = withContext(Dispatchers.IO) { runCatching { load(installedCode(app)) } }
            checking = false
            result.onSuccess {
                available = it
                checked = true
                prefs.edit().putLong("update_checked", System.currentTimeMillis()).apply()
            }.onFailure { failed = true }
        }
    }

    /** Newest release above [mine], with the notes of every release in between; null if none. */
    private fun load(mine: Long): Update? {
        val text = get(RELEASES_URL) ?: error("no answer")
        val arr = JSONArray(text)
        val newer = ArrayList<Pair<Long, Update>>()
        for (i in 0 until arr.length()) {
            val r = arr.getJSONObject(i)
            if (r.optBoolean("draft") || r.optBoolean("prerelease")) continue
            val code = codeOf(r.optString("tag_name")) ?: continue
            if (code <= mine) continue
            val assets = r.optJSONArray("assets") ?: continue
            val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { it.optString("name").endsWith(".apk") }
                ?.optString("browser_download_url") ?: continue
            val name = r.optString("name").ifBlank { r.optString("tag_name") }
            val body = if (r.isNull("body")) "" else r.optString("body").trim()
            newer += code to Update(code, name, apk, listOf(Change(name, body)))
        }
        if (newer.isEmpty()) return null
        val sorted = newer.sortedByDescending { it.first }
        val top = sorted.first().second
        return top.copy(changes = sorted.flatMap { it.second.changes }.filter { it.notes.isNotBlank() })
    }

    /** "v0.1.12" -> 12 */
    fun codeOf(tag: String): Long? = tag.substringAfterLast('.').toLongOrNull()

    /** Downloads the new version and opens Android's installer for it. */
    fun downloadAndInstall(ctx: Context) {
        val u = available ?: return
        val app = ctx.applicationContext
        if (!app.packageManager.canRequestPackageInstalls()) {
            // Android asks once: allow PHEV Monitor to install apps. Then tap "Update" again.
            needsPermission = true
            app.startActivity(
                Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + app.packageName))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return
        }
        needsPermission = false
        if (job?.isActive == true) return
        job = scope.launch {
            progress = 0f; failed = false
            val file = withContext(Dispatchers.IO) { runCatching { download(app, u.apkUrl) }.getOrNull() }
            progress = null
            if (file == null) { failed = true; return@launch }
            val uri = FileProvider.getUriForFile(app, app.packageName + ".files", file)
            app.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    private suspend fun download(ctx: Context, url: String): File {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val out = File(dir, "phev-monitor.apk")
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.instanceFollowRedirects = true
        try {
            check(conn.responseCode == 200) { "HTTP ${conn.responseCode}" }
            val total = conn.contentLengthLong
            var done = 0L
            conn.inputStream.use { input ->
                out.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    var lastShown = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        done += n
                        if (total > 0 && done - lastShown > 256 * 1024) {
                            lastShown = done
                            val f = done.toFloat() / total
                            withContext(Dispatchers.Main) { progress = f }
                        }
                    }
                }
            }
            check(total <= 0 || done == total) { "incomplete" }
        } finally {
            conn.disconnect()
        }
        return out
    }

    private fun get(url: String): String? {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 15_000
        conn.useCaches = false
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        return try {
            if (conn.responseCode == 200) conn.inputStream.bufferedReader().use { it.readText() } else null
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }
}
