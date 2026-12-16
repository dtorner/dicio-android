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
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import android.view.KeyEvent
import androidx.core.content.ContextCompat.getSystemService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.stypox.dicio.skills.media.MediaNotificationListener
import org.stypox.dicio.util.StringUtils

/**
 * What the user asked for.
 * @param query the text to search for; empty means "play anything"
 * @param isArtist true if [query] is an artist name ("música de Queen")
 * @param appName the app the user said to use ("... en Spotify"), or null
 * @param spokenName what to say back to the user, e.g. the favorite's short name
 * @param targetPackage open links exactly with this app (already resolved), or null
 */
data class MusicRequest(
    val query: String,
    val isArtist: Boolean = false,
    val appName: String? = null,
    val spokenName: String = query,
    val targetPackage: String? = null,
)

object MusicLauncher {
    private val TAG = MusicLauncher::class.simpleName

    /** Same threshold [org.stypox.dicio.skills.open.OpenSkill] uses to match app names. */
    private const val MAX_APP_NAME_DISTANCE = 5

    private val LINK = Regex("^https?://\\S+$", RegexOption.IGNORE_CASE)

    private val nudgeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private const val NUDGE_TIMEOUT_MILLIS = 8000L
    private const val NUDGE_POLL_MILLIS = 250L
    private const val NUDGE_GRACE_MILLIS = 1500L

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
        return sendPlayKey(context)
    }

    /**
     * Sends a "play" media key. With no active session Android delivers it to the app that played
     * media last, which usually resumes what it was playing.
     */
    private fun sendPlayKey(context: Context): Boolean {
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
    suspend fun playFromSearch(context: Context, request: MusicRequest): PlayMusicOutput {
        // a favorite can hold a link instead of a search (e.g. a YouTube Music song or playlist
        // shared from the app): open it, players start playing links on their own
        if (LINK.matches(request.query)) {
            return openLink(context, request)
        }

        // YouTube Music only plays links: find the song with the YouTube API (if configured)
        tryYouTubeMusic(context, request)?.let { return it }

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

        // Some players (e.g. YouTube Music) just open and wait instead of playing. Wait for the
        // player's media session to appear and ask it again to play, through the session.
        val packageToWatch = target?.activityInfo?.packageName
            ?: packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName
                ?.takeIf { it != "android" } // "android" is the app chooser, not a player
        // in the background, so that Dicio can answer right away
        nudgeScope.launch {
            nudgeWhenSessionAppears(context, request, packageToWatch, playKeyIfNoSession = true)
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

    /**
     * Used when a YouTube API key is configured, YouTube Music is installed and the user named no
     * other player. Searches the song and opens its music.youtube.com link.
     * @return null to fall back to the standard intent (no key, YouTube Music not installed or
     * another player requested)
     */
    private suspend fun tryYouTubeMusic(
        context: Context,
        request: MusicRequest,
    ): PlayMusicOutput? {
        if (request.query.isEmpty()) {
            return null
        }
        val settings = PlayMusicSkill.settings(context)
        val apiKey = settings.youtubeApiKey.trim()
        if (apiKey.isEmpty()) {
            return null
        }
        val packageManager = context.packageManager

        // the package set in settings wins over automatic detection, which fails on some phones
        val configuredPackage = settings.youtubeMusicPackage.trim()
        val youTubeMusicPackage: String
        val youTubeMusicLabel: String
        if (configuredPackage.isNotEmpty()) {
            youTubeMusicPackage = configuredPackage
            youTubeMusicLabel = appLabelOrNull(packageManager, configuredPackage) ?: "YouTube Music"
        } else {
            val found = YouTubeMusicSearch.findApp(packageManager) ?: return null
            youTubeMusicPackage = found.activityInfo.packageName
            youTubeMusicLabel = found.loadLabel(packageManager).toString()
        }
        val appName = request.appName
        if (appName != null &&
            StringUtils.customStringDistance(appName, youTubeMusicLabel) > MAX_APP_NAME_DISTANCE) {
            return null // the user asked for another player
        }

        val result = if (request.isArtist) {
            // "pon música de Queen": the artist's songs, not just any video matching the name
            YouTubeMusicSearch.findArtist(apiKey, request.query)
        } else {
            YouTubeMusicSearch.findSong(apiKey, request.query)
        }
        return when (result) {
            is YouTubeMusicSearch.Result.Found -> openLink(
                context,
                request.copy(
                    query = result.link,
                    appName = youTubeMusicLabel,
                    targetPackage = youTubeMusicPackage,
                    // say what was found, unless it's a favorite (then say its short name)
                    spokenName = if (request.spokenName == request.query) result.title
                    else request.spokenName,
                ),
            )
            YouTubeMusicSearch.Result.NotFound -> PlayMusicOutput.NotFound(request.spokenName)
            // tell why, otherwise YouTube Music would just open and do nothing
            is YouTubeMusicSearch.Result.Error -> PlayMusicOutput.YouTubeError(result.reason)
        }
    }

    /**
     * Human readable report of each condition [tryYouTubeMusic] checks, plus a real search, to
     * find out from the settings screen why YouTube Music is not being used. Not translated on
     * purpose: it is a diagnosis tool.
     */
    suspend fun diagnoseYouTube(context: Context): String {
        val settings = PlayMusicSkill.settings(context)
        val apiKey = settings.youtubeApiKey.trim()
        val packageManager = context.packageManager
        val app = YouTubeMusicSearch.findApp(packageManager)
        val configuredPackage = settings.youtubeMusicPackage.trim()
        val lines = mutableListOf(
            "API key: " + if (apiKey.isEmpty()) "EMPTY" else "${apiKey.length} chars",
            "YouTube Music detected: " + if (app == null) "NOT FOUND" else
                "${app.loadLabel(packageManager)} (${app.activityInfo.packageName})",
            "YouTube Music package setting: " + configuredPackage.ifEmpty { "(empty)" } +
                if (configuredPackage.isEmpty()) "" else
                    ", label: " + (appLabelOrNull(packageManager, configuredPackage)
                        ?: "not visible to Dicio"),
            "Used: " + (configuredPackage.ifEmpty { null } ?: app?.activityInfo?.packageName
                ?: "NONE, YouTube search disabled"),
        )
        if (apiKey.isNotEmpty()) {
            lines += "Search \"queen\": " + when (val r = YouTubeMusicSearch.findSong(apiKey, "queen")) {
                is YouTubeMusicSearch.Result.Found -> "OK, ${r.title} -> ${r.link}"
                YouTubeMusicSearch.Result.NotFound -> "no results"
                is YouTubeMusicSearch.Result.Error -> "ERROR ${r.reason}"
            }
        }
        return lines.joinToString("\n")
    }

    private fun openLink(context: Context, request: MusicRequest): PlayMusicOutput {
        val packageManager = context.packageManager
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(request.query))
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        var appLabel: String? = null
        if (request.targetPackage != null) {
            intent.setPackage(request.targetPackage)
            appLabel = request.appName
        } else if (request.appName != null) {
            val handlers = packageManager.queryIntentActivities(intent, 0)
            val target = findMostSimilarHandler(packageManager, handlers, request.appName)
                ?: return PlayMusicOutput.AppNotFound(request.appName)
            intent.setPackage(target.activityInfo.packageName)
            appLabel = target.loadLabel(packageManager).toString()
        }

        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Log.e(TAG, "No app can open ${request.query}", e)
            return PlayMusicOutput.NoPlayer
        } catch (e: SecurityException) {
            Log.e(TAG, "Not allowed to open ${request.query}", e)
            return PlayMusicOutput.Failed
        }

        val packageToWatch = intent.`package`
            ?: packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName
                ?.takeIf { it != "android" }
        nudgeScope.launch {
            // only nudge an existing session: a play key could resume something else
            nudgeWhenSessionAppears(
                context, request.copy(query = ""), packageToWatch, playKeyIfNoSession = false
            )
        }

        // never read the link aloud: say the favorite's name, or just "Poniendo música"
        val spoken = if (request.spokenName == request.query) "" else request.spokenName
        return PlayMusicOutput.Playing(query = spoken, appLabel = appLabel)
    }

    /**
     * Polls (for at most [NUDGE_TIMEOUT_MILLIS]) for a media session of [packageName] (or of any
     * app if null) and, if it is not already playing, sends playFromSearch (or play, when there
     * is no query) to it. Does nothing without notification access.
     */
    private suspend fun nudgeWhenSessionAppears(
        context: Context,
        request: MusicRequest,
        packageName: String?,
        playKeyIfNoSession: Boolean,
    ) {
        if (activeSessions(context) == null) {
            return // no notification access: can't see sessions
        }

        val controller = withTimeoutOrNull(NUDGE_TIMEOUT_MILLIS) {
            var found: MediaController? = null
            while (found == null) {
                found = activeSessions(context)?.firstOrNull {
                    packageName == null || it.packageName == packageName
                }
                if (found == null) {
                    delay(NUDGE_POLL_MILLIS)
                }
            }
            found
        }

        if (controller == null) {
            // Some players (e.g. YouTube Music) open but neither play nor create a session.
            // For "pon música" without saying what, at least resume what was playing last there.
            if (playKeyIfNoSession && request.query.isEmpty()) {
                sendPlayKey(context)
            }
            return
        }

        // give the player a moment to handle the intent by itself
        delay(NUDGE_GRACE_MILLIS)
        if (controller.playbackState?.state == PlaybackState.STATE_PLAYING) {
            return // it worked without help
        }

        try {
            val actions = controller.playbackState?.actions ?: 0L
            if (request.query.isNotEmpty() &&
                actions and PlaybackState.ACTION_PLAY_FROM_SEARCH != 0L) {
                controller.transportControls.playFromSearch(request.query, buildExtras(request))
            } else {
                controller.transportControls.play()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not nudge ${controller.packageName} to play", e)
        }
    }

    private fun appLabelOrNull(packageManager: PackageManager, packageName: String): String? =
        try {
            packageManager.getApplicationLabel(
                packageManager.getApplicationInfo(packageName, 0)
            ).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }

    private fun appLabel(packageManager: PackageManager, packageName: String): String =
        appLabelOrNull(packageManager, packageName) ?: packageName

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
