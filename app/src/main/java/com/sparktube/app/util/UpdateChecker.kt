package com.sparktube.app.util

import android.app.Activity
import android.content.Context
import com.sparktube.app.R
import com.sparktube.app.ui.update.UpdatePrompt
import com.sparktube.app.update.UpdateDownloadService
import com.sparktube.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * GitHub release checker: compares the running version against
 * adnanXmacro/Project-Xpark's latest release and surfaces title + changelog.
 */
object UpdateChecker {

    data class Release(
        val tag: String,
        val name: String,
        val body: String,
        val apkUrl: String?,
        val htmlUrl: String
    )

    private const val LATEST_URL =
        "https://github.com/adnanXmacro/Project-Xpark/releases/latest"

    /** Once per process: the silent on-open check must not nag repeatedly. */
    @Volatile
    var silentCheckDone = false

    /**
     * Resolves the latest published release WITHOUT the GitHub REST API
     * (api.github.com is rate-limited to 60 req/hr per IP and shared carrier
     * NATs exhaust it fast). Instead we hit the HTML `/releases/latest` page,
     * which 302-redirects to `/releases/tag/<tag>`, and build the release's
     * asset URL from that tag. The actual APK download always goes through the
     * CDN permalink (`/releases/download/<tag>/<file>`), which is not subject
     * to the API rate limit.
     */
    suspend fun fetchLatest(): Release? = withContext(Dispatchers.IO) {
        try {
            val conn = URL(LATEST_URL).openConnection() as HttpURLConnection
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.setRequestProperty("User-Agent", "OpenTube/${BuildConfig.VERSION_NAME}")
            // Follow redirects manually so we can read the Location header
            // (points at /releases/tag/<tag>) without downloading the HTML page.
            conn.instanceFollowRedirects = false
            conn.connect()
            val code = conn.responseCode
            conn.disconnect()
            if (code != 200 && code != 301 && code != 302 && code != 303 && code != 307 && code != 308) {
                return@withContext null
            }
            val location = conn.getHeaderField("Location") ?: return@withContext null
            val finalUrl = if (location.startsWith("http")) location else "https://github.com$location"
            // finalUrl looks like ".../releases/tag/v1.2.17"
            val tag = finalUrl
                .substringAfterLast("/tag/")
                .takeWhile { it != '/' && it != '?' && it != '#' }
                .removePrefix("v")
                .removePrefix("V")
                .ifBlank { return@withContext null }
            val fullTag = "v$tag"
            val apkUrl =
                "https://github.com/adnanXmacro/Project-Xpark/releases/download/$fullTag/OpenTube-$tag.apk"
            Release(
                tag = fullTag,
                name = fullTag,
                body = "",
                apkUrl = apkUrl,
                htmlUrl = "https://github.com/adnanXmacro/Project-Xpark/releases/tag/$fullTag"
            )
        } catch (e: Exception) {
            null
        }
    }

    /** "v2.1.0" / "2.1" vs "2.0.0" — numeric part comparison, longer wins ties. */
    fun isNewer(current: String, tag: String): Boolean {
        val cur = current.removePrefix("v").removePrefix("V")
        val tg = tag.removePrefix("v").removePrefix("V")
        val curParts = cur.split('.').map { it.toIntOrNull() ?: 0 }
        val tgParts = tg.split('.').map { it.toIntOrNull() ?: 0 }
        val n = maxOf(curParts.size, tgParts.size)
        for (i in 0 until n) {
            val c = curParts.getOrElse(i) { 0 }
            val t = tgParts.getOrElse(i) { 0 }
            if (t != c) return t > c
        }
        return false
    }

    /** Downloads the APK in-app, or opens the release page if no asset exists. */
    fun startDownload(context: Context, release: Release) {
        val already = UpdateDownloadService.running
        UpdateDownloadService.start(context, release)
        if (already || !UpdateDownloadService.running || release.apkUrl.isNullOrBlank()) return
        (context as? Activity)?.let { activity ->
            UpdatePrompt.showNotice(
                activity,
                activity.getString(R.string.update_download_started_title),
                activity.getString(R.string.update_download_started) +
                    "\n\n" + activity.getString(R.string.update_close_note)
            )
        }
    }
}
