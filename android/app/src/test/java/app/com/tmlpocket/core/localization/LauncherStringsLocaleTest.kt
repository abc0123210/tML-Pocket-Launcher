package app.com.tmlpocket.core.localization

import app.com.tmlpocket.feature.launcher.PE_TEXTURES_UNAVAILABLE
import java.io.BufferedInputStream
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.json.JSONObject
import org.w3c.dom.Element
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.tukaani.xz.XZInputStream

class LauncherStringsLocaleTest {
    private val sourceRoot = listOf(File("src/main"), File("app/src/main"), File("android/app/src/main"))
        .first { it.resolve("assets/launcher-strings.xz").isFile }

    private val catalog by lazy {
        val asset = sourceRoot.resolve("assets/launcher-strings.xz")
        XZInputStream(BufferedInputStream(asset.inputStream())).bufferedReader(Charsets.UTF_8).use {
            JSONObject(it.readText())
        }
    }

    @Test
    fun everyLauncherStringHasCompleteTranslationsAndMatchingPlaceholders() {
        val source = catalog.getJSONArray("k")
        val keys = (0 until source.length()).map(source::getString)
        assertTrue(keys.isNotEmpty() && keys.none(String::isBlank))
        assertEquals(keys, (0 until keys.size).map(catalog.getJSONArray("en")::getString))
        assertEquals("Duplicate launcher keys", keys.size, keys.toSet().size)
        val fields = Regex("""\{[A-Za-z0-9_]+\}""")
        fun placeholders(text: String) = fields.findAll(text).map { it.value }.sorted().toList()
        for (locale in listOf("en", "zh", "ru", "es", "pt")) {
            val translations = catalog.getJSONArray(locale)
            assertEquals(locale, keys.size, translations.length())
            keys.forEachIndexed { i, key ->
                val value = translations.getString(i)
                assertTrue("Empty $locale translation for $key", value.isNotBlank())
                assertEquals("$locale placeholders for $key", placeholders(key), placeholders(value))
            }
        }
    }

    @Test
    fun englishFallbackAndLegacyMessagesPreserveArgumentOrder() {
        val strings = LauncherCatalog(catalog)
        val settings = localeFixture("settings").trim('"')
        assertEquals(settings, strings.translate("zh-CN", "Settings"))
        assertEquals("Settings", strings.translate("xx", settings))
        assertEquals("Settings", strings.translate("en", "Settings"))
        assertEquals("Custom file 123", strings.translate("zh", "Custom file 123"))
        val message = "Downloading v1.0 from Example…"
        assertEquals(localeFixture("progress"), strings.translate("zh", message))
        assertEquals(message, strings.translate("en", localeFixture("progress")))
        for (locale in listOf("zh", "ru", "es", "pt")) {
            val translated = strings.translate(locale, message)
            assertTrue(translated.contains("v1.0") && translated.contains("Example"))
        }
    }

    @Test
    fun translationPackageManagementKeysExistInEveryLocale() {
        val required = listOf(
            "Follow launcher",
            "Russian",
            "Spanish",
            "Portuguese",
            "English",
            "Target language",
            "Currently managing",
            "Installed languages",
            "Models, dictionaries, rules, and corrections",
            "Corrections",
            "Names",
            "Full descriptions",
            "Passages",
            "Global",
            "{count} entries",
            "Export translation package",
            "Import corrections",
            "Clear translation cache",
            "Delete current language package…",
            "Full package export includes resources, original text, and your corrections.",
            "Review import",
            "Added",
            "Overwritten",
            "Identical",
            "Invalid rows",
            "Duplicate rows",
            "Skip invalid rows and continue?",
            "No valid corrections to import.",
            "A damaged export was isolated. You can export again.",
            "No translation package is installed for this language. Showing original text.",
            "Wrong language",
            "Preview expired. Review the changes again.",
            "Unsupported translation policy",
            "Not enough storage",
            "Correction text exceeds the 256 KiB limit.",
            "Corrections exceed 16 MiB or 100,000 rows. Export corrections before reducing the total.",
            "Corrections for {language} exceed one file. Save a ZIP of JSONL parts. Unzip it and import selected parts within the limit.",
            "Local corrections not listed here will be kept.",
            "Could not load the translation policy.",
            "The translation policy failed.",
            "Invalid translation response.",
            "Translation model failed.",
            "Translation test failed",
            "Reinstall the missing translation package",
            "Export failed. The destination may contain an incomplete file.",
            "The saved export is unavailable.",
            "Export verified. The private copy could not be removed.",
            "Export failed. The incomplete file was removed.",
            "A private copy for {language} is ready. Choose a new file to retry, or discard the copy.",
            "Translation failed. Showing original text.",
            "Invalid translation package",
            "Invalid corrections file",
            "Full description correction",
            "This affects every exact match everywhere.",
            "Show source text",
            "Translation package exported",
            "Corrections imported",
            "This will replace the installed translation resources.",
            "Translation",
            "Hide source text",
            "Add global correction",
            "Discard unsaved correction?",
            "Discard",
            "Reset correction?",
            "Export translation package?",
            "Correction file · JSONL",
            "Previous source",
            "Current source",
            "No text to paste",
            "A translation operation was interrupted; uncommitted data was discarded.",
        )
        val keys = catalog.getJSONArray("k")
        val index = (0 until keys.length()).associateBy { keys.getString(it) }
        for (key in required) {
            val offset = index.getValue(key)
            for (locale in listOf("en", "zh", "ru", "es", "pt")) {
                assertTrue("$locale: $key", catalog.getJSONArray(locale).getString(offset).isNotBlank())
            }
        }
    }

    @Test
    fun translationExtensionControlsAreLocalized() {
        val strings = LauncherCatalog(catalog)
        for (key in listOf(
            "Translation memory",
            "Correct a translation",
            "Mod name", "Mod description", "No editable passages",
            "Only the translated name of this Workshop item will change. Keep all numbers.",
            "Remove the name correction?",
            "Select an original passage",
            "Applies only to matching text in this Workshop overview. Keep all numbers and symbols.",
            "Reset correction",
            "Remove this passage's correction?",
            "Could not update this correction. Try again.",
            "Show full description",
            "Save",
            "Export corrections",
            "Clear translations",
            "Corrections exported",
            "No saved corrections",
            "Exact text on all pages. Leave the translation blank to remove a correction.",
            "Original English",
            "Chinese translation",
            "Check the English text, numbers and formatting.",
            "Clear cached translations? Your corrections will be kept.",
            "Offline translation", "Translation package", "Automatic translation", "Not imported", "Imported",
            "Delete translation package", "Import translation package", "Translation package imported",
            "Automatically translate into the current launcher language", "Translating", "Show translation", "Show original",
            "Translation package unavailable", "Remove installed translation package?", "Translation package · ZIP",
            "Could not import the translation package. Check the ZIP file and try again.",
            "Search corrections", "All", "No matching corrections",
            "Remove installed translation package for {language}? Your corrections will be kept.",
            "This older correction file has no language field. Confirm that it belongs to this language.",
            "New correction",
            "Full correction is active. Passage corrections are hidden until reset.",
            "The original description changed. Your correction was kept.",
            "Paste full translation",
            "Install and manage this language",
            "Install only; keep current management language",
            "This package is for {language}. Your translation target and launcher language will not change.",
            "Choose files", "Search current folder", "Sort files", "Storage location", "Root folder",
            "No supported files in this folder", "Grant file access", "Processing…", "Import", "Delete", "Cancel",
        )) {
            assertEquals(key, strings.translate("en", key))
            for (locale in listOf("zh-CN", "ru", "es", "pt")) {
                assertTrue("$locale: $key", strings.translate(locale, key) != key)
            }
        }
    }

    @Test
    fun sharedStorageNoticesAreTranslated() {
        val strings = LauncherCatalog(catalog)
        for (notice in listOf(
            "Grant access to use shared storage. After a reinstall or clearing app data, only characters, worlds and mod files are kept. Settings and backups are deleted.",
            "Export backups outside the launcher folder before reinstalling or clearing app data. Shared storage keeps only characters, worlds and mod files.",
        )) {
            for (locale in listOf("zh-CN", "ru", "es", "pt")) assertTrue(locale, strings.translate(locale, notice) != notice)
        }
    }

    @Test
    fun missingPeTexturesHintIsLocalizedForEveryLauncherLanguage() {
        val strings = LauncherCatalog(catalog)
        for (locale in listOf("zh-CN", "ru", "es", "pt")) {
            val hint = strings.translate(locale, PE_TEXTURES_UNAVAILABLE)
            assertTrue(locale, hint != PE_TEXTURES_UNAVAILABLE && "Terraria Mobile" in hint)
        }
    }

    @Test
    fun androidStringsHaveMatchingKeysAndFormatArguments() {
        val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        fun strings(directory: String): Map<String, String> {
            val nodes = parser.parse(sourceRoot.resolve("res/$directory/strings.xml")).getElementsByTagName("string")
            return buildMap {
                for (i in 0 until nodes.length) {
                    val node = nodes.item(i) as Element
                    if (node.getAttribute("translatable") == "false") continue
                    val key = node.getAttribute("name")
                    assertTrue("$directory empty $key", node.textContent.isNotBlank())
                    assertTrue("$directory duplicate $key", put(key, node.textContent) == null)
                }
            }
        }
        val args = Regex("""%(?:\d+\$)?[a-zA-Z]""")
        fun formats(text: String) = args.findAll(text.replace("%%", "")).map { it.value }.sorted().toList()
        val defaults = strings("values")
        val languageKeys = listOf("settings_language", "settings_system_language")
        assertEquals(listOf("Language", "System language"), languageKeys.map(defaults::getValue))
        for (locale in listOf("zh-rCN", "ru", "es", "pt")) {
            val local = strings("values-$locale")
            assertEquals(locale, defaults.keys, local.keys)
            for (key in languageKeys) {
                assertTrue("$locale untranslated $key", local.getValue(key) != defaults.getValue(key))
            }
            assertTrue(
                "$locale needs distinct navigation and selector labels",
                local.getValue("settings_language") != local.getValue("settings_system_language"),
            )
            for ((key, value) in local) {
                assertEquals("$locale $key", formats(defaults.getValue(key)), formats(value))
            }
        }
    }

    @Test
    fun systemPointerSettingIsLocalized() {
        val strings = LauncherCatalog(catalog)
        for (source in listOf(
            "Hide system mouse pointer",
            "Hide the Android pointer when using a physical mouse or trackpad in-game, keeping Terraria's own pointer. Applies on the next game launch.",
        )) {
            for (locale in listOf("zh", "ru", "es", "pt")) {
                assertTrue(locale, strings.translate(locale, source) != source)
            }
        }
    }

    @Test
    fun performanceSettingsHaveTranslationsInAllSupportedLocales() {
        val root = catalog
        val keys = root.getJSONArray("k")
        val locales = listOf("en", "zh", "ru", "es", "pt")
        val indexByKey = buildMap {
            for (i in 0 until keys.length()) put(keys.getString(i), i)
        }
        for (locale in locales) {
            assertEquals(keys.length(), root.getJSONArray(locale).length())
        }
        for (source in REQUIRED_PERFORMANCE_STRINGS) {
            val index = indexByKey[source]
            assertTrue("Missing translation key: $source", index != null)
            for (locale in locales) {
                assertTrue(
                    "Missing $locale translation: $source",
                    root.getJSONArray(locale).optString(index!!).isNotBlank(),
                )
            }
        }
    }

    private companion object {
        val REQUIRED_PERFORMANCE_STRINGS = listOf(
            "Performance Profile",
            "High performance",
            "Max",
            "Extreme performance",
            "Custom performance",
            "Recommended profile: Balanced",
            "CPU scheduling",
            "ADPF Frame Target",
            "Thermal Policy",
            ".NET GC Budget",
            "System default",
            "Performance-core affinity",
            "Performance cores + boost",
            "Extreme priority boost",
            "115% relaxed",
            "100% standard",
            "92% active",
            "85% aggressive",
            "78% extreme",
            "Close",
            "Earlier load reduction",
            "Standard steps",
            "Delayed load reduction",
            "System protection only",
            "Extreme protection",
            "Gentle compaction",
            "Low latency",
            "Large Gen0",
            "Maximum Gen0",
            "Extreme Gen0",
            "Controls game-main-thread core affinity and scheduling priority.",
            "Frame-time budget reported to the system power manager. Lower values are more aggressive.",
            "Controls the launcher threshold for reducing load as the device heats up.",
            "Adjusts CoreCLR managed-heap compaction and Gen0 memory budget.",
            "Extreme performance maximizes CPU priority, ADPF frame targets, GPU clocks, and GC headroom. A cooling fan is recommended.",
            "This custom profile includes aggressive max/ultra settings. The device may heat up faster and use more power.",
            "Performance-core affinity + main-thread priority boost (nice=-4)",
            "Performance-core affinity + extreme main-thread priority (nice=-6)",
            "Extreme target (78% frame budget)",
            "Extreme Gen0 headroom + 99% high-memory threshold",
        )
    }
}
