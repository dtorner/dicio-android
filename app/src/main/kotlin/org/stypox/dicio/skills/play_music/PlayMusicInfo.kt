package org.stypox.dicio.skills.play_music

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import org.dicio.skill.context.SkillContext
import org.dicio.skill.skill.Skill
import org.dicio.skill.skill.SkillInfo
import org.stypox.dicio.R
import org.stypox.dicio.sentences.Sentences

object PlayMusicInfo : SkillInfo("play_music") {
    override fun name(context: Context) =
        context.getString(R.string.skill_name_play_music)

    override fun sentenceExample(context: Context) =
        context.getString(R.string.skill_sentence_example_play_music)

    @Composable
    override fun icon() =
        rememberVectorPainter(Icons.Default.LibraryMusic)

    override fun build(ctx: SkillContext): Skill<*>? {
        // null when there are no sentences for the current language (only en and es for now)
        val data = Sentences.PlayMusic[ctx.sentencesLanguage] ?: return null
        return PlayMusicSkill(PlayMusicInfo, data)
    }
}
