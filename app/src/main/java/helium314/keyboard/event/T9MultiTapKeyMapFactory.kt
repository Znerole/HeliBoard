/*
 * SPDX-License-Identifier: GPL-3.0-only
 */

package helium314.keyboard.event

import android.content.Context
import android.view.inputmethod.InputMethodSubtype
import helium314.keyboard.keyboard.internal.keyboard_parser.LocaleKeyboardInfos
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.latin.utils.getSecondaryLocales
import helium314.keyboard.latin.utils.locale
import java.util.Locale

/** Builds Multi-tap candidate maps from the same locale data used for keyboard popups. */
object T9MultiTapKeyMapFactory {
    /**
     * Returns the active locale first, followed by its secondary locales and all enabled subtypes.
     * Locale tags are de-duplicated while retaining their order.
     */
    fun getConfiguredLocales(
        activeLocale: Locale,
        activeSecondaryLocales: List<Locale>,
        enabledSubtypes: List<InputMethodSubtype> = SubtypeSettings.getEnabledSubtypes(true)
    ): List<Locale> {
        val locales = linkedMapOf<String, Locale>()

        fun add(locale: Locale) {
            if (locale.language.isEmpty()) return
            val tag = locale.toLanguageTag()
            if (!locales.containsKey(tag)) locales[tag] = locale
        }

        add(activeLocale)
        activeSecondaryLocales.forEach(::add)
        enabledSubtypes.forEach { subtype ->
            add(subtype.locale())
            getSecondaryLocales(subtype.extraValue).forEach(::add)
        }
        return locales.values.toList()
    }

    fun createKeyMap(context: Context, locales: List<Locale>): Map<Int, List<Int>> {
        val variants = mutableMapOf<Char, LinkedHashSet<Int>>()
        val punctuation = linkedSetOf<Int>()
        punctuation.addAll(T9MultiTapDecoder.DEFAULT_PUNCTUATION)
        locales.forEach { locale ->
            val infos = LocaleKeyboardInfos.getOrCreate(context, locale)
            val punctuationPopupKeys = infos.getPriorityPopupKeys("punctuation").orEmpty() +
                infos.getPopupKeys("punctuation").orEmpty()
            punctuationPopupKeys.mapNotNull(::singlePunctuationCodePoint).forEach(punctuation::add)
            for (letter in 'a'..'z') {
                val label = letter.toString()
                val popupKeys = infos.getPriorityPopupKeys(label).orEmpty() +
                    infos.getPopupKeys(label).orEmpty()
                popupKeys.mapNotNull(::singleLetterCodePoint)
                    .filter { it != letter.code && !it.isAsciiLetter() }
                    .forEach { variants.getOrPut(letter) { linkedSetOf() }.add(it) }
            }
        }

        return T9MultiTapDecoder.DEFAULT_KEY_MAP.mapValues { (digit, candidates) ->
            val digitCodePoint = '0'.code + digit
            val letters = candidates.filter { it != digitCodePoint }
            if (letters.isEmpty() && digit != 1) return@mapValues candidates

            val extended = LinkedHashSet<Int>()
            if (digit == 1) extended.addAll(punctuation)
            extended.addAll(letters)
            letters.forEach { base ->
                variants[base.toChar()]?.let { extended.addAll(it) }
            }
            extended.add(digitCodePoint)
            extended.toList()
        }
    }

    private fun singlePunctuationCodePoint(value: String): Int? {
        if (value.isEmpty() || value.startsWith("!")) return null
        val normalized = value.removePrefix("\\")
        if (normalized.isEmpty() || normalized.length > 2) return null
        val codePoint = normalized.codePointAt(0)
        if (Character.charCount(codePoint) != normalized.length || Character.isLetterOrDigit(codePoint))
            return null
        return codePoint
    }

    private fun singleLetterCodePoint(value: String): Int? {
        if (value.isEmpty() || value.length > 2) return null
        val codePoint = value.codePointAt(0)
        if (Character.charCount(codePoint) != value.length || !Character.isLetter(codePoint))
            return null
        return codePoint
    }

    private fun Int.isAsciiLetter() =
        this in 'a'.code..'z'.code || this in 'A'.code..'Z'.code
}
