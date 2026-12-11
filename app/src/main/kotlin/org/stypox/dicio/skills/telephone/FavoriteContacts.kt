package org.stypox.dicio.skills.telephone

import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import android.util.Log
import kotlinx.coroutines.flow.first
import org.stypox.dicio.skills.telephone.TelephoneInfo.telephoneDataStore
import org.stypox.dicio.util.StringUtils

object FavoriteContacts {
    private val TAG = FavoriteContacts::class.simpleName

    /** How many favorites can be configured in settings. */
    const val MAX_FAVORITES = 6

    /** Aliases this long or longer tolerate one wrong letter from speech recognition. */
    private const val MIN_LENGTH_FOR_TYPO = 5

    private val LEADING_PREPOSITION = Regex("^(a|al)\\s+", RegexOption.IGNORE_CASE)

    /**
     * Finds the favorite whose short name matches what the user said. The match is exact (ignoring
     * case, accents and spaces), or off by one letter for aliases of at least
     * [MIN_LENGTH_FOR_TYPO] letters, so that "casa" never matches "cata" but "trabajo" still
     * matches "trabaja".
     * @return the matching favorite, or null to fall back to the normal contact search
     */
    suspend fun find(context: Context, spokenNameWithArticle: String): FavoriteContact? {
        // "llama casa" may be captured as "a casa" by the looser sentence
        val spokenName = spokenNameWithArticle.trim().replace(LEADING_PREPOSITION, "")
        if (spokenName.isBlank()) {
            return null
        }

        val favorites = try {
            context.telephoneDataStore.data.first().favoritesList
        } catch (e: Exception) {
            Log.e(TAG, "Could not read favorite contacts", e)
            return null
        }

        return favorites
            .filter { it.alias.isNotBlank() && it.number.isNotBlank() }
            .map { it to StringUtils.levenshteinDistance(it.alias, spokenName) }
            .filter { (favorite, distance) ->
                distance == 0 ||
                    (distance == 1 && favorite.alias.trim().length >= MIN_LENGTH_FOR_TYPO)
            }
            .minByOrNull { it.second }
            ?.first
    }

    /**
     * Reads name and number of the phone number picked with
     * `Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)`.
     * The picker grants temporary read access to that single row.
     */
    fun readPickedPhone(context: Context, uri: Uri): FavoriteContact? {
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                ),
                null, null, null
            )?.use { cursor ->
                if (!cursor.moveToFirst()) {
                    return null
                }
                val name = cursor.getString(0) ?: ""
                val number = cursor.getString(1) ?: return null
                FavoriteContact.newBuilder()
                    .setName(name)
                    .setNumber(number)
                    // by default propose the first name as alias, the user can change it
                    .setAlias(name.trim().substringBefore(' '))
                    .build()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not read picked contact $uri", e)
            null
        }
    }
}
