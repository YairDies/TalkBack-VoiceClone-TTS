// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts

import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Audio8-TTS-Realistic lists 23 languages. Android's TTS API speaks ISO 639-2 codes, so this
 * maps the aliases TalkBack commonly sends to the model's language tags.
 */
object LanguageSupport {
    private val iso3ToTag = mapOf(
        "eng" to "en", "spa" to "es", "fra" to "fr", "fre" to "fr", "deu" to "de", "ger" to "de",
        "ita" to "it", "por" to "pt", "rus" to "ru", "jpn" to "ja", "kor" to "ko",
        "zho" to "zh", "chi" to "zh", "cmn" to "zh", "yue" to "yue", "ara" to "ar",
        "hin" to "hi", "fin" to "fi", "ind" to "id", "msa" to "ms", "may" to "ms",
        "nld" to "nl", "dut" to "nl", "nor" to "no", "pol" to "pl", "swe" to "sv",
        "tha" to "th", "tur" to "tr", "vie" to "vi",
    )

    fun languageTag(lang: String?): String? = lang?.lowercase(Locale.ROOT)?.let(iso3ToTag::get)

    fun isSupported(lang: String?): Boolean = languageTag(lang) != null

    fun availability(lang: String?, country: String?, variant: String?): Int {
        if (!isSupported(lang)) return TextToSpeech.LANG_NOT_SUPPORTED
        return if (country.isNullOrBlank()) {
            TextToSpeech.LANG_AVAILABLE
        } else {
            TextToSpeech.LANG_COUNTRY_AVAILABLE
        }
    }

    fun localeFor(lang: String?, country: String?): Locale {
        val tag = languageTag(lang) ?: return Locale.getDefault()
        if (country.isNullOrBlank()) return Locale.forLanguageTag(tag)
        // Android passes ISO 3166-1 alpha-3; Locale accepts common alpha-2 country codes.
        val country2 = when (country.uppercase(Locale.ROOT)) {
            "USA" -> "US"; "GBR" -> "GB"; "ESP" -> "ES"; "MEX" -> "MX"; "ARG" -> "AR"
            "FRA" -> "FR"; "DEU" -> "DE"; "ITA" -> "IT"; "BRA" -> "BR"; "PRT" -> "PT"
            "RUS" -> "RU"; "JPN" -> "JP"; "KOR" -> "KR"; "CHN" -> "CN"; "IND" -> "IN"
            else -> country.take(2)
        }
        return Locale.forLanguageTag(tag + "-" + country2)
    }

    fun profileMatches(profileLocale: Locale, lang: String?): Boolean =
        languageTag(lang) == profileLocale.language
}
