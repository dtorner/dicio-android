package org.stypox.dicio.skills.help

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.dicio.skill.context.SkillContext
import org.dicio.skill.skill.InteractionPlan
import org.dicio.skill.skill.SkillOutput
import org.stypox.dicio.R
import org.stypox.dicio.io.graphical.Body
import org.stypox.dicio.io.graphical.Headline
import org.stypox.dicio.io.graphical.HeadlineSpeechSkillOutput
import org.stypox.dicio.util.RecognizeEverythingSkill
import org.stypox.dicio.util.getString

/** "¿En qué te ayudo?", then listens for the skill to explain. */
class HelpAskOutput(private val skillNames: List<String>) : SkillOutput {
    override fun getSpeechOutput(ctx: SkillContext): String =
        ctx.getString(R.string.skill_help_ask)

    override fun getInteractionPlan(ctx: SkillContext): InteractionPlan {
        val topicSkill = object : RecognizeEverythingSkill(HelpInfo) {
            override suspend fun generateOutput(ctx: SkillContext, inputData: String): SkillOutput =
                HelpSkill.topicOutput(ctx.android, inputData, HelpSkill.helpableSkills())
        }
        return InteractionPlan.ReplaceSubInteraction(
            reopenMicrophone = true,
            nextSkills = listOf(topicSkill),
        )
    }

    @Composable
    override fun GraphicalOutput(ctx: SkillContext) {
        Column {
            Headline(text = getSpeechOutput(ctx))
            Spacer(modifier = Modifier.height(4.dp))
            // on screen, the full list of what can be asked about
            Body(text = skillNames.joinToString(" · "))
        }
    }
}

class HelpTopicOutput(private val skillName: String, private val text: String) : SkillOutput {
    override fun getSpeechOutput(ctx: SkillContext): String = text

    @Composable
    override fun GraphicalOutput(ctx: SkillContext) {
        Column {
            Headline(text = skillName)
            Spacer(modifier = Modifier.height(4.dp))
            Body(text = text)
        }
    }
}

class HelpNotFoundOutput(private val spoken: String) : HeadlineSpeechSkillOutput {
    override fun getSpeechOutput(ctx: SkillContext): String =
        ctx.getString(R.string.skill_help_not_found, spoken)
}
