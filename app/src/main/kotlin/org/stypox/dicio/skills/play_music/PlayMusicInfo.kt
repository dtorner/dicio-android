package org.stypox.dicio.skills.play_music

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStore
import kotlinx.coroutines.launch
import org.dicio.skill.context.SkillContext
import org.dicio.skill.skill.Skill
import org.dicio.skill.skill.SkillInfo
import org.stypox.dicio.R
import org.stypox.dicio.sentences.Sentences
import org.stypox.dicio.settings.ui.SettingsItem
import org.stypox.dicio.settings.ui.StringSetting

object PlayMusicInfo : SkillInfo("play_music") {
    /** How many music favorites can be configured in settings. */
    const val MAX_FAVORITES = 10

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

    // no need to use Hilt injection here, let DataStore take care of handling the singleton itself
    internal val Context.playMusicDataStore by dataStore(
        fileName = "skill_settings_play_music.pb",
        serializer = SkillSettingsPlayMusicSerializer,
        corruptionHandler = ReplaceFileCorruptionHandler {
            SkillSettingsPlayMusicSerializer.defaultValue
        },
    )

    override val renderSettings: @Composable () -> Unit get() = @Composable {
        val context = LocalContext.current
        val dataStore = context.playMusicDataStore
        val data by dataStore.data.collectAsState(SkillSettingsPlayMusicSerializer.defaultValue)
        val scope = rememberCoroutineScope()

        fun updateFavorite(index: Int, update: (MusicFavorite.Builder) -> Unit) {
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

        val unnamed = stringResource(R.string.pref_play_music_favorite_unnamed)

        Column {
            StringSetting(
                title = stringResource(R.string.pref_play_music_default_query),
                descriptionWhenEmpty = stringResource(
                    R.string.pref_play_music_default_query_empty
                ),
            ).Render(
                value = data.defaultQuery,
                onValueChange = { v ->
                    scope.launch {
                        dataStore.updateData {
                            it.toBuilder().setDefaultQuery(v.trim()).build()
                        }
                    }
                },
            )

            StringSetting(
                title = stringResource(R.string.pref_play_music_youtube_api_key),
                description = stringResource(R.string.pref_play_music_youtube_api_key_set),
                descriptionWhenEmpty = stringResource(
                    R.string.pref_play_music_youtube_api_key_empty
                ),
                // don't show the whole key on screen (screenshots, people around)
                displayValue = { key ->
                    if (key.length <= 8) "••••" else key.take(4) + "••••" + key.takeLast(4)
                },
            ).Render(
                value = data.youtubeApiKey,
                onValueChange = { v ->
                    scope.launch {
                        dataStore.updateData {
                            it.toBuilder().setYoutubeApiKey(v.trim()).build()
                        }
                    }
                },
            )

            StringSetting(
                title = stringResource(R.string.pref_play_music_youtube_package),
                descriptionWhenEmpty = stringResource(
                    R.string.pref_play_music_youtube_package_empty
                ),
            ).Render(
                value = data.youtubeMusicPackage,
                onValueChange = { v ->
                    scope.launch {
                        dataStore.updateData {
                            it.toBuilder().setYoutubeMusicPackage(v.trim()).build()
                        }
                    }
                },
            )

            // diagnosis: runs exactly the same checks as a spoken request, and shows the result
            var testResult by remember { mutableStateOf<String?>(null) }
            SettingsItem(
                title = stringResource(R.string.pref_play_music_youtube_test),
                description = testResult
                    ?: stringResource(R.string.pref_play_music_youtube_test_description),
                modifier = Modifier.clickable {
                    testResult = "…"
                    scope.launch { testResult = MusicLauncher.diagnoseYouTube(context) }
                },
            )

            data.favoritesList.forEachIndexed { index, favorite ->
                // key: so that each row's dialogs follow their favorite when one is removed
                key(index, data.favoritesCount) {
                    SettingsItem(
                        title = stringResource(
                            R.string.pref_play_music_favorite_title,
                            index + 1,
                            favorite.alias.ifBlank { unnamed },
                        ),
                        icon = Icons.Default.Star,
                        content = {
                            IconButton(onClick = {
                                scope.launch {
                                    dataStore.updateData { settings ->
                                        if (index !in 0 until settings.favoritesCount) {
                                            return@updateData settings
                                        }
                                        settings.toBuilder().removeFavorites(index).build()
                                    }
                                }
                            }) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = stringResource(
                                        R.string.pref_play_music_favorite_remove
                                    ),
                                )
                            }
                        },
                    )

                    StringSetting(
                        title = stringResource(R.string.pref_play_music_favorite_alias),
                        descriptionWhenEmpty = stringResource(
                            R.string.pref_play_music_favorite_alias_empty
                        ),
                    ).Render(
                        value = favorite.alias,
                        onValueChange = { v -> updateFavorite(index) { it.setAlias(v.trim()) } },
                    )

                    StringSetting(
                        title = stringResource(R.string.pref_play_music_favorite_query),
                        descriptionWhenEmpty = stringResource(
                            R.string.pref_play_music_favorite_query_empty
                        ),
                    ).Render(
                        value = favorite.query,
                        onValueChange = { v -> updateFavorite(index) { it.setQuery(v.trim()) } },
                    )

                    StringSetting(
                        title = stringResource(R.string.pref_play_music_favorite_app),
                        descriptionWhenEmpty = stringResource(
                            R.string.pref_play_music_favorite_app_empty
                        ),
                    ).Render(
                        value = favorite.app,
                        onValueChange = { v -> updateFavorite(index) { it.setApp(v.trim()) } },
                    )
                }
            }

            if (data.favoritesCount < MAX_FAVORITES) {
                SettingsItem(
                    title = stringResource(R.string.pref_play_music_favorite_add),
                    description = stringResource(
                        R.string.pref_play_music_favorite_add_description,
                        data.favoritesCount,
                        MAX_FAVORITES,
                    ),
                    icon = Icons.Default.Add,
                    modifier = Modifier.clickable {
                        scope.launch {
                            dataStore.updateData { settings ->
                                if (settings.favoritesCount >= MAX_FAVORITES) {
                                    return@updateData settings
                                }
                                settings.toBuilder()
                                    .addFavorites(MusicFavorite.getDefaultInstance())
                                    .build()
                            }
                        }
                    },
                )
            }
        }
    }
}
