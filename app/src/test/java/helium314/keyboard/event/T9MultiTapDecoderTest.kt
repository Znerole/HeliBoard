package helium314.keyboard.event

import android.view.KeyEvent
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class T9MultiTapDecoderTest {
    private val decoder = T9MultiTapDecoder()

    @Test
    fun cyclesAndReplacesCharacters() {
        val first = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_2, 0))
        assertEquals('a'.code, first.codePoint)
        assertNull(first.nextEvent)

        val second = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_2, 100))
        assertEquals(KeyCode.DELETE, second.keyCode)
        assertEquals('b'.code, second.nextEvent?.codePoint)

        val third = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_2, 200))
        assertEquals(KeyCode.DELETE, third.keyCode)
        assertEquals('c'.code, third.nextEvent?.codePoint)

        val fourth = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_2, 300))
        assertEquals(KeyCode.DELETE, fourth.keyCode)
        assertEquals('2'.code, fourth.nextEvent?.codePoint)
    }

    @Test
    fun differentKeyAndTimeoutStartNewSequence() {
        decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_2, 0))
        val differentKey = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_3, 50))
        assertEquals('d'.code, differentKey.codePoint)
        assertNull(differentKey.nextEvent)

        val repeated = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_3, 100))
        assertEquals(KeyCode.DELETE, repeated.keyCode)
        assertEquals('e'.code, repeated.nextEvent?.codePoint)

        val afterTimeout = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_3, 1200))
        assertEquals('d'.code, afterTimeout.codePoint)
        assertNull(afterTimeout.nextEvent)
    }

    @Test
    fun acceptsNumpadKeyCodes() {
        assertEquals(2, T9MultiTapDecoder.digitForKeyCode(KeyEvent.KEYCODE_NUMPAD_2))
        assertEquals(2, T9MultiTapDecoder.digitForKeyCode(KeyEvent.KEYCODE_2))

        decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_NUMPAD_2, 0))
        val second = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_NUMPAD_2, 100))
        assertEquals(KeyCode.DELETE, second.keyCode)
        assertEquals('b'.code, second.nextEvent?.codePoint)
    }

    @Test
    fun digitOnlyKeyCanBeEnteredRepeatedly() {
        val first = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_0, 0))
        val second = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_0, 100))
        assertEquals('0'.code, first.codePoint)
        assertEquals('0'.code, second.codePoint)
        assertNull(second.nextEvent)
    }

    @Test
    fun punctuationKeyCyclesThroughAllCandidatesWithDigitLast() {
        val candidates = T9MultiTapDecoder.DEFAULT_KEY_MAP.getValue(1)
        assertEquals('1'.code, candidates.last())
        assertTrue('@'.code in candidates)

        val first = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_1, 0))
        assertEquals(candidates.first(), first.codePoint)
        var event = first
        for (index in 1 until candidates.size) {
            event = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_1, index * 100L))
            assertEquals(candidates[index], event.nextEvent?.codePoint)
        }
        val wrapped = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_1, candidates.size * 100L))
        assertEquals(candidates.first(), wrapped.nextEvent?.codePoint)
    }

    @Test
    fun keypadCaseModeSurvivesCandidateReplacement() {
        decoder.caseMode = T9CaseMode.SHIFT
        val first = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_2, 0))
        assertEquals('A'.code, first.codePoint)

        // The listener resets one-shot Shift when the composition finishes, not between taps.
        decoder.caseMode = T9CaseMode.OFF
        val second = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_2, 100))
        assertEquals('B'.code, second.nextEvent?.codePoint)
    }

    @Test
    fun blockedModifiersResetSequence() {
        decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_2, 0))
        val modified = decoder.decodeHardwareKey(
            key(KeyEvent.KEYCODE_2, 50, metaState = KeyEvent.META_CTRL_ON)
        )
        assertFalse(modified.isHandled)

        val next = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_2, 100))
        assertEquals('a'.code, next.codePoint)
        assertNull(next.nextEvent)
    }

    @Test
    fun heldKeyRepeatDoesNotAdvanceCycle() {
        decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_2, 0))
        val repeat = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_2, 50, repeatCount = 1))
        assertTrue(repeat.isConsumed)

        val next = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_2, 100))
        assertEquals(KeyCode.DELETE, next.keyCode)
        assertEquals('b'.code, next.nextEvent?.codePoint)
    }

    @Test
    fun shiftAndCapsLockProduceUppercaseLetters() {
        decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_2, 0, metaState = KeyEvent.META_SHIFT_ON))
        val shifted = decoder.decodeHardwareKey(
            key(KeyEvent.KEYCODE_2, 100, metaState = KeyEvent.META_SHIFT_ON)
        )
        assertEquals('B'.code, shifted.nextEvent?.codePoint)

        decoder.reset()
        decoder.decodeHardwareKey(
            key(KeyEvent.KEYCODE_2, 200, metaState = KeyEvent.META_CAPS_LOCK_ON)
        )
        val caps = decoder.decodeHardwareKey(
            key(KeyEvent.KEYCODE_2, 300, metaState = KeyEvent.META_CAPS_LOCK_ON)
        )
        assertEquals('B'.code, caps.nextEvent?.codePoint)
    }

    private fun key(
        keyCode: Int,
        eventTime: Long,
        repeatCount: Int = 0,
        metaState: Int = 0
    ) = KeyEvent(0L, eventTime, KeyEvent.ACTION_DOWN, keyCode, repeatCount, metaState)
}
