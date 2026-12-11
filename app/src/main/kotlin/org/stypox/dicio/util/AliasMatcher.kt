package org.stypox.dicio.util

/**
 * Matches what the user said against short names ("aliases") configured in settings, e.g.
 * favorite contacts ("casa") or favorite music ("moto"). Short common words are recognized by
 * speech recognition much better than full names, so the match is strict: exact (ignoring case,
 * accents and spaces), or off by one letter only for aliases of at least [MIN_LENGTH_FOR_TYPO]
 * letters. This way "casa" never matches "cata", but "trabajo" still matches "trabaja".
 */
object AliasMatcher {
    private const val MIN_LENGTH_FOR_TYPO = 5

    // "llama casa" / "pon la lista moto" may be captured with a leading preposition or article
    private val LEADING_WORDS = Regex("^((a|al|la|el|mi|las|los)\\s+)+", RegexOption.IGNORE_CASE)

    // the same leading words are ignored both in what was said and in the alias
    private fun clean(s: String): String = s.trim().replace(LEADING_WORDS, "").trim()

    fun <T> findBest(items: List<T>, spoken: String, aliasOf: (T) -> String): T? {
        val cleanedSpoken = clean(spoken)
        if (cleanedSpoken.isBlank()) {
            return null
        }

        return items
            .map { it to clean(aliasOf(it)) }
            .filter { (_, alias) -> alias.isNotBlank() }
            .map { (item, alias) ->
                Triple(item, alias, StringUtils.levenshteinDistance(alias, cleanedSpoken))
            }
            .filter { (_, alias, distance) ->
                distance == 0 || (distance == 1 && alias.length >= MIN_LENGTH_FOR_TYPO)
            }
            .minByOrNull { it.third }
            ?.first
    }
}
