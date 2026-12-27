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
        assertEquals('2'.code, first.codePoint)
        assertNull(first.nextEvent)

        val second = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_2, 100))
        assertEquals(KeyCode.DELETE, second.keyCode)
        assertEquals('a'.code, second.nextEvent?.codePoint)

        val third = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_2, 200))
        assertEquals(KeyCode.DELETE, third.keyCode)
        assertEquals('b'.code, third.nextEvent?.codePoint)
    }

    @Test
    fun differentKeyAndTimeoutStartNewSequence() {
        decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_2, 0))
        val differentKey = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_3, 50))
        assertEquals('3'.code, differentKey.codePoint)
        assertNull(differentKey.nextEvent)

        val repeated = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_3, 100))
        assertEquals(KeyCode.DELETE, repeated.keyCode)
        assertEquals('d'.code, repeated.nextEvent?.codePoint)

        val afterTimeout = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_3, 1200))
        assertEquals('3'.code, afterTimeout.codePoint)
        assertNull(afterTimeout.nextEvent)
    }

    @Test
    fun acceptsNumpadKeyCodes() {
        assertEquals(2, T9MultiTapDecoder.digitForKeyCode(KeyEvent.KEYCODE_NUMPAD_2))
        assertEquals(2, T9MultiTapDecoder.digitForKeyCode(KeyEvent.KEYCODE_2))

        decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_NUMPAD_2, 0))
        val second = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_NUMPAD_2, 100))
        assertEquals(KeyCode.DELETE, second.keyCode)
        assertEquals('a'.code, second.nextEvent?.codePoint)
    }

    @Test
    fun singleCandidateKeysCanBeEnteredRepeatedly() {
        val first = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_1, 0))
        val second = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_1, 100))
        assertEquals('1'.code, first.codePoint)
        assertEquals('1'.code, second.codePoint)
        assertNull(second.nextEvent)
    }

    @Test
    fun blockedModifiersResetSequence() {
        decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_2, 0))
        val modified = decoder.decodeHardwareKey(
            key(KeyEvent.KEYCODE_2, 50, metaState = KeyEvent.META_CTRL_ON)
        )
        assertFalse(modified.isHandled)

        val next = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_2, 100))
        assertEquals('2'.code, next.codePoint)
        assertNull(next.nextEvent)
    }

    @Test
    fun heldKeyRepeatDoesNotAdvanceCycle() {
        decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_2, 0))
        val repeat = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_2, 50, repeatCount = 1))
        assertTrue(repeat.isConsumed)

        val next = decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_2, 100))
        assertEquals(KeyCode.DELETE, next.keyCode)
        assertEquals('a'.code, next.nextEvent?.codePoint)
    }

    @Test
    fun shiftAndCapsLockProduceUppercaseLetters() {
        decoder.decodeHardwareKey(key(KeyEvent.KEYCODE_2, 0, metaState = KeyEvent.META_SHIFT_ON))
        val shifted = decoder.decodeHardwareKey(
            key(KeyEvent.KEYCODE_2, 100, metaState = KeyEvent.META_SHIFT_ON)
        )
        assertEquals('A'.code, shifted.nextEvent?.codePoint)

        decoder.reset()
        decoder.decodeHardwareKey(
            key(KeyEvent.KEYCODE_2, 200, metaState = KeyEvent.META_CAPS_LOCK_ON)
        )
        val caps = decoder.decodeHardwareKey(
            key(KeyEvent.KEYCODE_2, 300, metaState = KeyEvent.META_CAPS_LOCK_ON)
        )
        assertEquals('A'.code, caps.nextEvent?.codePoint)
    }

    private fun key(
        keyCode: Int,
        eventTime: Long,
        repeatCount: Int = 0,
        metaState: Int = 0
    ) = KeyEvent(0L, eventTime, KeyEvent.ACTION_DOWN, keyCode, repeatCount, metaState)
}
