package helium314.keyboard.event

import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.utils.SubtypeSettings
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodManager2::class])
class T9MultiTapKeyMapFactoryTest {
    private val context = Robolectric.setupService(LatinIME::class.java)

    @Test
    fun germanVariantsAreAppendedBeforeDigit() {
        val keyMap = T9MultiTapKeyMapFactory.createKeyMap(context, listOf(locale("de")))

        assertEquals(codePoints("abcä2"), keyMap.getValue(2))
        assertEquals(codePoints("pqrsß7"), keyMap.getValue(7))
        assertEquals(codePoints("tuvü8"), keyMap.getValue(8))
    }

    @Test
    fun spanishVariantsAreAppendedBeforeDigit() {
        val keyMap = T9MultiTapKeyMapFactory.createKeyMap(context, listOf(locale("es")))

        assertEquals(codePoints("abcáª2"), keyMap.getValue(2))
        assertEquals(codePoints("mnoñóº6"), keyMap.getValue(6))
        assertEquals(codePoints("tuvúü8"), keyMap.getValue(8))
    }

    @Test
    fun multipleLocalesAreMergedWithoutDuplicates() {
        val keyMap = T9MultiTapKeyMapFactory.createKeyMap(
            context, listOf(locale("de"), locale("es"), locale("de-DE"))
        )

        assertEquals(codePoints("abcäáª2"), keyMap.getValue(2))
        assertEquals(codePoints("tuvüú8"), keyMap.getValue(8))
        assertEquals(keyMap.getValue(2).distinct(), keyMap.getValue(2))
    }

    @Test
    fun noLocalesKeepsAsciiMap() {
        assertEquals(
            T9MultiTapDecoder.DEFAULT_KEY_MAP,
            T9MultiTapKeyMapFactory.createKeyMap(context, emptyList())
        )
    }

    @Test
    fun punctuationIncludesAtAndKeepsDigitLast() {
        val keyMap = T9MultiTapKeyMapFactory.createKeyMap(context, listOf(locale("en")))
        val keyOne = keyMap.getValue(1)

        assertTrue('@'.code in keyOne)
        assertTrue(','.code in keyOne)
        assertEquals('1'.code, keyOne.last())
        assertEquals(keyOne.distinct(), keyOne)
    }

    @Test
    fun configuredLocalesIncludeActiveSecondaryAndEnabledSubtypes() {
        val german = SubtypeSettings.getResourceSubtypesForLocale(locale("de-DE")).first()
        val spanish = SubtypeSettings.getResourceSubtypesForLocale(locale("es")).first()

        val locales = T9MultiTapKeyMapFactory.getConfiguredLocales(
            locale("en-US"), listOf(locale("fr")), listOf(german, spanish)
        )

        assertEquals(listOf("en-US", "fr", "de-DE", "es"), locales.map { it.toLanguageTag() })
    }

    private fun locale(tag: String) = Locale.forLanguageTag(tag)

    private fun codePoints(text: String) = text.map { it.code }
}
