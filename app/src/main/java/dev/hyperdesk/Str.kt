package dev.hyperdesk

/** User-facing strings: EN (upstream) + RU (local). `s` picks by Prefs.lang. */
object Str {
    fun s(en: String, ru: String): String = if (Prefs.lang == "en") en else ru
}
