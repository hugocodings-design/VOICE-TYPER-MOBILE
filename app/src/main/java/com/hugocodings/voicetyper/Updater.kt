package com.hugocodings.voicetyper

import android.content.Context
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import android.view.accessibility.AccessibilityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * « Mises à jour »: install the official version or the test version straight from the phone, without the PC.
 * Both are GitHub releases of this public repo, built by CI with the same fixed key: the official one = latest
 * release (`vX.Y.Z`), the test one = pre-release `test` (rolling, rebuilt at every branch push, app « Voice Typer
 * (test) », applicationId …mobile.test, installed BESIDE the official app). The APK is downloaded to the app's cache
 * and installed through an Android install session (the user confirms). Only github.com is contacted; nothing is sent.
 */
object Updater {
    private const val API = "https://api.github.com/repos/hugocodings-design/VOICE-TYPER-MOBILE/releases"
    const val OFFICIAL_ID = "com.hugocodings.voicetyper.mobile"
    const val TEST_ID = "com.hugocodings.voicetyper.mobile.test"

    val isTestBuild: Boolean get() = BuildConfig.CHANNEL == "beta"

    data class Release(
        val test: Boolean,
        val name: String,          // "0.11.0" or "test 123"
        val versionCode: Long?,    // test builds: from the notes (« versionCode: N »)
        val notes: String,
        val apkUrl: String,
    )

    /** The installed version of the official / test app, or null if not installed. */
    fun installed(context: Context, test: Boolean): Pair<String, Long>? = runCatching {
        val info = context.packageManager.getPackageInfo(if (test) TEST_ID else OFFICIAL_ID, 0)
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
        (info.versionName ?: "?") to code
    }.getOrNull()

    suspend fun latest(test: Boolean): Release? = withContext(Dispatchers.IO) {
        val conn = URL(if (test) "$API/tags/test" else "$API/latest").openConnection() as HttpURLConnection
        conn.connectTimeout = 8000; conn.readTimeout = 10_000
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.setRequestProperty("User-Agent", "VoiceTyperMobile")
        try {
            when (val status = conn.responseCode) {
                404 -> return@withContext null
                in 200..299 -> Unit
                403, 429 -> throw IOException("GitHub limite les vérifications : réessayez dans quelques minutes")
                else -> throw IOException("GitHub a répondu $status")
            }
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val assets = json.optJSONArray("assets") ?: return@withContext null
            val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { it.optString("name").endsWith(".apk") } ?: return@withContext null
            val notes = json.optString("body")
            val code = Regex("versionCode:\\s*(\\d+)").find(notes)?.groupValues?.get(1)?.toLongOrNull()
            val tag = json.optString("tag_name")
            Release(test, if (test) "test ${code?.minus(100_000) ?: "?"}" else tag.removePrefix("v"), code,
                notes, apk.getString("browser_download_url"))
        } catch (e: IOException) {
            throw IOException(e.message ?: "pas de réseau ?")
        } finally {
            conn.disconnect()
        }
    }

    /** Is [r] newer than what is installed (or not installed at all)? */
    fun isNewer(context: Context, r: Release): Boolean {
        val (name, code) = installed(context, r.test) ?: return true
        if (r.test) return (r.versionCode ?: 0) > code
        return compareVersions(r.name, name.substringBefore("-")) > 0
    }

    fun compareVersions(a: String, b: String): Int {
        val x = a.split(".").map { it.toIntOrNull() ?: 0 }
        val y = b.split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d
        }
        return 0
    }

    suspend fun download(context: Context, r: Release, progress: (Int) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val file = File(dir, if (r.test) "VoiceTyperMobile-test.apk" else "VoiceTyperMobile-${r.name}.apk")
        val conn = URL(r.apkUrl).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000; conn.readTimeout = 30_000
        conn.setRequestProperty("User-Agent", "VoiceTyperMobile")
        try {
            if (conn.responseCode !in 200..299) throw IOException("téléchargement refusé (${conn.responseCode})")
            val total = conn.contentLengthLong
            var done = 0L
            conn.inputStream.use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) progress((done * 100 / total).toInt())
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        file
    }

    /** Last install result, shown by the « Mises à jour » card (set by [InstallReceiver]). */
    val installStatus = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    /**
     * Installs through an Android install session (PackageInstaller), the way app stores do, instead of handing the
     * file to the installer screen: Android does not mark session-installed apps as sideloaded, so their
     * accessibility service is not blocked by « restricted settings » (Samsung's Auto Blocker can still refuse).
     * Android then asks the user to confirm ([InstallReceiver] opens that screen). Null if started, else what the
     * user must do first.
     */
    suspend fun install(context: Context, apk: File): String? = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return@withContext "Autorisez Voice Typer à installer des applications, revenez, puis touchez Installer de nouveau."
        }
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setSize(apk.length())
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out, 256 * 1024) }
                    session.fsync(out)
                }
                val callback = Intent(context, InstallReceiver::class.java).setPackage(context.packageName)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                session.commit(PendingIntent.getBroadcast(context, id, callback, flags).intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw IOException("installation impossible (${e.message ?: e.javaClass.simpleName})")
        }
        installStatus.value = "Installation…"
        null
    }

    private var testServiceCheckedAt = 0L
    private var testServiceOn = false

    /**
     * Official app only: is « Voice Typer (test) » enabled in Accessibility? Then the official bubble steps aside so
     * two bubbles never show at once (checked at most every 5 s).
     */
    fun testBubbleActive(context: Context): Boolean {
        if (isTestBuild) return false
        val now = System.currentTimeMillis()
        if (now - testServiceCheckedAt < 5000) return testServiceOn
        testServiceCheckedAt = now
        testServiceOn = runCatching {
            context.getSystemService(AccessibilityManager::class.java)
                ?.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                ?.any { it.resolveInfo.serviceInfo.packageName == TEST_ID } == true
        }.getOrDefault(false)
        return testServiceOn
    }
}
