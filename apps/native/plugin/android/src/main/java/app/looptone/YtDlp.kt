// yt-dlp on Android comes from youtubedl-android, which brings Python and QuickJS. The server starts
// it itself, the way that library does.
package app.looptone

import android.content.Context
import app.tauri.plugin.JSObject
import com.yausername.youtubedl_android.YoutubeDL
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

object YtDlp {
    /** Says what the newest yt-dlp is. */
    private const val LATEST = "https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest"

    /** Unpack yt-dlp and update it. Answers with how to start it (plugin/src/lib.rs, YtDlp). */
    fun prepare(context: Context): JSObject {
        // youtubedl-android unpacks Python and copies its yt-dlp on first use.
        YoutubeDL.getInstance().init(context)
        update(context)
        val libs = File(context.applicationInfo.nativeLibraryDir)
        val home = File(context.noBackupFilesDir, "youtubedl-android")
        val python = File(home, "packages/python/usr")
        val answer = JSObject()
        answer.put("path", File(libs, "libpython.so").absolutePath)
        // The same command youtubedl-android's own execute() runs, with a cache folder instead of
        // --no-cache-dir, so yt-dlp keeps what it learns about YouTube's player.
        answer.put(
            "firstArgs",
            JSONArray()
                .put(File(home, "yt-dlp/yt-dlp").absolutePath)
                .put("--cache-dir").put(File(context.cacheDir, "yt-dlp").absolutePath)
                .put("--js-runtimes").put("quickjs:" + File(libs, "libqjs.so").absolutePath),
        )
        answer.put(
            "env",
            JSONObject()
                .put("LD_LIBRARY_PATH", File(python, "lib").absolutePath)
                .put("SSL_CERT_FILE", File(python, "etc/tls/cert.pem").absolutePath)
                .put("PYTHONHOME", python.absolutePath)
                .put("HOME", python.absolutePath)
                .put("TMPDIR", context.cacheDir.absolutePath)
                .put("PATH", (System.getenv("PATH") ?: "") + ":" + libs.absolutePath),
        )
        return answer
    }

    /**
     * YouTube changes how it streams often, and an old yt-dlp gets links that YouTube cuts off
     * after the first part of a song. So the app's yt-dlp is updated before the server may use it:
     * at most once a day, and again after the app itself is updated, which can bring back the older
     * yt-dlp it ships with. When the update fails, as offline, the yt-dlp there is stays.
     */
    private fun update(context: Context) {
        val prefs = context.getSharedPreferences("looptone", Context.MODE_PRIVATE)
        val installed = installed(context)
        val checked = prefs.getLong("ytDlpChecked", 0)
        val fresh = System.currentTimeMillis() - checked < 24 * 60 * 60 * 1000
        if (fresh && prefs.getLong("ytDlpCheckedInstall", 0) == installed) return
        try {
            val program = File(context.noBackupFilesDir, "youtubedl-android/yt-dlp/yt-dlp")
            val renewed = renew(program, LATEST)
            System.err.println("yt-dlp update: ${if (renewed) "done" else "already the newest"}")
            prefs.edit()
                .putLong("ytDlpChecked", System.currentTimeMillis())
                .putLong("ytDlpCheckedInstall", installed)
                .apply()
        } catch (e: Exception) {
            System.err.println("yt-dlp update failed, keeping the one there is: $e")
        }
    }

    /**
     * Put the newest yt-dlp in place of `program`, unless it is that one already. youtubedl-android's
     * own update runs whatever it downloads; this keeps only a file with the fingerprint GitHub gives,
     * as the desktop app does (server/src/toolbox.rs). The old file stays until the new one is whole.
     */
    internal fun renew(program: File, latest: String): Boolean {
        val release = JSONObject(open(latest).use { it.readBytes().decodeToString() })
        val assets = release.getJSONArray("assets")
        val asset = (0 until assets.length()).map(assets::getJSONObject)
            .firstOrNull { it.getString("name") == "yt-dlp" }
            ?: throw IOException("the release has no yt-dlp")
        val digest = asset.optString("digest")
        if (!digest.startsWith("sha256:")) throw IOException("GitHub gives no fingerprint")
        val wanted = digest.removePrefix("sha256:")
        if (program.isFile && program.inputStream().use { sha256(it) } == wanted) return false

        val arriving = File(program.path + ".part")
        try {
            val got = open(asset.getString("browser_download_url")).use { from ->
                arriving.outputStream().use { sha256(from, it) }
            }
            if (got != wanted) throw IOException("the download isn't the expected file")
            if (!arriving.renameTo(program)) throw IOException("the new file can't be put in place")
        } finally {
            arriving.delete()
        }
        return true
    }

    private fun open(url: String): InputStream {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 10_000
        return connection.inputStream
    }

    /** The fingerprint of all that `from` gives, which is copied to `into` on the way. */
    private fun sha256(from: InputStream, into: OutputStream? = null): String {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = from.read(buffer)
            if (read < 0) break
            hash.update(buffer, 0, read)
            into?.write(buffer, 0, read)
        }
        return hash.digest().joinToString("") { "%02x".format(it) }
    }
}
