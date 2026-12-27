package io.github.artogai.graypipe

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.artogai.graypipe.core.PlaybackPreferences
import io.github.artogai.graypipe.core.SearchItem
import io.github.artogai.graypipe.core.SearchRegion
import io.github.artogai.graypipe.core.SearchVideo
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet

/** Viewer settings. */
internal data class Settings(
    val autoHeight: Int = 1080,
    val localAudio: Boolean = false,
    /** Unset search language and country follow the device on every request. */
    val language: String? = null,
    val country: String? = null,
    val upcoming: Boolean = false,
    val members: Boolean = false,
    val autoplay: Boolean = true,
) {
    val region get() = SearchRegion(language, country)
    /** Lists hide what cannot play unless the viewer asked for it. */
    fun shows(item: SearchItem) = item !is SearchVideo || (upcoming || !item.upcoming) && (members || !item.members)
    fun playback() = PlaybackPreferences(autoHeight, Locale.getDefault().language.takeIf { localAudio && it.isNotBlank() },
        autoplay)
}

internal val qualities = listOf(720, 1080, 1440, Int.MAX_VALUE)

// The values YouTube accepts, from https://www.youtube.com/picker_ajax?action_language_json=1 and
// action_country_json=1, as listed by NewPipe Extractor.
internal val languages = listOf(
    "af", "am", "ar", "az", "be", "bg", "bn", "bs", "ca", "cs", "da", "de", "el", "en", "en-GB", "es", "es-419",
    "es-US", "et", "eu", "fa", "fi", "fil", "fr", "fr-CA", "gl", "gu", "hi", "hr", "hu", "hy", "id", "is", "it", "iw",
    "ja", "ka", "kk", "km", "kn", "ko", "ky", "lo", "lt", "lv", "mk", "ml", "mn", "mr", "ms", "my", "ne", "nl", "no",
    "pa", "pl", "pt", "pt-PT", "ro", "ru", "si", "sk", "sl", "sq", "sr", "sr-Latn", "sv", "sw", "ta", "te", "th", "tr",
    "uk", "ur", "uz", "vi", "zh-CN", "zh-HK", "zh-TW", "zu",
)
internal val countries = listOf(
    "DZ", "AR", "AU", "AT", "AZ", "BH", "BD", "BY", "BE", "BO", "BA", "BR", "BG", "KH", "CA", "CL", "CO", "CR", "HR",
    "CY", "CZ", "DK", "DO", "EC", "EG", "SV", "EE", "FI", "FR", "GE", "DE", "GH", "GR", "GT", "HN", "HK", "HU", "IS",
    "IN", "ID", "IQ", "IE", "IL", "IT", "JM", "JP", "JO", "KZ", "KE", "KW", "LA", "LV", "LB", "LY", "LI", "LT", "LU",
    "MY", "MT", "MX", "ME", "MA", "NP", "NL", "NZ", "NI", "NG", "MK", "NO", "OM", "PK", "PA", "PG", "PY", "PE", "PH",
    "PL", "PT", "PR", "QA", "RO", "RU", "SA", "SN", "RS", "SG", "SK", "SI", "ZA", "KR", "ES", "LK", "SE", "CH", "TW",
    "TZ", "TH", "TN", "TR", "UG", "UA", "AE", "GB", "US", "UY", "VE", "VN", "YE", "ZW",
)

internal class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(read())
    val current: StateFlow<Settings> = state.asStateFlow()
    val value get() = state.value

    // Ignore values a later version no longer offers.
    private fun read() = Settings(
        autoHeight = prefs.getInt("auto_height", 1080).takeIf { it in qualities } ?: 1080,
        localAudio = prefs.getBoolean("local_audio", false),
        language = prefs.getString("search_language", null)?.takeIf { it in languages },
        country = prefs.getString("search_country", null)?.takeIf { it in countries },
        upcoming = prefs.getBoolean("upcoming", false),
        members = prefs.getBoolean("members_only", false),
        autoplay = prefs.getBoolean("playlist_autoplay", true),
    )

    fun update(change: Settings.() -> Settings) {
        val next = state.updateAndGet(change)
        prefs.edit()
            .putInt("auto_height", next.autoHeight)
            .putBoolean("local_audio", next.localAudio)
            .putString("search_language", next.language)
            .putString("search_country", next.country)
            .putBoolean("upcoming", next.upcoming)
            .putBoolean("members_only", next.members)
            .putBoolean("playlist_autoplay", next.autoplay)
            .apply()
    }
}

internal val LocalSettings = staticCompositionLocalOf { Settings() }

private fun String.capital() = replaceFirstChar { it.titlecase(Locale.getDefault()) }
private fun languageName(tag: String) = Locale.forLanguageTag(tag).getDisplayName(Locale.getDefault()).capital()
private fun countryName(code: String) = Locale.Builder().setRegion(code).build().getDisplayCountry(Locale.getDefault()).capital()

private class Choice(val title: Int, val options: List<String>, val selected: Int, val pick: (Int) -> Unit)

@Composable
internal fun SettingsScreen(store: SettingsStore, subscriptions: SubscriptionModel, close: () -> Unit) {
    val settings by store.current.collectAsStateWithLifecycle()
    var choice by remember { mutableStateOf<Choice?>(null) }
    val device = Locale.getDefault()
    val best = stringResource(R.string.best_quality)
    fun quality(height: Int) = if (height == Int.MAX_VALUE) best else "${height}p"
    val deviceLanguage = stringResource(R.string.follow_device, device.getDisplayLanguage(device).capital())
    val deviceCountry = stringResource(R.string.follow_device, device.getDisplayCountry(device).capital().ifBlank { "—" })
    val original = stringResource(R.string.original_audio)
    val local = stringResource(R.string.device_audio, device.getDisplayLanguage(device).capital())
    // Sort by the names the viewer reads. Keep the device choice first.
    val languageOptions = remember(device) { languages.sortedBy { languageName(it) } }
    val countryOptions = remember(device) { countries.sortedBy { countryName(it) } }
    Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
        Action(R.drawable.ic_back, R.string.back, close)
        Text(stringResource(R.string.settings), style = MaterialTheme.typography.titleLarge)
    }
    LazyColumn(Modifier.fillMaxSize()) {
        item { Header(R.string.playback_settings) }
        item {
            Entry(stringResource(R.string.auto_quality_limit), quality(settings.autoHeight)) {
                choice = Choice(R.string.auto_quality_limit, qualities.map(::quality), qualities.indexOf(settings.autoHeight)) {
                    store.update { copy(autoHeight = qualities[it]) }
                }
            }
        }
        item {
            Entry(stringResource(R.string.audio_language), if (settings.localAudio) local else original) {
                choice = Choice(R.string.audio_language, listOf(original, local), if (settings.localAudio) 1 else 0) {
                    store.update { copy(localAudio = it == 1) }
                }
            }
        }
        item {
            Toggle(R.string.playlist_autoplay, R.string.playlist_autoplay_detail, settings.autoplay) {
                store.update { copy(autoplay = it) }
            }
        }
        item { Header(R.string.search_settings) }
        item {
            Entry(stringResource(R.string.search_language), settings.language?.let(::languageName) ?: deviceLanguage) {
                choice = Choice(R.string.search_language, listOf(deviceLanguage) + languageOptions.map(::languageName),
                    settings.language?.let { languageOptions.indexOf(it) + 1 } ?: 0) {
                    store.update { copy(language = languageOptions.getOrNull(it - 1)) }
                }
            }
        }
        item {
            Entry(stringResource(R.string.search_country), settings.country?.let(::countryName) ?: deviceCountry) {
                choice = Choice(R.string.search_country, listOf(deviceCountry) + countryOptions.map(::countryName),
                    settings.country?.let { countryOptions.indexOf(it) + 1 } ?: 0) {
                    store.update { copy(country = countryOptions.getOrNull(it - 1)) }
                }
            }
        }
        item {
            Toggle(R.string.show_upcoming, R.string.show_upcoming_detail, settings.upcoming) {
                store.update { copy(upcoming = it) }
            }
        }
        item {
            Toggle(R.string.show_members, R.string.show_members_detail, settings.members) {
                store.update { copy(members = it) }
            }
        }
        item { Header(R.string.subscriptions) }
        item { SubscriptionTransfer(subscriptions) }
        item { Header(R.string.diagnostics) }
        item { LogExport() }
    }
    choice?.let { current ->
        AlertDialog(
            onDismissRequest = { choice = null },
            title = { Text(stringResource(current.title)) },
            text = {
                LazyColumn {
                    itemsIndexed(current.options) { index, option ->
                        Row(Modifier.fillMaxWidth().clickable { current.pick(index); choice = null }
                            .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(index == current.selected, null)
                            Text(option, Modifier.padding(start = 12.dp))
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { choice = null }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
}

@Composable
private fun Header(label: Int) {
    Text(stringResource(label), Modifier.padding(start = 16.dp, top = 20.dp, bottom = 4.dp),
        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
}

@Composable
private fun Toggle(title: Int, detail: Int, on: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { change(!on) }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(detail), color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
        }
        Switch(on, change, Modifier.padding(start = 12.dp))
    }
}

@Composable
internal fun Entry(title: String, value: String?, enabled: Boolean = true, click: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = click).heightIn(min = 56.dp)
        .padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.Center) {
        Text(title, color = if (enabled) Color.Unspecified else Color.Gray, style = MaterialTheme.typography.bodyLarge)
        if (value != null) Text(value, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
    }
}
