package org.stypox.dicio.skills.media

import android.media.AudioManager
import android.view.KeyEvent
import androidx.core.content.ContextCompat.getSystemService
import org.dicio.skill.context.SkillContext
import org.dicio.skill.skill.SkillInfo
import org.dicio.skill.skill.SkillOutput
import org.dicio.skill.standard.StandardRecognizerData
import org.dicio.skill.standard.StandardRecognizerSkill
import org.stypox.dicio.sentences.Sentences.Media
import org.stypox.dicio.skills.play_music.MusicLauncher
import org.stypox.dicio.skills.play_music.PlayMusicSkill

class MediaSkill(correspondingSkillInfo: SkillInfo, data: StandardRecognizerData<Media>)
    : StandardRecognizerSkill<Media>(correspondingSkillInfo, data) {

    override suspend fun generateOutput(ctx: SkillContext, inputData: Media): SkillOutput {
        // "play" with no media session at all (no player notification): the key event would get
        // lost, so ask the default music player to start playing something instead.
        // If we can't know (no notification access, null), keep the old behavior.
        if (inputData is Media.Play &&
            MusicLauncher.hasActiveMediaSession(ctx.android) == false) {
            return MusicLauncher.playFromSearch(
                ctx.android, PlayMusicSkill.requestForAnything(ctx.android))
        }

        val audioManager = getSystemService(ctx.android, AudioManager::class.java)
            ?: return MediaOutput(performedAction = null) // no media session found

        val key = when (inputData) {
            is Media.Play -> KeyEvent.KEYCODE_MEDIA_PLAY
            is Media.Pause -> KeyEvent.KEYCODE_MEDIA_PAUSE
            is Media.Previous -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            is Media.Next -> KeyEvent.KEYCODE_MEDIA_NEXT
        }

        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
        return MediaOutput(performedAction = inputData)
    }

    companion object {
        val TAG: String = MediaSkill::class.simpleName!!
    }
}
