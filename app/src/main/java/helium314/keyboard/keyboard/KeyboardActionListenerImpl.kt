// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard

import android.text.InputType
import android.util.SparseArray
import android.view.KeyEvent
import android.view.inputmethod.InputMethodSubtype
import androidx.core.util.forEach
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import helium314.keyboard.compat.CompatBreakIterator
import helium314.keyboard.event.Event
import helium314.keyboard.event.HangulEventDecoder
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.event.HardwareEventDecoder
import helium314.keyboard.event.HardwareKeyboardEventDecoder
import helium314.keyboard.event.T9CaseMode
import helium314.keyboard.event.T9InputMode
import helium314.keyboard.event.T9MultiTapDecoder
import helium314.keyboard.event.T9MultiTapKeyMapFactory
import helium314.keyboard.keyboard.internal.LayoutDirective
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.AudioAndHapticFeedbackManager
import helium314.keyboard.latin.EmojiAltPhysicalKeyDetector
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.RichInputMethodManager
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.common.InputPointers
import helium314.keyboard.latin.common.StringUtils
import helium314.keyboard.latin.common.WordBreakIterator
import helium314.keyboard.latin.common.combiningRange
import helium314.keyboard.latin.common.stepsToCharCount
import helium314.keyboard.latin.inputlogic.InputLogic
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.settings.SettingsValues
import helium314.keyboard.latin.utils.BackgroundGatheringCache
import helium314.keyboard.latin.utils.GestureDataGatheringSettings
import helium314.keyboard.latin.utils.RecapitalizeMode
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.latin.utils.prefs
import kotlin.math.abs

class KeyboardActionListenerImpl(private val latinIME: LatinIME, private val inputLogic: InputLogic) : KeyboardActionListener {

    private val connection = inputLogic.mConnection
    private val emojiAltPhysicalKeyDetector by lazy { EmojiAltPhysicalKeyDetector(latinIME.resources) }

    // We expect to have only one decoder in almost all cases, hence the default capacity of 1.
    // If it turns out we need several, it will get grown seamlessly.
    private val hardwareEventDecoders: SparseArray<HardwareEventDecoder> = SparseArray(1)
    private val t9MultiTapDecoders: SparseArray<T9MultiTapDecoder> = SparseArray(1)
    private var t9MultiTapLocaleKey: List<String>? = null
    private var t9MultiTapKeyMap: Map<Int, List<Int>> = T9MultiTapDecoder.DEFAULT_KEY_MAP
    private val t9PressedKeys = mutableSetOf<Long>()
    private var t9CompositionActive = false
    private var t9CompositionKeyIdentifier: Long? = null
    private val t9TimeoutRunnable = Runnable {
        finishT9Composition()
        resetT9DecoderState()
    }
    private var modeKeyDownEvent: KeyEvent? = null
    private var modeKeyLongPressed = false
    private var caseKeyDownEvent: KeyEvent? = null
    private var caseKeyLongPressed = false

    private val keyboardSwitcher = KeyboardSwitcher.getInstance()
    private val settings = Settings.getInstance()
    private val audioAndHapticFeedbackManager = AudioAndHapticFeedbackManager.getInstance()

    // language slide state
    private var initialSubtype: InputMethodSubtype? = null
    private var subtypeSwitchCount = 0

    override fun onPressKey(primaryCode: Int, repeatCount: Int, pointerCount: Int, hapticEvent: HapticEvent) {
        metaOnPressKey(primaryCode)
        keyboardSwitcher.onPressKey(primaryCode, pointerCount, latinIME.currentAutoCapsState, latinIME.currentRecapitalizeState)
        // we need to use LatinIME for handling of key-down audio and haptics
        latinIME.hapticAndAudioFeedback(primaryCode, repeatCount, hapticEvent)
    }

    override fun onLongPressKey(primaryCode: Int) {
        metaOnLongPressKey(primaryCode)
        performHapticFeedback(HapticEvent.KEY_LONG_PRESS)
    }

    override fun onReleaseKey(primaryCode: Int, withSliding: Boolean) {
        metaOnReleaseKey(primaryCode)
        keyboardSwitcher.onReleaseKey(primaryCode, withSliding, latinIME.currentAutoCapsState, latinIME.currentRecapitalizeState)
    }

    override fun onKeyUp(keyCode: Int, keyEvent: KeyEvent): Boolean {
        emojiAltPhysicalKeyDetector.onKeyUp(keyEvent)
        val caseDownEvent = caseKeyDownEvent
        if (caseDownEvent != null && isZeroKey(keyEvent)) {
            caseKeyDownEvent = null
            val wasLongPressed = caseKeyLongPressed
            caseKeyLongPressed = false
            t9PressedKeys.remove(keyIdentifier(keyEvent))
            if (!wasLongPressed && !keyEvent.isCanceled) {
                val currentSettings = settings.current
                if (isKeypadInputEnabled(currentSettings) &&
                    inputLogic.keypadInputMode == T9InputMode.MULTI_TAP) {
                    val decoder = getT9MultiTapDecoder(caseDownEvent.deviceId)
                    decoder.caseMode = inputLogic.keypadCaseMode
                    val event = decoder.decodeHardwareKey(caseDownEvent)
                    if (event.isHandled) {
                        if (!event.isConsumed)
                            onT9MultiTapEvent(event, keyIdentifier(caseDownEvent))
                    } else {
                        insertT9Digit(caseDownEvent, currentSettings)
                    }
                } else {
                    insertT9Digit(caseDownEvent, currentSettings)
                }
            }
            return true
        }
        val modeDownEvent = modeKeyDownEvent
        if (modeDownEvent != null && keyEvent.keyCode == KeyEvent.KEYCODE_STAR) {
            modeKeyDownEvent = null
            val wasLongPressed = modeKeyLongPressed
            modeKeyLongPressed = false
            if (!wasLongPressed && !keyEvent.isCanceled) {
                val event = Event.createHardwareKeypressEvent(
                    '*'.code, KeyEvent.KEYCODE_STAR, 0, null, false
                )
                inputLogic.onCodeInput(
                    settings.current, event,
                    keyboardSwitcher.keyboardCapsMode,
                    latinIME.mHandler
                )
            }
            return true
        }
        val keyIdentifier = keyIdentifier(keyEvent)
        if (t9PressedKeys.remove(keyIdentifier))
            return true
        if (!settings.current.mEnableHardwareKeyboard)
            return false

        return inputLogic.mCurrentlyPressedHardwareKeys.remove(keyIdentifier)
    }

    override fun onKeyLongPress(keyCode: Int, keyEvent: KeyEvent): Boolean {
        val currentSettings = settings.current
        if (isZeroKey(keyEvent) && caseKeyDownEvent != null) {
            caseKeyLongPressed = true
            finishT9Composition(consumeShift = false)
            resetT9DecoderState()
            if (isKeypadInputEnabled(currentSettings)) {
                inputLogic.nextKeypadCaseMode()
                latinIME.onKeypadModeChanged()
            }
            return true
        }
        if (keyEvent.keyCode != KeyEvent.KEYCODE_STAR || modeKeyDownEvent == null)
            return false
        modeKeyLongPressed = true
        finishT9Composition()
        if (isKeypadInputEnabled(currentSettings)) {
            inputLogic.setKeypadInputMode(inputLogic.keypadInputMode.next())
            resetT9DecoderState()
            latinIME.onKeypadModeChanged()
        }
        return true
    }

    override fun onKeyDown(keyCode: Int, keyEvent: KeyEvent): Boolean {
        emojiAltPhysicalKeyDetector.onKeyDown(keyEvent)
        val currentSettings = settings.current
        if (keyEvent.keyCode == KeyEvent.KEYCODE_STAR &&
            keyEvent.metaState == 0 && isKeypadInputEnabled(currentSettings)) {
            finishT9Composition()
            resetT9DecoderState()
            if (keyEvent.repeatCount == 0) {
                modeKeyDownEvent = keyEvent
                modeKeyLongPressed = false
                // The dispatcher only starts tracking a long press if the down event was consumed.
                keyEvent.startTracking()
            }
            return true
        }
        if (isZeroKey(keyEvent) &&
            keyEvent.metaState == 0 && isKeypadInputEnabled(currentSettings)) {
            // A short press enters 0, while a long press changes the case mode. Do not consume
            // Shift here yet: the gesture is not known until the key is released or long-pressed.
            finishT9Composition(consumeShift = false)
            resetT9DecoderState()
            if (keyEvent.repeatCount == 0) {
                caseKeyDownEvent = keyEvent
                caseKeyLongPressed = false
                keyEvent.startTracking()
            }
            return true
        }
        if (keyEvent.keyCode == KeyEvent.KEYCODE_POUND &&
            keyEvent.metaState == 0 && isKeypadInputEnabled(currentSettings)) {
            finishT9Composition()
            resetT9DecoderState()
            insertT9Space(keyEvent, currentSettings)
            t9PressedKeys.add(keyIdentifier(keyEvent))
            return true
        }
        if (isKeypadInputEnabled(currentSettings) &&
            inputLogic.keypadInputMode == T9InputMode.NUMERIC &&
            T9MultiTapDecoder.isT9KeyCode(keyEvent.keyCode, keyEvent.metaState)) {
            insertT9Digit(keyEvent, currentSettings)
            t9PressedKeys.add(keyIdentifier(keyEvent))
            return true
        }
        val isT9Candidate = currentSettings.mEnableT9MultiTap &&
            currentSettings.mInputAttributes.mIsCharacterInput &&
            inputLogic.keypadInputMode == T9InputMode.MULTI_TAP &&
            T9MultiTapDecoder.isT9KeyCode(keyEvent.keyCode)
        if (!isT9Candidate) {
            resetHardwareInputState()
        } else {
            val keyIdentifier = keyIdentifier(keyEvent)
            if (t9CompositionActive && t9CompositionKeyIdentifier != keyIdentifier) {
                // Finalize the previous key before decoding a new sequence, so a one-shot Shift
                // cannot leak into the next character.
                finishT9Composition()
                resetT9DecoderState()
            }
            val decoder = getT9MultiTapDecoder(keyEvent.deviceId)
            decoder.caseMode = inputLogic.keypadCaseMode
            val event = decoder.decodeHardwareKey(keyEvent)
            if (event.isHandled) {
                t9PressedKeys.add(keyIdentifier)
                if (!event.isConsumed) onT9MultiTapEvent(event, keyIdentifier)
                return true
            }
            finishT9Composition()
        }

        if (!currentSettings.mEnableHardwareKeyboard)
            return false

        val event: Event
        if (currentSettings.mLocale.language == "ko") { // todo: this does not appear to be the right place
            val subtype = keyboardSwitcher.keyboard?.mId?.subtype ?: RichInputMethodManager.getInstance().currentSubtype
            event = HangulEventDecoder.decodeHardwareKeyEvent(subtype, keyEvent) {
                getHardwareKeyEventDecoder(keyEvent.deviceId).decodeHardwareKey(keyEvent)
            }
        } else {
            event = getHardwareKeyEventDecoder(keyEvent.deviceId).decodeHardwareKey(keyEvent)
        }

        if (event.isHandled) {
            inputLogic.onCodeInput(
                currentSettings, event,
                keyboardSwitcher.keyboardCapsMode, // TODO: this is not necessarily correct for a hardware keyboard right now
                latinIME.mHandler
            )
            return true
        }
        return false
    }

    override fun onCodeInput(primaryCode: Int, x: Int, y: Int, isKeyRepeat: Boolean) {
        resetHardwareInputState()
        when (primaryCode) {
            KeyCode.TOGGLE_AUTOCORRECT -> return settings.toggleAutoCorrect()
            KeyCode.TOGGLE_INCOGNITO_MODE -> {
                settings.toggleAlwaysIncognitoMode()
                BackgroundGatheringCache.clear()
                latinIME.setGestureDataGatheringMode(latinIME.currentInputEditorInfo, false)
                return
            }
            KeyCode.BACKGROUND_GATHERING -> {
                if (BackgroundGatheringCache.isEmpty) {
                    // only enable, no toggle
                    GestureDataGatheringSettings.setBackgroundGatheringEnabled(latinIME.prefs(), true)
                    latinIME.setGestureDataGatheringMode(latinIME.currentInputEditorInfo, false)
                } else {
                    if (GestureDataGatheringSettings.isDiscardByDefault(latinIME))
                        BackgroundGatheringCache.save(latinIME)
                    else
                        BackgroundGatheringCache.clear()
                }
                return
            }
            KeyCode.BACKGROUND_GATHERING_TEMP_OFF -> {
                GestureDataGatheringSettings.tempDisableBackgroundGathering(latinIME.prefs())
                BackgroundGatheringCache.clear()
                latinIME.setGestureDataGatheringMode(latinIME.currentInputEditorInfo, false)
                return
            }
        }
        if (Settings.getValues().mIsLocked && KeyCode.isIsBlockedWhenLocked(primaryCode))
            return
        val mkv = keyboardSwitcher.mainKeyboardView

        // checking if the character is a combining accent
        val event = if (primaryCode in combiningRange) { // todo: should this be done later, maybe in inputLogic?
            Event.createSoftwareDeadEvent(primaryCode, 0, metaState,
                mkv?.getKeyX(x) ?: Constants.NOT_A_COORDINATE, mkv?.getKeyY(y) ?: Constants.NOT_A_COORDINATE, null)
        } else {
            // todo:
            //  setting meta shift should only be done for arrow and similar cursor movement keys
            //  should only be enabled once it works more reliably (currently depends on app for some reason)
//            if (mkv.keyboard?.mId?.isAlphabetShiftedManually == true)
//                Event.createSoftwareKeypressEvent(primaryCode, metaState or KeyEvent.META_SHIFT_ON, mkv.getKeyX(x), mkv.getKeyY(y), isKeyRepeat)
//            else Event.createSoftwareKeypressEvent(primaryCode, metaState, mkv.getKeyX(x), mkv.getKeyY(y), isKeyRepeat)
            Event.createSoftwareKeypressEvent(primaryCode, metaState,
                mkv?.getKeyX(x) ?: Constants.NOT_A_COORDINATE, mkv?.getKeyY(y) ?: Constants.NOT_A_COORDINATE, isKeyRepeat)
        }
        latinIME.onEvent(event)
        metaAfterCodeInput(primaryCode)
    }

    override fun onTextInput(text: String?) = latinIME.onTextInput(text)

    override fun onContent(content: InputContentInfoCompat) {
        val editorInfo = latinIME.currentInputEditorInfo
        val editorMimeTypes = EditorInfoCompat.getContentMimeTypes(editorInfo)
        if (editorMimeTypes.any { content.description.hasMimeType(it) }) {
            connection.commitContent(content, editorInfo)
        } else if (editorMimeTypes.isEmpty()) { // make the fallback optional?
            latinIME.clipboardHistoryManager.pasteWithoutChangingClips(content)
        }
    }

    override fun onStartBatchInput() = latinIME.onStartBatchInput()

    override fun onUpdateBatchInput(batchPointers: InputPointers?) = latinIME.onUpdateBatchInput(batchPointers)

    override fun onEndBatchInput(batchPointers: InputPointers?) = latinIME.onEndBatchInput(batchPointers)

    override fun onCancelBatchInput() = latinIME.onCancelBatchInput()

    // User released a finger outside any key
    override fun onCancelInput() { }

    override fun onFinishSlidingInput() =
        keyboardSwitcher.onFinishSlidingInput(latinIME.currentAutoCapsState, latinIME.currentRecapitalizeState)

    override fun onCustomRequest(request: KeyboardActionListener.CustomAction) = when (request) {
        KeyboardActionListener.CustomAction.SHOW_INPUT_METHOD_PICKER -> latinIME.showInputPickerDialog()
        KeyboardActionListener.CustomAction.TOUCHPAD_ON -> {
            keyboardSwitcher.mainKeyboardView?.alpha = 0.5f
            true
        }
        KeyboardActionListener.CustomAction.TOUCHPAD_OFF -> {
            keyboardSwitcher.mainKeyboardView?.alpha = 1f
            true
        }
        KeyboardActionListener.CustomAction.PERFORM_HAPTIC -> {
            performHapticFeedback(HapticEvent.KEY_LONG_PRESS)
            true
        }
    }

    override fun onHorizontalSpaceSwipe(steps: Int): Boolean = when (Settings.getValues().mSpaceSwipeHorizontal) {
        KeyboardActionListener.SwipeAction.MOVE_CURSOR -> onMoveCursorHorizontally(steps)
        KeyboardActionListener.SwipeAction.SWITCH_LANGUAGE -> onLanguageSlide(steps)
        KeyboardActionListener.SwipeAction.TOGGLE_NUMPAD -> {
            toggleLayout(LayoutDirective.Utility.NUMPAD, latinIME.currentAutoCapsState, latinIME.currentRecapitalizeState)
            true
        }
        KeyboardActionListener.SwipeAction.TOGGLE_DPAD -> {
            toggleLayout(LayoutDirective.Utility.DPAD, latinIME.currentAutoCapsState, latinIME.currentRecapitalizeState)
            true
        }
        else -> false
    }

    override fun onVerticalSpaceSwipe(steps: Int): Boolean = when (Settings.getValues().mSpaceSwipeVertical) {
        KeyboardActionListener.SwipeAction.MOVE_CURSOR -> onMoveCursorVertically(steps)
        KeyboardActionListener.SwipeAction.SWITCH_LANGUAGE -> onLanguageSlide(steps)
        KeyboardActionListener.SwipeAction.TOGGLE_NUMPAD -> {
            toggleLayout(LayoutDirective.Utility.NUMPAD, latinIME.currentAutoCapsState, latinIME.currentRecapitalizeState)
            true
        }
        KeyboardActionListener.SwipeAction.TOGGLE_DPAD -> {
            toggleLayout(LayoutDirective.Utility.DPAD, latinIME.currentAutoCapsState, latinIME.currentRecapitalizeState)
            true
        }
        KeyboardActionListener.SwipeAction.HIDE_KEYBOARD -> {
            latinIME.requestHideSelf(0)
            true
        }
        KeyboardActionListener.SwipeAction.TOUCHPAD_MODE -> {
            // Activate touchpad mode - the actual cursor movement will be handled in PointerTracker

            // Activation and ensure enough room for navigation.
            val requiredSteps = 8

            if (abs(steps) >= requiredSteps) {
                TouchpadHandler.setTouchpadModeActive(true)
                true
            } else {
                false
            }
        }
        else -> false
    }

    override fun onEndSpaceSwipe() {
        initialSubtype = null
        subtypeSwitchCount = 0
    }

    override fun toggleLayout(layout: LayoutDirective.Utility, autoCapsFlags: Int, recapitalizeMode: RecapitalizeMode?) {
        keyboardSwitcher.toggleLayout(layout, autoCapsFlags, recapitalizeMode)
    }

    override fun onLongPressAlphaSymbolForNumpad() {
        keyboardSwitcher.onLongPressAlphaSymbolForNumpad()
    }

    override fun onMoveDeletePointer(steps: Int) {
        inputLogic.finishInput()
        val end = connection.expectedSelectionEnd
        val actualSteps = actualSteps(steps)
        val start = connection.expectedSelectionStart + actualSteps
        if (start > end) return
        gestureMoveBackHaptics()
        connection.setSelection(start, end)
    }

    private fun actualSteps(steps: Int): Int {
        val isSwipeWords = settings.current.mDeleteSwipe == 2
        val multiplier = if (isSwipeWords) 50 else 4 // arbitrary but hopefully high enough numbers
        val text = if (steps > 0) connection.getSelectedText(0) ?: return steps
        else connection.getTextBeforeCursor(-steps * multiplier, 0) ?: return steps

        // iterator could be customizable, but should be used consistently if reasonably possible
        val iterator = if (isSwipeWords) WordBreakIterator.getForSpacingAndPunctuations(settings.current.mSpacingAndPunctuations)
        else CompatBreakIterator.graphemeInstance
        return stepsToCharCount(text, steps, iterator)
    }

    override fun onUpWithDeletePointerActive() {
        if (!connection.hasSelection()) return
        inputLogic.finishInput()
        onCodeInput(KeyCode.DELETE, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false)
    }

    override fun resetMetaState() {
        metaState = 0
    }

    override fun resetHardwareInputState() {
        finishT9Composition()
        resetT9DecoderState()
        modeKeyDownEvent = null
        modeKeyLongPressed = false
        caseKeyDownEvent = null
        caseKeyLongPressed = false
    }

    private fun onT9MultiTapEvent(event: Event, keyIdentifier: Long) {
        val characterEvent = if (event.codePoint != Event.NOT_A_CODE_POINT) event else event.nextEvent
        if (characterEvent == null) {
            finishT9Composition()
            return
        }
        val continuesSequence = event.nextEvent != null
        if (!continuesSequence || !t9CompositionActive) {
            finishT9Composition()
            if (inputLogic.isComposingWord()) inputLogic.finishInput()
        }
        val text = StringUtils.newSingleCodePointString(characterEvent.codePoint)
        connection.beginBatchEdit()
        try {
            connection.setComposingText(text, 1)
        } finally {
            connection.endBatchEdit()
        }
        // T9 composition must also finish where suggestion consistency checks are unavailable.
        t9CompositionActive = connection.isConnected()
        if (t9CompositionActive) {
            t9CompositionKeyIdentifier = keyIdentifier
            scheduleT9CompositionTimeout()
        } else {
            t9CompositionKeyIdentifier = null
        }
    }

    private fun finishT9Composition(consumeShift: Boolean = true) {
        latinIME.mHandler.removeCallbacks(t9TimeoutRunnable)
        if (!t9CompositionActive) {
            t9CompositionKeyIdentifier = null
            return
        }
        t9CompositionActive = false
        t9CompositionKeyIdentifier = null
        connection.beginBatchEdit()
        try {
            connection.finishComposingText()
        } finally {
            connection.endBatchEdit()
        }
        connection.setSelection(connection.expectedSelectionEnd, connection.expectedSelectionEnd)
        if (consumeShift) consumeT9Shift()
    }

    private fun consumeT9Shift() {
        if (inputLogic.keypadCaseMode != T9CaseMode.SHIFT) return
        inputLogic.setKeypadCaseMode(T9CaseMode.OFF)
        latinIME.updateKeypadModeIndicator()
    }

    private fun insertT9Space(keyEvent: KeyEvent, settingsValues: SettingsValues) {
        val event = Event.createHardwareKeypressEvent(
            ' '.code, keyEvent.keyCode, 0, null, keyEvent.repeatCount > 0
        )
        inputLogic.onCodeInput(
            settingsValues, event, keyboardSwitcher.keyboardCapsMode, latinIME.mHandler
        )
    }

    private fun insertT9Digit(keyEvent: KeyEvent, settingsValues: SettingsValues) {
        val digit = T9MultiTapDecoder.digitForKeyCode(keyEvent.keyCode) ?: return
        val event = Event.createHardwareKeypressEvent(
            '0'.code + digit, keyEvent.keyCode, 0, null, false
        )
        inputLogic.onCodeInput(
            settingsValues, event, keyboardSwitcher.keyboardCapsMode, latinIME.mHandler
        )
    }

    private fun scheduleT9CompositionTimeout() {
        latinIME.mHandler.removeCallbacks(t9TimeoutRunnable)
        latinIME.mHandler.postDelayed(t9TimeoutRunnable, T9MultiTapDecoder.DEFAULT_TIMEOUT_MS)
    }

    private fun resetT9DecoderState() {
        t9MultiTapDecoders.clear()
        t9PressedKeys.clear()
        t9CompositionKeyIdentifier = null
    }

    private fun onLanguageSlide(steps: Int): Boolean {
        if (abs(steps) < settings.current.mLanguageSwipeDistance) return false
        val subtypes = SubtypeSettings.getEnabledSubtypes(true)
        if (subtypes.size <= 1) { // only allow if we have more than one subtype
            return false
        }
        // decide next or previous dependent on up or down
        val current = RichInputMethodManager.getInstance().currentSubtype.rawSubtype
        var wantedIndex = subtypes.indexOf(current) + if (steps > 0) 1 else -1
        wantedIndex %= subtypes.size
        if (wantedIndex < 0) {
            wantedIndex += subtypes.size
        }
        val newSubtype = subtypes[wantedIndex]

        // do not switch if we would switch to the initial subtype after cycling all other subtypes
        if (initialSubtype == null) initialSubtype = current
        if (initialSubtype == newSubtype) {
            if ((subtypeSwitchCount > 0 && steps > 0) || (subtypeSwitchCount < 0 && steps < 0)) {
                return true
            }
        }
        if (steps > 0) subtypeSwitchCount++ else subtypeSwitchCount--

        keyboardSwitcher.switchToSubtype(newSubtype)
        return true
    }

    private fun onMoveCursorVertically(steps: Int): Boolean {
        if (steps == 0) return false
        val code = if (steps < 0) {
            gestureMoveBackHaptics()
            KeyCode.ARROW_UP
        } else {
            gestureMoveForwardHaptics()
            KeyCode.ARROW_DOWN
        }
        onCodeInput(code, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false)
        return true
    }

    private fun onMoveCursorHorizontally(rawSteps: Int): Boolean {
        if (rawSteps == 0) return false
        // for RTL languages we want to invert pointer movement
        val rtl = RichInputMethodManager.getInstance().currentSubtype.isRtlSubtype
        val steps = if (rtl) -rawSteps else rawSteps
        val moveSteps: Int
        if (steps < 0) {
            val text = connection.getTextBeforeCursor(-steps * 4, 0) ?: return false
            moveSteps = stepsToCharCount(text, steps, CompatBreakIterator.graphemeInstance)
            if (moveSteps == 0) {
                // some apps don't return any text via input connection, and the cursor can't be moved
                // we fall back to virtually pressing the left/right key one or more times instead
                repeat(-steps) {
                    onCodeInput(if (rtl) KeyCode.ARROW_RIGHT else KeyCode.ARROW_LEFT, Constants.NOT_A_COORDINATE,
                        Constants.NOT_A_COORDINATE, false)
                }
                if (text.isNotEmpty()) {
                    gestureMoveBackHaptics()
                }
                return true
            }
            gestureMoveBackHaptics()
        } else {
            val text = connection.getTextAfterCursor(steps * 4, 0) ?: return false
            moveSteps = stepsToCharCount(text, steps, CompatBreakIterator.graphemeInstance)
            if (moveSteps == 0) {
                // some apps don't return any text via input connection, and the cursor can't be moved
                // we fall back to virtually pressing the left/right key one or more times instead
                repeat(steps) {
                    onCodeInput(if (rtl) KeyCode.ARROW_LEFT else KeyCode.ARROW_RIGHT, Constants.NOT_A_COORDINATE,
                        Constants.NOT_A_COORDINATE, false)
                }
                if (text.isNotEmpty()) {
                    gestureMoveForwardHaptics(true)
                }
                return true
            }
            gestureMoveForwardHaptics(text.isNotEmpty())
        }
        inputLogic.setExpectCursorMove()

        // the shortcut below causes issues due to horrible handling of text fields by Firefox and forks
        // issues:
        //  * setSelection "will cause the editor to call onUpdateSelection", see: https://developer.android.com/reference/android/view/inputmethod/InputConnection#setSelection(int,%20int)
        //     but Firefox is simply not doing this within the same word... WTF?
        //     https://github.com/HeliBorg/HeliBoard/issues/1139#issuecomment-2588169384
        //  * inputType is NOT of variant InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT (variant appears to always be 0)
        //     -> this is "fixed" now using AppWorkarounds.adjustInputType
        val variation = InputType.TYPE_MASK_VARIATION and Settings.getValues().mInputAttributes.mInputType
        if (variation != InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT
                && inputLogic.moveCursorByAndReturnIfInsideComposingWord(moveSteps)) {
            // no need to finish input and restart suggestions if we're still in the word
            // this is a noticeable performance improvement when moving through long words
            val newPosition = connection.expectedSelectionStart + moveSteps
            connection.setSelection(newPosition, newPosition)
            return true
        }

        inputLogic.finishInput()
        val newPosition = connection.expectedSelectionStart + moveSteps
        connection.setSelection(newPosition, newPosition)
        inputLogic.restartSuggestionsOnWordTouchedByCursor(settings.current)
        return true
    }

    private fun gestureMoveBackHaptics() {
        if (connection.canDeleteCharacters()) {
            performHapticFeedback(HapticEvent.GESTURE_MOVE)
        }
    }

    // hasTextAfterCursor is used because text before the cursor is cached, going through the InputConnection can be slow
    private fun gestureMoveForwardHaptics(hasTextAfterCursor: Boolean? = null) {
        if (hasTextAfterCursor ?: connection.hasTextAfterCursor()) {
            performHapticFeedback(HapticEvent.GESTURE_MOVE)
        }
    }

    private fun performHapticFeedback(hapticEvent: HapticEvent) {
        audioAndHapticFeedbackManager.performHapticFeedback(keyboardSwitcher.visibleKeyboardView, hapticEvent)
    }

    private fun getHardwareKeyEventDecoder(deviceId: Int): HardwareEventDecoder {
        hardwareEventDecoders.get(deviceId)?.let { return it }

        // TODO: create the decoder according to the specification
        val newDecoder = HardwareKeyboardEventDecoder(deviceId)
        hardwareEventDecoders.put(deviceId, newDecoder)
        return newDecoder
    }

    private fun isKeypadInputEnabled(settingsValues: SettingsValues): Boolean =
        settingsValues.mEnableT9MultiTap && settingsValues.mInputAttributes.mIsCharacterInput

    private fun getT9MultiTapDecoder(deviceId: Int): T9MultiTapDecoder {
        val locales = T9MultiTapKeyMapFactory.getConfiguredLocales(
            settings.current.mLocale, settings.current.mSecondaryLocales
        )
        val localeKey = locales.map { it.toLanguageTag() }
        if (localeKey != t9MultiTapLocaleKey) {
            finishT9Composition()
            resetT9DecoderState()
            t9MultiTapKeyMap = T9MultiTapKeyMapFactory.createKeyMap(latinIME, locales)
            t9MultiTapLocaleKey = localeKey
        }
        t9MultiTapDecoders.get(deviceId)?.let { return it }
        return T9MultiTapDecoder(t9MultiTapKeyMap).also { t9MultiTapDecoders.put(deviceId, it) }
    }

    private fun isZeroKey(keyEvent: KeyEvent): Boolean =
        T9MultiTapDecoder.digitForKeyCode(keyEvent.keyCode) == 0

    private fun keyIdentifier(keyEvent: KeyEvent): Long =
        (keyEvent.deviceId.toLong() shl 32) or keyEvent.keyCode.toLong()

    // -------------------------- meta state handling -----------------------------

    // current state
    // press enables meta
    // release keeps meta enabled, unless there was a onCodeInput for a different key in between
    // onCodeInput ends the meta if it was enabled
    // long press on meta key also ends meta so popups are handled properly
    // sliding from a meta key to some other words too, though this was not intended (and there are no sliding key input graphics)

    // todo: move meta state tracking to KeyboardState? seems more suitable, also for handling sliding input
    //  but the issue is that meta state is used in Event to determine whether it's a functional Event (does not add a character)
    //  (and also it's in the hardware keyEvents which are handled by onKeyUp/Down, but that should be manageable)

    /** actual Android metaState like in KeyEvent */
    private var metaState = 0

    /** keeps track of the state of meta keys by (HeliBoard) KeyCodes */
    private val metaPressStates = SparseArray<MetaPressState>(4)

    // todo: lock and non-lock versions interact badly: when any of them is released, the meta state is removed
    //  this is not wanted, especially because the state of the other key is not affected (still looks pressed)
    private fun metaOnPressKey(primaryCode: Int) {
        val metaCode = primaryCode.toMetaState() ?: return
        if (primaryCode.isMetaLock()) {
            // if unset -> lock, otherwise set to UNSET_ON_RELEASE so it's unset on release
            if (metaPressStates[primaryCode] != MetaPressState.LOCKED) {
                metaPressStates[primaryCode] = MetaPressState.LOCKED
                keyboardSwitcher.mainKeyboardView?.updateLockState(primaryCode, true)
                metaState = metaState or metaCode
            } else {
                metaPressStates[primaryCode] = MetaPressState.UNSET_ON_RELEASE
            }
            return
        }
        if (metaPressStates[primaryCode] == MetaPressState.RELEASED_BUT_ACTIVE) {
            // meta key is pressed again without other input -> should be disabled on release
            metaPressStates[primaryCode] = MetaPressState.UNSET_ON_RELEASE
        } else {
            // otherwise just press it normally
            metaPressStates[primaryCode] = MetaPressState.PRESSED
        }
        metaState = metaState or metaCode
        // pressed graphics are set anyway, no need to lock it
    }

    // looks like this is not called if there are no popups
    private fun metaOnLongPressKey(primaryCode: Int) {
        if (metaPressStates[primaryCode] != MetaPressState.PRESSED) return
        // we long-pressed a meta key that has popups -> disable so the meta state is not used for the popup
        metaPressStates[primaryCode] = MetaPressState.UNSET
        keyboardSwitcher.mainKeyboardView?.updateLockState(primaryCode, false)
        val metaCode = primaryCode.toMetaState() ?: return
        metaState = metaState and metaCode.inv()
    }

    private fun metaOnReleaseKey(primaryCode: Int) {
        val metaCode = primaryCode.toMetaState() ?: return
        val metaPressState = metaPressStates[primaryCode]
        if (metaPressState == MetaPressState.UNSET_ON_RELEASE) {
            metaPressStates[primaryCode] = MetaPressState.UNSET
            metaState = metaState and metaCode.inv()
            keyboardSwitcher.mainKeyboardView?.updateLockState(primaryCode, false)
        } else if (metaPressState == MetaPressState.PRESSED) {
            metaPressStates[primaryCode] = MetaPressState.RELEASED_BUT_ACTIVE
            keyboardSwitcher.mainKeyboardView?.updateLockState(primaryCode, true)
        }
    }

    private fun metaAfterCodeInput(primaryCode: Int) {
        val metaCode = primaryCode.toMetaState()
        if (metaCode != null) {
            // meta key might be a popup key, we just toggle between set and unset
            val metaPressState = metaPressStates[primaryCode] ?: MetaPressState.UNSET
            if (metaPressState == MetaPressState.UNSET) {
                metaPressStates[primaryCode] = MetaPressState.SET
                metaState = metaState or metaCode
                keyboardSwitcher.mainKeyboardView?.updateLockState(primaryCode, true)
            } else if (metaPressState == MetaPressState.SET) {
                metaPressStates[primaryCode] = MetaPressState.UNSET
                metaState = metaState and metaCode.inv()
                keyboardSwitcher.mainKeyboardView?.updateLockState(primaryCode, false)
            }
        } else if (metaState != 0) {
            // non-meta key -> unset all set / released_but_active, and mark pressed as UNSET_ON_RELEASE
            metaPressStates.forEach { key, value ->
                if (value == MetaPressState.RELEASED_BUT_ACTIVE || value == MetaPressState.SET) {
                    metaPressStates[key] = MetaPressState.UNSET
                    keyboardSwitcher.mainKeyboardView?.updateLockState(key, false)
                    val metaCode = key.toMetaState() ?: return@forEach
                    metaState = metaState and metaCode.inv()
                } else if (value == MetaPressState.PRESSED) {
                    metaPressStates[key] = MetaPressState.UNSET_ON_RELEASE
                }
            }
        }
    }

    companion object {
        private enum class MetaPressState {
            UNSET, // default state, not active
            SET, // enabled without onPressKey (e.g. in popup)
            PRESSED, // key is pressed
            UNSET_ON_RELEASE, // key is pressed, but state will be unset on release
            RELEASED_BUT_ACTIVE, // key was released without UNSET_ON_RELEASE state, meta state is still set
            LOCKED, // key is locked and will be released only by pressing the same key again
        }

        private fun Int.toMetaState() = when (this) {
            KeyCode.CTRL, KeyCode.CTRL_LOCK -> KeyEvent.META_CTRL_ON
            KeyCode.CTRL_LEFT               -> KeyEvent.META_CTRL_LEFT_ON
            KeyCode.CTRL_RIGHT              -> KeyEvent.META_CTRL_RIGHT_ON
            KeyCode.ALT, KeyCode.ALT_LOCK   -> KeyEvent.META_ALT_ON
            KeyCode.ALT_LEFT                -> KeyEvent.META_ALT_LEFT_ON
            KeyCode.ALT_RIGHT               -> KeyEvent.META_ALT_RIGHT_ON
            KeyCode.FN, KeyCode.FN_LOCK     -> KeyEvent.META_FUNCTION_ON
            KeyCode.META, KeyCode.META_LOCK -> KeyEvent.META_META_ON
            KeyCode.META_LEFT               -> KeyEvent.META_META_LEFT_ON
            KeyCode.META_RIGHT              -> KeyEvent.META_META_RIGHT_ON
            else -> null
        }

        private fun Int.isMetaLock() = this == KeyCode.CTRL_LOCK || this == KeyCode.ALT_LOCK || this == KeyCode.FN_LOCK || this == KeyCode.META_LOCK
    }
}
