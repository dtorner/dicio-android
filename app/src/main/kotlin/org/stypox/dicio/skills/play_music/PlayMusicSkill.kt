package org.stypox.dicio.skills.play_music

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.first
import org.dicio.skill.context.SkillContext
import org.dicio.skill.skill.SkillInfo
import org.dicio.skill.skill.SkillOutput
import org.dicio.skill.standard.StandardRecognizerData
import org.dicio.skill.standard.StandardRecognizerSkill
import org.stypox.dicio.sentences.Sentences.PlayMusic
import org.stypox.dicio.skills.play_music.PlayMusicInfo.playMusicDataStore
import org.stypox.dicio.util.AliasMatcher

class PlayMusicSkill(correspondingSkillInfo: SkillInfo, data: StandardRecognizerData<PlayMusic>)
    : StandardRecognizerSkill<PlayMusic>(correspondingSkillInfo, data) {

    override suspend fun generateOutput(ctx: SkillContext, inputData: PlayMusic): SkillOutput {
        val spokenRequest = when (inputData) {
            is PlayMusic.Artist ->
                MusicRequest(query = inputData.what.clean(), isArtist = true)
            is PlayMusic.Query ->
                MusicRequest(query = inputData.what.clean())
            is PlayMusic.QueryInApp ->
                MusicRequest(query = inputData.what.clean(), appName = inputData.app.clean().ifEmpty { null })
            is PlayMusic.Anything ->
                MusicRequest(query = "")
        }

        // "pon la lista moto": a favorite's short name replaces what was said with the search
        // configured in settings (and its player, unless the user named one)
        val request = findFavorite(ctx.android, spokenRequest.query)?.let { favorite ->
            MusicRequest(
                query = favorite.query.ifBlank { favorite.alias },
                appName = spokenRequest.appName ?: favorite.app.ifBlank { null },
                spokenName = favorite.alias,
            )
        } ?: spokenRequest

        // "pon música" with no details: if something was already playing (paused), just resume
        // it instead of opening a player from scratch
        if (request.query.isEmpty() && request.appName == null &&
            MusicLauncher.resumeIfPossible(ctx.android)) {
            return PlayMusicOutput.Resumed
        }

        return MusicLauncher.playFromSearch(
            ctx.android,
            if (request.query.isEmpty()) requestForAnything(ctx.android, request.appName)
            else request
        )
    }

    private suspend fun findFavorite(context: Context, spoken: String): MusicFavorite? {
        if (spoken.isBlank()) {
            return null
        }
        val favorites = try {
            context.playMusicDataStore.data.first().favoritesList
        } catch (e: Exception) {
            Log.e(TAG, "Could not read music favorites", e)
            return null
        }
        return AliasMatcher.findBest(favorites, spoken) { it.alias }
    }

    private fun String?.clean(): String =
        this?.trim { it <= ' ' } ?: ""

    companion object {
        private val TAG = PlayMusicSkill::class.simpleName

        /**
         * The request for "pon música" without saying what: the default search configured in
         * settings if any, otherwise an empty search (the player chooses). The spoken name stays
         * empty so the answer is just "Poniendo música…".
         */
        /** The user's YouTube Data API key from settings, or "" if not set. */
        suspend fun youTubeApiKey(context: Context): String =
            try {
                context.playMusicDataStore.data.first().youtubeApiKey.trim()
            } catch (e: Exception) {
                Log.e(TAG, "Could not read YouTube API key", e)
                ""
            }

        /** The YouTube Music package configured in settings, or "" to detect it. */
        suspend fun youTubeMusicPackage(context: Context): String =
            try {
                context.playMusicDataStore.data.first().youtubeMusicPackage.trim()
            } catch (e: Exception) {
                Log.e(TAG, "Could not read YouTube Music package", e)
                ""
            }

        suspend fun requestForAnything(context: Context, appName: String? = null): MusicRequest {
            val defaultQuery = try {
                context.playMusicDataStore.data.first().defaultQuery.trim()
            } catch (e: Exception) {
                Log.e(TAG, "Could not read default music search", e)
                ""
            }
            return MusicRequest(query = defaultQuery, appName = appName, spokenName = "")
        }
    }
}
