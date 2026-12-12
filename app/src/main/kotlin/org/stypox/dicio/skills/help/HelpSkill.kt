package org.stypox.dicio.skills.help

import android.content.Context
import org.dicio.skill.context.SkillContext
import org.dicio.skill.skill.SkillInfo
import org.dicio.skill.skill.SkillOutput
import org.dicio.skill.standard.StandardRecognizerData
import org.dicio.skill.standard.StandardRecognizerSkill
import org.stypox.dicio.R
import org.stypox.dicio.sentences.Sentences.Help
import org.stypox.dicio.util.StringUtils
import java.text.Normalizer

/**
 * "ayuda" -> "¿En qué te ayudo?" -> "pon música" -> what that skill can do, with examples.
 * "ayuda con la música" goes straight to the explanation.
 */
class HelpSkill(correspondingSkillInfo: SkillInfo, data: StandardRecognizerData<Help>)
    : StandardRecognizerSkill<Help>(correspondingSkillInfo, data) {

    override suspend fun generateOutput(ctx: SkillContext, inputData: Help): SkillOutput {
        val skills = helpableSkills()
        return when (inputData) {
            is Help.General -> HelpAskOutput(skills.map { it.name(ctx.android) })
            is Help.Topic -> topicOutput(ctx.android, inputData.what.orEmpty(), skills)
        }
    }

    companion object {
        /** Extra words that point to a skill, besides its name (comma separated, localized). */
        private val KEYWORDS = mapOf(
            "play_music" to R.string.skill_help_keywords_play_music,
            "telephone" to R.string.skill_help_keywords_telephone,
            "media" to R.string.skill_help_keywords_media,
        )

        /** Detailed explanations; other skills get a generic one built from their example. */
        private val HELP_TEXTS = mapOf(
            "play_music" to R.string.skill_help_play_music,
            "telephone" to R.string.skill_help_telephone,
            "media" to R.string.skill_help_media,
        )

        fun helpableSkills(): List<SkillInfo> =
            HelpInfo.availableSkills().filter { it.id != HelpInfo.id }

        fun topicOutput(context: Context, spoken: String, skills: List<SkillInfo>): SkillOutput {
            val skill = findSkill(context, spoken, skills)
                ?: return HelpNotFoundOutput(spoken)
            val name = skill.name(context)
            val text = HELP_TEXTS[skill.id]?.let { context.getString(it) }
                ?: context.getString(
                    R.string.skill_help_generic, name, skill.sentenceExample(context)
                )
            return HelpTopicOutput(name, text)
        }

        /**
         * A skill whose keyword appears in what was said wins; otherwise the skill whose name is
         * closest to it, if close enough.
         */
        private fun findSkill(
            context: Context,
            spoken: String,
            skills: List<SkillInfo>,
        ): SkillInfo? {
            val words = normalize(spoken).split(" ").filter { it.isNotEmpty() }.toSet()
            if (words.isEmpty()) {
                return null
            }

            skills.firstOrNull { skill ->
                val keywords = (KEYWORDS[skill.id]?.let { context.getString(it) }.orEmpty() +
                    "," + skill.name(context))
                    .split(",")
                    .flatMap { normalize(it).split(" ") }
                    .filter { it.length >= 4 } // skip "de", "la", "pon"...
                keywords.any { it in words }
            }?.let { return it }

            return skills
                .map { it to StringUtils.levenshteinDistance(it.name(context), spoken) }
                .filter { (skill, distance) ->
                    distance <= maxOf(2, skill.name(context).length / 3)
                }
                .minByOrNull { it.second }
                ?.first
        }

        private fun normalize(s: String): String =
            Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
                .replace(Regex("\\p{Mn}+"), "")
                .replace(Regex("[^a-z0-9 ]"), " ")
                .trim()
    }
}
