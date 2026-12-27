// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser

import android.app.LocaleConfig
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import app.miru.player.R as PlayerR
import app.miru.settings.R as SettingsR
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Resolve packaged resources without changing the phone's settings or the user's app locale. */
@RunWith(AndroidJUnit4::class)
class LocalizationTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val languages = mapOf(
        "en" to "App language",
        "zh-Hans" to "应用语言",
        "zh-Hant" to "應用程式語言",
        "ja" to "アプリの言語",
        "ko" to "앱 언어",
        "es" to "Idioma de la aplicación",
        "pt" to "Idioma do app",
        "fr" to "Langue de l’application",
        "de" to "App-Sprache",
        "ar" to "لغة التطبيق",
        "ru" to "Язык приложения",
        "id" to "Bahasa aplikasi",
        "it" to "Lingua dell’app",
        "tr" to "Uygulama dili",
        "vi" to "Ngôn ngữ ứng dụng",
        "th" to "ภาษาของแอป",
    )

    private fun resourcesFor(tag: String): Resources {
        val config = Configuration().apply { setLocales(LocaleList.forLanguageTags(tag)) }
        return context.createConfigurationContext(config).resources
    }

    @Test fun allLanguagesResolveLabelsAndFormatPlayerAndTabMessages() {
        for ((tag, expected) in languages) {
            val resources = resourcesFor(tag)
            assertEquals(tag, expected, resources.getString(SettingsR.string.app_language))
            val closed = resources.getString(R.string.closed_tab_named, "Miru-test")
            assertTrue(tag, closed.contains("Miru-test"))
            val volume = resources.getString(PlayerR.string.player_volume, 45)
            assertTrue(tag, volume.contains('%') && volume.any { it.isDigit() })
            for (count in listOf(0, 1, 2, 3, 11, 100)) {
                val message = resources.getQuantityString(R.plurals.closed_tabs_count, count, count)
                assertTrue("$tag ($count)", message.isNotBlank() && '%' !in message)
            }
        }
    }

    @Test fun regionAndLegacyLanguageTagsSelectTheExpectedResources() {
        val cases = mapOf(
            "zh-CN" to "zh-Hans",
            "zh-TW" to "zh-Hant",
            "zh-HK" to "zh-Hant",
            "id-ID" to "id",
            "in-ID" to "id",
            "nl-NL" to "en",
        )
        for ((tag, expected) in cases) {
            assertEquals(tag, languages.getValue(expected), resourcesFor(tag).getString(SettingsR.string.app_language))
        }
    }

    @Test fun arabicUsesRtlAndDevicePluralRules() {
        val arabic = resourcesFor("ar-EG")
        val english = resourcesFor("en-US")
        assertEquals(View.LAYOUT_DIRECTION_RTL, arabic.configuration.layoutDirection)
        assertEquals(View.LAYOUT_DIRECTION_LTR, english.configuration.layoutDirection)
        val id = R.plurals.closed_tabs_count
        assertTrue(arabic.getQuantityString(id, 3, 3).contains("علامات تبويب"))
        assertTrue(arabic.getQuantityString(id, 11, 11).contains("علامة تبويب"))
        assertEquals("Closed 1 tab", english.getQuantityString(id, 1, 1))
        assertEquals("Closed 2 tabs", english.getQuantityString(id, 2, 2))
    }

    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun androidLanguagePickerRecognizesTheDeclaredLocales() {
        val config = LocaleConfig(context)
        assertEquals(LocaleConfig.STATUS_SUCCESS, config.status)
        val expected = LocaleList.forLanguageTags(languages.keys.joinToString(","))
        val actual = config.supportedLocales?.toLanguageTags()?.split(',')?.toSet()
        assertEquals(expected.toLanguageTags().split(',').toSet(), actual)
    }
}
