package org.stypox.dicio.skills.play_music

import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Bundle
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
 * @param spokenName what to say back to the user, e.g. the favorite's short name
 */
data class MusicRequest(
    val query: String,
    val isArtist: Boolean = false,
    val appName: String? = null,
    val spokenName: String = query,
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
    fun hasActiveMediaSession(context: Context): Boolean? =
        activeSessions(context)?.isNotEmpty()

    /**
     * @return the media sessions of other apps, most recently active first, or null if Dicio has
     * no notification access
     */
    private fun activeSessions(context: Context): List<MediaController>? {
        val sessionManager = getSystemService(context, MediaSessionManager::class.java)
            ?: return null
        return try {
            sessionManager.getActiveSessions(
                ComponentName(context, MediaNotificationListener::class.java)
            )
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
        // if the player is already open, talk to it directly: nothing needs to be shown on screen,
        // so this also works with the phone locked in a pocket
        tryPlayInActiveSession(context, request)?.let { return it }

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
            query = request.spokenName,
            appLabel = target?.loadLabel(packageManager)?.toString(),
        )
    }

    /**
     * Uses [android.media.session.MediaController.TransportControls.playFromSearch] on the
     * session of the requested app (or of the most recent player if no app was named), if that
     * session declares it supports searching.
     * @return the output if the request was sent, null to fall back to the intent
     */
    private fun tryPlayInActiveSession(
        context: Context,
        request: MusicRequest,
    ): PlayMusicOutput.Playing? {
        val packageManager = context.packageManager
        val candidates = (activeSessions(context) ?: return null).filter { controller ->
            val actions = controller.playbackState?.actions ?: 0L
            actions and PlaybackState.ACTION_PLAY_FROM_SEARCH != 0L
        }

        val appName = request.appName
        val controller = if (appName != null) {
            candidates
                .map { it to StringUtils.customStringDistance(
                    appName, appLabel(packageManager, it.packageName)) }
                .filter { it.second <= MAX_APP_NAME_DISTANCE }
                .minByOrNull { it.second }
                ?.first
        } else {
            candidates.firstOrNull()
        } ?: return null

        return try {
            controller.transportControls.playFromSearch(request.query, buildExtras(request))
            PlayMusicOutput.Playing(
                query = request.spokenName,
                appLabel = appLabel(packageManager, controller.packageName),
            )
        } catch (e: Exception) {
            Log.e(TAG, "playFromSearch failed on ${controller.packageName}", e)
            null
        }
    }

    private fun appLabel(packageManager: PackageManager, packageName: String): String =
        try {
            packageManager.getApplicationLabel(
                packageManager.getApplicationInfo(packageName, 0)
            ).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            packageName
        }

    private fun buildIntent(request: MusicRequest): Intent {
        val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        intent.putExtras(buildExtras(request))
        return intent
    }

    /** The same extras are used both by the intent and by the media session request. */
    private fun buildExtras(request: MusicRequest): Bundle {
        val extras = Bundle()
        extras.putString(SearchManager.QUERY, request.query)

        if (request.query.isEmpty()) {
            // "any" mode: empty query + generic focus => the app plays whatever it wants
            extras.putString(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
        } else if (request.isArtist) {
            // "artist" mode: the app looks for the artist instead of doing a free text search
            extras.putString(MediaStore.EXTRA_MEDIA_FOCUS,
                MediaStore.Audio.Artists.ENTRY_CONTENT_TYPE)
            extras.putString(MediaStore.EXTRA_MEDIA_ARTIST, request.query)
        }
        // otherwise "unstructured" mode: no focus, the app interprets the query freely

        return extras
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
