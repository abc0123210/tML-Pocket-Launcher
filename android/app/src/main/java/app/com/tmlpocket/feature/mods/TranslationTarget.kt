package app.com.tmlpocket.feature.mods

internal object TranslationTarget {
    val supported = linkedSetOf("zh-Hans", "ru", "es", "pt")
    fun effective(fixed: String, launcher: String): String = fixed.ifEmpty {
        when (launcher) {
            "zh", "zh-CN" -> "zh-Hans"
            else -> launcher
        }
    }
}
