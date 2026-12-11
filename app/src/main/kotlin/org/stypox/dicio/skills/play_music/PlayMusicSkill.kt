package org.stypox.dicio.skills.play_music

import org.dicio.skill.context.SkillContext
import org.dicio.skill.skill.SkillInfo
import org.dicio.skill.skill.SkillOutput
import org.dicio.skill.standard.StandardRecognizerData
import org.dicio.skill.standard.StandardRecognizerSkill
import org.stypox.dicio.sentences.Sentences.PlayMusic

class PlayMusicSkill(correspondingSkillInfo: SkillInfo, data: StandardRecognizerData<PlayMusic>)
    : StandardRecognizerSkill<PlayMusic>(correspondingSkillInfo, data) {

    override suspend fun generateOutput(ctx: SkillContext, inputData: PlayMusic): SkillOutput {
        val request = when (inputData) {
            is PlayMusic.Artist ->
                MusicRequest(query = inputData.what.clean(), isArtist = true)
            is PlayMusic.Query ->
                MusicRequest(query = inputData.what.clean())
            is PlayMusic.QueryInApp ->
                MusicRequest(query = inputData.what.clean(), appName = inputData.app.clean().ifEmpty { null })
            is PlayMusic.Anything ->
                MusicRequest(query = "")
        }

        // "pon música" with no details: if something was already playing (paused), just resume
        // it instead of opening a player from scratch
        if (request.query.isEmpty() && request.appName == null &&
            MusicLauncher.resumeIfPossible(ctx.android)) {
            return PlayMusicOutput.Resumed
        }

        return MusicLauncher.playFromSearch(ctx.android, request)
    }

    private fun String?.clean(): String =
        this?.trim { it <= ' ' } ?: ""
}
