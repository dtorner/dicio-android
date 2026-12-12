package org.stypox.dicio.skills.play_music

import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.util.Log
import androidx.core.text.HtmlCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.stypox.dicio.util.ConnectionUtils
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * YouTube Music ignores Android's MEDIA_PLAY_FROM_SEARCH (it opens and waits), but it does start
 * playing when a music.youtube.com link is opened. So the song is looked up with the official
 * YouTube Data API v3 (search.list, needs the user's own API key) and its link is opened.
 */
object YouTubeMusicSearch {
    private val TAG = YouTubeMusicSearch::class.simpleName

    const val PACKAGE = "com.google.android.apps.youtube.music"

    private const val SEARCH_URL = "https://www.googleapis.com/youtube/v3/search"
    private const val WATCH_URL = "https://music.youtube.com/watch?v="

    // YouTube category 10 = Music: YouTube Music only plays videos classified as music
    private const val MUSIC_CATEGORY_ID = "10"

    private const val TIMEOUT_MILLIS = 8000

    sealed interface Result {
        data class Found(val link: String, val title: String) : Result
        data object NotFound : Result

        /** @param reason what went wrong, see [ErrorReason] */
        data class Error(val reason: ErrorReason) : Result
    }

    enum class ErrorReason {
        NO_CONNECTION,     // no network, timeout
        INVALID_KEY,       // keyInvalid / API_KEY_INVALID: key mistyped or deleted
        API_NOT_ENABLED,   // accessNotConfigured / SERVICE_DISABLED: API not enabled (or not yet)
        KEY_RESTRICTED,    // the key's restrictions block this app or this API
        QUOTA_EXCEEDED,    // quotaExceeded / rateLimitExceeded: daily limit reached
        OTHER,
    }

    /**
     * The YouTube Music activity that opens music.youtube.com links, or null if not installed.
     * Asking which apps open such a link works even where looking the package up by name fails
     * (on some phones getApplicationInfo() reported it as not installed although it was).
     */
    fun findApp(packageManager: PackageManager): ResolveInfo? {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(WATCH_URL + "dQw4w9WgXcQ"))
        val handlers = try {
            packageManager.queryIntentActivities(intent, 0)
        } catch (e: Exception) {
            Log.e(TAG, "Could not query link handlers", e)
            return null
        }
        return handlers.firstOrNull { it.activityInfo.packageName == PACKAGE }
            ?: handlers.firstOrNull {
                it.loadLabel(packageManager).toString().contains("YouTube Music", ignoreCase = true)
            }
    }

    suspend fun findSong(apiKey: String, query: String): Result = withContext(Dispatchers.IO) {
        val region = Locale.getDefault().country
        val url = SEARCH_URL +
            "?part=snippet&type=video&maxResults=1" +
            "&videoCategoryId=$MUSIC_CATEGORY_ID" +
            (if (region.length == 2) "&regionCode=$region" else "") +
            "&q=" + ConnectionUtils.urlEncode(query) +
            "&key=" + ConnectionUtils.urlEncode(apiKey)

        try {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = TIMEOUT_MILLIS
            connection.readTimeout = TIMEOUT_MILLIS
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                val body = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                val reason = errorReason(body)
                // never log the URL, it contains the key
                Log.e(TAG, "YouTube search failed: HTTP $code, $reason, $body")
                return@withContext Result.Error(reason)
            }
            val response = connection.inputStream.bufferedReader().use { it.readText() }
            val items = JSONObject(response).optJSONArray("items")
            val first = items?.optJSONObject(0) ?: return@withContext Result.NotFound
            val videoId = first.optJSONObject("id")?.optString("videoId").orEmpty()
            if (videoId.isEmpty()) {
                return@withContext Result.NotFound
            }
            // titles come HTML-escaped (e.g. "Guns N&#39; Roses")
            val title = HtmlCompat.fromHtml(
                first.optJSONObject("snippet")?.optString("title").orEmpty(),
                HtmlCompat.FROM_HTML_MODE_LEGACY,
            ).toString()
            Result.Found(WATCH_URL + videoId, title)
        } catch (e: IOException) {
            Log.e(TAG, "YouTube search failed: ${e.javaClass.simpleName}")
            Result.Error(ErrorReason.NO_CONNECTION)
        } catch (e: Exception) {
            Log.e(TAG, "YouTube search failed: ${e.javaClass.simpleName}")
            Result.Error(ErrorReason.OTHER)
        }
    }

    /** Reads the reason from a Google API error response body. */
    private fun errorReason(body: String): ErrorReason {
        val text = body.lowercase()
        return when {
            "keyinvalid" in text || "api_key_invalid" in text || "api key not valid" in text ->
                ErrorReason.INVALID_KEY
            "accessnotconfigured" in text || "service_disabled" in text ->
                ErrorReason.API_NOT_ENABLED
            "blocked" in text || "api_key_android_app" in text || "referer" in text ->
                ErrorReason.KEY_RESTRICTED
            "quotaexceeded" in text || "ratelimitexceeded" in text ->
                ErrorReason.QUOTA_EXCEEDED
            else -> ErrorReason.OTHER
        }
    }
}
