package com.lagradost.cloudstream4.desktop.download

import com.lagradost.cloudstream4.desktop.data.SettingsStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/** The audio and subtitles to download, by name. */
class TrackChoice(val audio: Set<String>, val subtitles: Set<String>, val forWholeTitle: Boolean = false)

/** Asks which tracks a download should have. [audio] and [subtitles] are the names to pick from. */
class TrackQuestion(
    val id: String,
    val title: String,
    val audio: List<String>,
    val subtitles: List<String>,
    /** What Settings would pick, already ticked. */
    val suggested: TrackChoice,
    /** More unfinished downloads of the same title, which can get the same answer. */
    val others: Int,
) {
    internal val answer = CompletableDeferred<TrackChoice>()
}

/** Which languages downloads are saved with: from Settings, or asked each time. */
object DownloadTracks {
    /** The Settings value for every language, instead of their own names ("hindi"). */
    const val ALL = "all"
    val LANGUAGES = listOf(
        "English", "Hindi", "Urdu", "Tamil", "Telugu", "Malayalam", "Kannada", "Bengali", "Marathi", "Punjabi", "Arabic",
        "Spanish", "French", "German", "Italian", "Portuguese", "Russian", "Turkish", "Indonesian", "Japanese", "Korean", "Chinese",
    )

    private val _question = MutableStateFlow<TrackQuestion?>(null)
    val question: StateFlow<TrackQuestion?> = _question.asStateFlow()

    /** Waits for the user's answer. Only one at a time (see DownloadManager.chooseTracks). */
    internal suspend fun ask(question: TrackQuestion): TrackChoice {
        _question.value = question
        try {
            return question.answer.await()
        } finally {
            _question.value = null
        }
    }

    fun answer(question: TrackQuestion, choice: TrackChoice) {
        question.answer.complete(choice)
    }

    /** The audio Settings asks for. A stream with none of those languages gives the one it normally plays, never silence. */
    internal fun audioFromSettings(names: List<Pair<String, String?>>, usual: Int): Set<String> {
        val wanted = SettingsStore.state.value.downloadAudio
        if (ALL in wanted) return names.mapTo(mutableSetOf()) { it.first }
        return names.filter { (name, code) -> wanted.any { isLanguage(it, name, code) } }.mapTo(mutableSetOf()) { it.first }
            .ifEmpty { setOfNotNull(names.getOrNull(usual)?.first) }
    }

    internal fun subtitlesFromSettings(names: List<Pair<String, String?>>): Set<String> {
        val wanted = SettingsStore.state.value.downloadSubtitles
        // Sites list the same language many times over
        val matching = if (ALL in wanted) names.take(12)
        else wanted.flatMap { language -> names.filter { (name, code) -> isLanguage(language, name, code) }.take(3) }
        return matching.mapTo(mutableSetOf()) { it.first }
    }

    /** Whether a track called [name] with the language [code] ("hi", "hin", "hi-IN") is in [language] ("hindi"). */
    internal fun isLanguage(language: String, name: String, code: String?): Boolean =
        Regex("(?<!\\p{L})${Regex.escape(language)}(?!\\p{L})").containsMatchIn(name.lowercase()) ||
            listOfNotNull(code, name).any { englishName(it) == language }

    /** "hi", "hin" and "hi-IN" are "hindi". */
    private fun englishName(code: String): String? = ENGLISH_NAMES[code.trim().substringBefore('-').substringBefore('_').lowercase()]

    /** "hin" for "Hindi" or "Hindi [CC]", which is how a video file names a language. */
    internal fun codeOf(name: String): String? =
        name.lowercase().split(Regex("[^\\p{L}]+")).firstNotNullOfOrNull { word -> ENGLISH_NAMES.entries.firstOrNull { it.key.length == 3 && it.value == word }?.key }

    private val ENGLISH_NAMES: Map<String, String> by lazy {
        buildMap {
            for (two in Locale.getISOLanguages()) {
                val locale = Locale(two)
                val name = locale.getDisplayLanguage(Locale.ENGLISH).lowercase()
                put(two, name)
                runCatching { put(locale.isO3Language, name) }
            }
        }
    }
}
