package org.stypox.dicio.skills.play_music

import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.media.AudioManager
import android.media.session.MediaSessionManager
import android.provider.MediaStore
import android.util.Log
import android.view.KeyEvent
import androidx.core.content.ContextCompat.getSystemService
import org.stypox.dicio.skills.media.MediaNotificationListener
import org.stypox.dicio.util.StringUtils

/**
 * What the user asked for.
 * @param query the text to search for; empty means "play anything"
 * @param isArtist true if [query] is an artist name ("música de Queen")
 * @param appName the app the user said to use ("... en Spotify"), or null
 */
data class MusicRequest(
    val query: String,
    val isArtist: Boolean = false,
    val appName: String? = null,
)

object MusicLauncher {
    private val TAG = MusicLauncher::class.simpleName

    /** Same threshold [org.stypox.dicio.skills.open.OpenSkill] uses to match app names. */
    private const val MAX_APP_NAME_DISTANCE = 5

    /**
     * Tells whether some app currently has a media session (playing or paused), using the same
     * notification listener the media skill relies on.
     * @return true or false if known, null if Dicio has no notification access and can't know
     */
    fun hasActiveMediaSession(context: Context): Boolean? {
        val sessionManager = getSystemService(context, MediaSessionManager::class.java)
            ?: return null
        return try {
            sessionManager.getActiveSessions(
                ComponentName(context, MediaNotificationListener::class.java)
            ).isNotEmpty()
        } catch (e: SecurityException) {
            null // notification access not granted
        }
    }

    /**
     * Sends a "play" key to the current media session, only if one exists.
     * @return true if a session existed and the key was sent
     */
    fun resumeIfPossible(context: Context): Boolean {
        if (hasActiveMediaSession(context) != true) {
            return false
        }
        val audioManager = getSystemService(context, AudioManager::class.java) ?: return false
        audioManager.dispatchMediaKeyEvent(
            KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
        audioManager.dispatchMediaKeyEvent(
            KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY))
        return true
    }

    /**
     * Asks a music app to search for [MusicRequest.query] and start playing it, using Android's
     * standard [MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH] (the same one Google Assistant
     * used). Spotify, YouTube Music, VLC and most other players support it.
     */
    fun playFromSearch(context: Context, request: MusicRequest): PlayMusicOutput {
        val intent = buildIntent(request)
        val packageManager = context.packageManager

        // all the activities able to receive the intent (Dicio has QUERY_ALL_PACKAGES)
        val handlers = packageManager.queryIntentActivities(intent, 0)
        if (handlers.isEmpty()) {
            return PlayMusicOutput.NoPlayer
        }

        val target: ResolveInfo? = if (request.appName != null) {
            // the user named an app: look for it only among the compatible ones
            findMostSimilarHandler(packageManager, handlers, request.appName)
                ?: return PlayMusicOutput.AppNotFound(request.appName)
        } else if (handlers.size == 1) {
            handlers[0]
        } else {
            // several players: let Android decide; it uses the default chosen with "Always",
            // or shows the app chooser the first time
            null
        }

        if (target != null) {
            intent.setClassName(target.activityInfo.packageName, target.activityInfo.name)
        }

        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Log.e(TAG, "Could not start music player", e)
            return PlayMusicOutput.Failed
        } catch (e: SecurityException) {
            Log.e(TAG, "Not allowed to start music player", e)
            return PlayMusicOutput.Failed
        }

        return PlayMusicOutput.Playing(
            query = request.query,
            appLabel = target?.loadLabel(packageManager)?.toString(),
        )
    }

    private fun buildIntent(request: MusicRequest): Intent {
        val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        intent.putExtra(SearchManager.QUERY, request.query)

        if (request.query.isEmpty()) {
            // "any" mode: empty query + generic focus => the app plays whatever it wants
            intent.putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
        } else if (request.isArtist) {
            // "artist" mode: the app looks for the artist instead of doing a free text search
            intent.putExtra(MediaStore.EXTRA_MEDIA_FOCUS,
                MediaStore.Audio.Artists.ENTRY_CONTENT_TYPE)
            intent.putExtra(MediaStore.EXTRA_MEDIA_ARTIST, request.query)
        }
        // otherwise "unstructured" mode: no focus, the app interprets the query freely

        return intent
    }

    private fun findMostSimilarHandler(
        packageManager: PackageManager,
        handlers: List<ResolveInfo>,
        appName: String,
    ): ResolveInfo? {
        return handlers
            .map { it to StringUtils.customStringDistance(
                appName, it.loadLabel(packageManager).toString()) }
            .filter { it.second <= MAX_APP_NAME_DISTANCE }
            .minByOrNull { it.second }
            ?.first
    }
}
