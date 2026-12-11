package org.stypox.dicio.skills.telephone

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.ContactsContract
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStore
import kotlinx.coroutines.launch
import org.dicio.skill.context.SkillContext
import org.dicio.skill.skill.Permission
import org.dicio.skill.skill.Skill
import org.dicio.skill.skill.SkillInfo
import org.stypox.dicio.R
import org.stypox.dicio.sentences.Sentences
import org.stypox.dicio.settings.ui.SettingsItem
import org.stypox.dicio.settings.ui.StringSetting
import org.stypox.dicio.skills.telephone.FavoriteContacts.MAX_FAVORITES
import org.stypox.dicio.util.PERMISSION_CALL_PHONE
import org.stypox.dicio.util.PERMISSION_READ_CONTACTS

object TelephoneInfo : SkillInfo("telephone") {
    private val TAG = TelephoneInfo::class.simpleName

    override fun name(context: Context) =
        context.getString(R.string.skill_name_telephone)

    override fun sentenceExample(context: Context) =
        context.getString(R.string.skill_sentence_example_telephone)

    @Composable
    override fun icon() =
        rememberVectorPainter(Icons.Default.Call)

    override val neededPermissions: List<Permission>
            = listOf(PERMISSION_READ_CONTACTS, PERMISSION_CALL_PHONE)

    override fun build(ctx: SkillContext): Skill<*>? {
        val data = Sentences.Telephone[ctx.sentencesLanguage] ?: return null
        val yesNoData = Sentences.UtilYesNo[ctx.sentencesLanguage] ?: return null
        return TelephoneSkill(TelephoneInfo, data, yesNoData)
    }

    // no need to use Hilt injection here, let DataStore take care of handling the singleton itself
    internal val Context.telephoneDataStore by dataStore(
        fileName = "skill_settings_telephone.pb",
        serializer = SkillSettingsTelephoneSerializer,
        corruptionHandler = ReplaceFileCorruptionHandler {
            SkillSettingsTelephoneSerializer.defaultValue
        },
    )

    override val renderSettings: @Composable () -> Unit get() = @Composable {
        val context = LocalContext.current
        val dataStore = context.telephoneDataStore
        val data by dataStore.data.collectAsState(SkillSettingsTelephoneSerializer.defaultValue)
        val scope = rememberCoroutineScope()

        // which favorite the contact picker is choosing for; == favoritesCount means "add new"
        var pickingIndex by rememberSaveable { mutableIntStateOf(-1) }

        val pickLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            val index = pickingIndex
            pickingIndex = -1
            val uri = result.data?.data
            if (result.resultCode != Activity.RESULT_OK || uri == null) {
                return@rememberLauncherForActivityResult
            }
            val picked = FavoriteContacts.readPickedPhone(context, uri)
                ?: return@rememberLauncherForActivityResult

            scope.launch {
                dataStore.updateData { settings ->
                    val builder = settings.toBuilder()
                    if (index in 0 until builder.favoritesCount) {
                        // changing the contact of an existing favorite: keep its short name
                        val oldAlias = builder.getFavorites(index).alias
                        builder.setFavorites(
                            index,
                            picked.toBuilder().setAlias(oldAlias.ifBlank { picked.alias })
                        )
                    } else if (builder.favoritesCount < MAX_FAVORITES) {
                        builder.addFavorites(picked)
                    }
                    builder.build()
                }
            }
        }

        fun launchPicker(index: Int) {
            pickingIndex = index
            try {
                // picking a single phone number grants temporary access to it, so this works
                // even before the contacts permission is granted
                pickLauncher.launch(
                    Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)
                )
            } catch (e: ActivityNotFoundException) {
                Log.e(TAG, "No contact picker available", e)
                pickingIndex = -1
            }
        }

        fun updateFavorite(index: Int, update: (FavoriteContact.Builder) -> Unit) {
            scope.launch {
                dataStore.updateData { settings ->
                    if (index !in 0 until settings.favoritesCount) {
                        return@updateData settings
                    }
                    val favorite = settings.getFavorites(index).toBuilder()
                    update(favorite)
                    settings.toBuilder().setFavorites(index, favorite).build()
                }
            }
        }

        fun removeFavorite(index: Int) {
            scope.launch {
                dataStore.updateData { settings ->
                    if (index !in 0 until settings.favoritesCount) {
                        return@updateData settings
                    }
                    settings.toBuilder().removeFavorites(index).build()
                }
            }
        }

        Column {
            data.favoritesList.forEachIndexed { index, favorite ->
                SettingsItem(
                    title = stringResource(
                        R.string.pref_telephone_favorite_title, index + 1, favorite.name
                    ),
                    description = favorite.number,
                    icon = Icons.Default.Star,
                    modifier = Modifier.clickable { launchPicker(index) },
                    content = {
                        IconButton(onClick = { removeFavorite(index) }) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = stringResource(
                                    R.string.pref_telephone_favorite_remove
                                ),
                            )
                        }
                    },
                )

                StringSetting(
                    title = stringResource(R.string.pref_telephone_favorite_alias),
                    descriptionWhenEmpty = stringResource(
                        R.string.pref_telephone_favorite_alias_empty
                    ),
                ).Render(
                    value = favorite.alias,
                    onValueChange = { alias ->
                        updateFavorite(index) { it.setAlias(alias.trim()) }
                    },
                )
            }

            if (data.favoritesCount < MAX_FAVORITES) {
                SettingsItem(
                    title = stringResource(R.string.pref_telephone_favorite_add),
                    description = stringResource(
                        R.string.pref_telephone_favorite_add_description,
                        data.favoritesCount,
                        MAX_FAVORITES,
                    ),
                    icon = Icons.Default.PersonAdd,
                    modifier = Modifier.clickable { launchPicker(data.favoritesCount) },
                )
            }
        }
    }
}
