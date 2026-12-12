package org.stypox.dicio.skills.play_music

import org.dicio.skill.context.SkillContext
import org.stypox.dicio.R
import org.stypox.dicio.io.graphical.HeadlineSpeechSkillOutput
import org.stypox.dicio.util.getString

sealed interface PlayMusicOutput : HeadlineSpeechSkillOutput {

    data class Playing(val query: String, val appLabel: String?) : PlayMusicOutput {
        override fun getSpeechOutput(ctx: SkillContext): String = when {
            query.isEmpty() -> ctx.getString(R.string.skill_play_music_playing_anything)
            appLabel == null -> ctx.getString(R.string.skill_play_music_playing_query, query)
            else -> ctx.getString(R.string.skill_play_music_playing_query_in_app, query, appLabel)
        }
    }

    data object Resumed : PlayMusicOutput {
        override fun getSpeechOutput(ctx: SkillContext): String =
            ctx.getString(R.string.skill_play_music_resumed)
    }

    data class NotFound(val query: String) : PlayMusicOutput {
        override fun getSpeechOutput(ctx: SkillContext): String =
            ctx.getString(R.string.skill_play_music_not_found, query)
    }

    data class YouTubeError(val reason: YouTubeMusicSearch.ErrorReason) : PlayMusicOutput {
        override fun getSpeechOutput(ctx: SkillContext): String = ctx.getString(
            when (reason) {
                YouTubeMusicSearch.ErrorReason.NO_CONNECTION ->
                    R.string.skill_play_music_youtube_no_connection
                YouTubeMusicSearch.ErrorReason.INVALID_KEY ->
                    R.string.skill_play_music_youtube_invalid_key
                YouTubeMusicSearch.ErrorReason.API_NOT_ENABLED ->
                    R.string.skill_play_music_youtube_api_not_enabled
                YouTubeMusicSearch.ErrorReason.KEY_RESTRICTED ->
                    R.string.skill_play_music_youtube_key_restricted
                YouTubeMusicSearch.ErrorReason.QUOTA_EXCEEDED ->
                    R.string.skill_play_music_youtube_quota
                YouTubeMusicSearch.ErrorReason.OTHER ->
                    R.string.skill_play_music_youtube_other
            }
        )
    }

    data object NoPlayer : PlayMusicOutput {
        override fun getSpeechOutput(ctx: SkillContext): String =
            ctx.getString(R.string.skill_play_music_no_player)
    }

    data class AppNotFound(val appName: String) : PlayMusicOutput {
        override fun getSpeechOutput(ctx: SkillContext): String =
            ctx.getString(R.string.skill_play_music_app_not_found, appName)
    }

    data object Failed : PlayMusicOutput {
        override fun getSpeechOutput(ctx: SkillContext): String =
            ctx.getString(R.string.skill_play_music_failed)
    }
}
