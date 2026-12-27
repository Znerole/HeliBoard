/*
 * Copyright (C) 2012 The Android Open Source Project
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 */

package helium314.keyboard.event

import android.view.KeyEvent
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode

/**
 * Decodes numeric keys as multi-tap input. Each key has an ordered list of code points;
 * pressing the same key again within [timeoutMs] replaces the previous character.
 */
class T9MultiTapDecoder(
    private val keyMap: Map<Int, List<Int>> = DEFAULT_KEY_MAP,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS
) : HardwareEventDecoder {
    private var lastDigit: Int? = null
    private var tapCount = 0
    private var lastEventTime = 0L
    private var sequenceCaseMode = T9CaseMode.OFF

    /** Case selected for the next multi-tap sequence. */
    var caseMode: T9CaseMode = T9CaseMode.OFF

    override fun decodeHardwareKey(keyEvent: KeyEvent): Event {
        val digit = digitForKeyCode(keyEvent.keyCode)
        if (digit == null || keyEvent.isCanceled || hasBlockedModifier(keyEvent.metaState)) {
            reset()
            return Event.notHandledEvent
        }

        if (keyEvent.repeatCount > 0) {
            return Event.createConsumedEvent(
                Event.createHardwareKeypressEvent(
                    Event.NOT_A_CODE_POINT, keyEvent.keyCode, 0, null, true
                )
            )
        }

        val candidates = keyMap[digit]
        if (candidates.isNullOrEmpty()) {
            reset()
            return Event.notHandledEvent
        }

        val eventTime = keyEvent.eventTime
        val continuesSequence = lastDigit == digit && tapCount > 0 &&
            eventTime >= lastEventTime && eventTime - lastEventTime <= timeoutMs

        // A single-candidate key is useful for entering digits repeatedly.
        if (!continuesSequence || candidates.size == 1) {
            sequenceCaseMode = caseMode
            lastDigit = digit
            tapCount = 1
            lastEventTime = eventTime
            return createCharacterEvent(keyEvent, candidates[0])
        }

        val nextTap = tapCount + 1
        val codePoint = candidates[(nextTap - 1) % candidates.size]
        val characterEvent = createCharacterEvent(keyEvent, codePoint)
        lastDigit = digit
        tapCount = nextTap
        lastEventTime = eventTime

        return Event.createHardwareKeypressEvent(
            Event.NOT_A_CODE_POINT, KeyCode.DELETE, 0, characterEvent, false
        )
    }

    fun reset() {
        lastDigit = null
        tapCount = 0
        lastEventTime = 0L
        sequenceCaseMode = T9CaseMode.OFF
    }

    private fun createCharacterEvent(keyEvent: KeyEvent, codePoint: Int): Event {
        val upperCase = sequenceCaseMode.isUppercase || keyEvent.isShiftPressed ||
            keyEvent.metaState and KeyEvent.META_CAPS_LOCK_ON != 0
        val outputCodePoint = if (upperCase) Character.toUpperCase(codePoint) else codePoint
        return Event.createHardwareKeypressEvent(
            outputCodePoint, keyEvent.keyCode, 0, null, false
        )
    }

    private fun hasBlockedModifier(metaState: Int): Boolean =
        metaState and BLOCKED_META_STATE != 0

    companion object {
        const val DEFAULT_TIMEOUT_MS = 1000L

        private val BLOCKED_META_STATE = KeyEvent.META_CTRL_ON or
            KeyEvent.META_CTRL_LEFT_ON or KeyEvent.META_CTRL_RIGHT_ON or
            KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON or KeyEvent.META_ALT_RIGHT_ON or
            KeyEvent.META_FUNCTION_ON or KeyEvent.META_META_ON or
            KeyEvent.META_META_LEFT_ON or KeyEvent.META_META_RIGHT_ON or KeyEvent.META_SYM_ON

        val DEFAULT_PUNCTUATION: List<Int> = listOf(
            '.'.code, ','.code, '?'.code, '!'.code, '@'.code, '\''.code, '"'.code,
            ':'.code, ';'.code, '-'.code, '('.code, ')'.code, '/'.code, '+'.code,
            '%'.code, '&'.code, '#'.code
        )

        // Letters and punctuation are offered first and the digit is the final candidate. The map
        // is deliberately data-driven so a device-specific keypad mapping can be supplied later.
        val DEFAULT_KEY_MAP: Map<Int, List<Int>> = mapOf(
            0 to listOf('0'.code),
            1 to (DEFAULT_PUNCTUATION + '1'.code),
            2 to listOf('a'.code, 'b'.code, 'c'.code, '2'.code),
            3 to listOf('d'.code, 'e'.code, 'f'.code, '3'.code),
            4 to listOf('g'.code, 'h'.code, 'i'.code, '4'.code),
            5 to listOf('j'.code, 'k'.code, 'l'.code, '5'.code),
            6 to listOf('m'.code, 'n'.code, 'o'.code, '6'.code),
            7 to listOf('p'.code, 'q'.code, 'r'.code, 's'.code, '7'.code),
            8 to listOf('t'.code, 'u'.code, 'v'.code, '8'.code),
            9 to listOf('w'.code, 'x'.code, 'y'.code, 'z'.code, '9'.code)
        )

        fun isT9KeyCode(keyCode: Int, metaState: Int = 0): Boolean =
            digitForKeyCode(keyCode) != null && (metaState and BLOCKED_META_STATE) == 0

        fun digitForKeyCode(keyCode: Int): Int? = when (keyCode) {
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> keyCode - KeyEvent.KEYCODE_0
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 ->
                keyCode - KeyEvent.KEYCODE_NUMPAD_0
            else -> null
        }
    }
}
