package org.stypox.dicio.skills.telephone

import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import android.util.Log
import kotlinx.coroutines.flow.first
import org.stypox.dicio.skills.telephone.TelephoneInfo.telephoneDataStore
import org.stypox.dicio.util.AliasMatcher

object FavoriteContacts {
    private val TAG = FavoriteContacts::class.simpleName

    /** How many favorites can be configured in settings. */
    const val MAX_FAVORITES = 6

    /**
     * Finds the favorite whose short name matches what the user said, see [AliasMatcher].
     * @return the matching favorite, or null to fall back to the normal contact search
     */
    suspend fun find(context: Context, spokenName: String): FavoriteContact? {
        if (spokenName.isBlank()) {
            return null
        }
        val favorites = try {
            context.telephoneDataStore.data.first().favoritesList
        } catch (e: Exception) {
            Log.e(TAG, "Could not read favorite contacts", e)
            return null
        }
        return AliasMatcher.findBest(favorites.filter { it.number.isNotBlank() }, spokenName) {
            it.alias
        }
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
