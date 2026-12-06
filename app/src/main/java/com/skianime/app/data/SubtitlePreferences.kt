package com.skianime.app.data

data class SubtitlePreferences(
    val enabled: Boolean = true,
    val language: String = "",
    val scale: Float = 1f,
    val background: Boolean = true,
    val offsetMs: Int = 0
)

internal fun preferredSubtitle(options: List<Subtitle>, prefs: SubtitlePreferences): Subtitle? {
    if (!prefs.enabled) return null
    val language = prefs.language.substringBefore('-').lowercase()
    return options.firstOrNull { language.isNotBlank() && it.language.substringBefore('-').equals(language, true) }
        ?: options.firstOrNull { it.isDefault }
        ?: options.firstOrNull { it.language.startsWith("en", true) }
        ?: options.firstOrNull()
}
