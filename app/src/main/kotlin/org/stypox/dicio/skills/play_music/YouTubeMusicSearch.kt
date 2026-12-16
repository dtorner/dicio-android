package org.stypox.dicio.skills.play_music

import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.util.Log
import androidx.core.text.HtmlCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.stypox.dicio.util.ConnectionUtils
import org.stypox.dicio.util.StringUtils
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

    // auto-generated artist channels with the studio versions, e.g. "Queen - Topic"
    private const val TOPIC_SUFFIX = " - Topic"

    // YouTube Music's radio based on a song: keeps playing similar music after it
    private const val RADIO_LIST_PARAM = "&list=RDAMVM"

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

    /** A failed API call, with the reason read from Google's error response. */
    private class ApiException(val reason: ErrorReason) : Exception()

    /** Search the song (or anything) that best matches [query]. */
    suspend fun findSong(apiKey: String, query: String): Result = withContext(Dispatchers.IO) {
        try {
            val video = searchFirstVideo(apiKey, "&q=" + ConnectionUtils.urlEncode(query))
                ?: return@withContext Result.NotFound
            Result.Found(WATCH_URL + video.first, video.second)
        } catch (e: ApiException) {
            Result.Error(e.reason)
        } catch (e: IOException) {
            Log.e(TAG, "YouTube search failed: ${e.javaClass.simpleName}")
            Result.Error(ErrorReason.NO_CONNECTION)
        } catch (e: Exception) {
            Log.e(TAG, "YouTube search failed: ${e.javaClass.simpleName}")
            Result.Error(ErrorReason.OTHER)
        }
    }

    /**
     * "pon música de Queen": finds the artist's official "Queen - Topic" channel (where YouTube
     * Music keeps the studio versions), takes its most played song and opens it with the song's
     * radio (list=RDAMVM...), so YouTube Music keeps playing similar music afterwards.
     * Costs 2 searches of the daily quota (1 if no Topic channel is found).
     * @return the found song, with the artist's name as title
     */
    suspend fun findArtist(apiKey: String, artist: String): Result = withContext(Dispatchers.IO) {
        try {
            val channel = findTopicChannel(apiKey, artist)
            val fromChannel = channel?.let {
                searchFirstVideo(apiKey, "&channelId=" + it.first + "&order=viewCount")
            }
            // no Topic channel (or empty): fall back to a normal search for the name
            val video = fromChannel
                ?: searchFirstVideo(apiKey, "&q=" + ConnectionUtils.urlEncode(artist))
                ?: return@withContext Result.NotFound

            Result.Found(
                link = WATCH_URL + video.first + RADIO_LIST_PARAM + video.first,
                title = channel?.second ?: artist,
            )
        } catch (e: ApiException) {
            Result.Error(e.reason)
        } catch (e: IOException) {
            Log.e(TAG, "YouTube artist search failed: ${e.javaClass.simpleName}")
            Result.Error(ErrorReason.NO_CONNECTION)
        } catch (e: Exception) {
            Log.e(TAG, "YouTube artist search failed: ${e.javaClass.simpleName}")
            Result.Error(ErrorReason.OTHER)
        }
    }

    /**
     * @return id and artist name of the "<artist> - Topic" channel closest to [artist], or null
     */
    private fun findTopicChannel(apiKey: String, artist: String): Pair<String, String>? {
        val items = apiSearch(
            apiKey,
            "&type=channel&maxResults=5&q=" + ConnectionUtils.urlEncode("$artist - Topic"),
        )
        return (0 until items.length())
            .mapNotNull { i ->
                val item = items.optJSONObject(i) ?: return@mapNotNull null
                val id = item.optJSONObject("id")?.optString("channelId").orEmpty()
                val title = unescape(item.optJSONObject("snippet")?.optString("title").orEmpty())
                if (id.isEmpty() || !title.endsWith(TOPIC_SUFFIX)) {
                    return@mapNotNull null
                }
                val name = title.removeSuffix(TOPIC_SUFFIX).trim()
                Triple(id, name, StringUtils.levenshteinDistance(name, artist))
            }
            // speech recognition may have changed a letter or two, not more
            .filter { it.third <= maxOf(2, artist.length / 4) }
            .minByOrNull { it.third }
            ?.let { it.first to it.second }
    }

    /** @return id and title of the first music video for the given search parameters */
    private fun searchFirstVideo(apiKey: String, params: String): Pair<String, String>? {
        val items = apiSearch(
            apiKey,
            "&type=video&maxResults=1&videoCategoryId=$MUSIC_CATEGORY_ID$params",
        )
        val first = items.optJSONObject(0) ?: return null
        val videoId = first.optJSONObject("id")?.optString("videoId").orEmpty()
        if (videoId.isEmpty()) {
            return null
        }
        return videoId to unescape(first.optJSONObject("snippet")?.optString("title").orEmpty())
    }

    /** Calls search.list and returns its "items", throwing [ApiException] on API errors. */
    private fun apiSearch(apiKey: String, params: String): JSONArray {
        val region = Locale.getDefault().country
        val url = SEARCH_URL + "?part=snippet" + params +
            (if (region.length == 2) "&regionCode=$region" else "") +
            "&key=" + ConnectionUtils.urlEncode(apiKey)

        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MILLIS
            connection.readTimeout = TIMEOUT_MILLIS
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                val body = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                val reason = errorReason(body)
                // never log the URL, it contains the key
                Log.e(TAG, "YouTube search failed: HTTP $code, $reason, $body")
                throw ApiException(reason)
            }
            val response = connection.inputStream.bufferedReader().use { it.readText() }
            return JSONObject(response).optJSONArray("items") ?: JSONArray()
        } finally {
            connection.disconnect()
        }
    }

    // titles come HTML-escaped (e.g. "Guns N&#39; Roses")
    private fun unescape(s: String): String =
        HtmlCompat.fromHtml(s, HtmlCompat.FROM_HTML_MODE_LEGACY).toString()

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
