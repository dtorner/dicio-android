package org.stypox.dicio.skills.play_music

import android.content.pm.PackageManager
import android.util.Log
import androidx.core.text.HtmlCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.stypox.dicio.util.ConnectionUtils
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

    sealed interface Result {
        data class Found(val link: String, val title: String) : Result
        data object NotFound : Result
        data object Error : Result
    }

    fun isInstalled(packageManager: PackageManager): Boolean =
        try {
            packageManager.getApplicationInfo(PACKAGE, 0)
            true
        } catch (e: PackageManager.NameNotFoundException) {
            false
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
            val items = ConnectionUtils.getPageJson(url).optJSONArray("items")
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
        } catch (e: Exception) {
            // no connection, wrong key, quota exceeded (100 searches/day by default)...
            // never log the URL, it contains the key
            Log.e(TAG, "YouTube search failed: ${e.javaClass.simpleName}")
            Result.Error
        }
    }
}
