// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.settings

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.content.res.Resources
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class SettingsTest {
    private val prefs = Mockito.mock(SharedPreferences::class.java)
    private val context = Mockito.mock(Context::class.java)
    private val resources = Mockito.mock(Resources::class.java)
    private val configuration = Configuration()

    @BeforeTest
    fun setUp() {
        Mockito.`when`(context.resources).thenReturn(resources)
        Mockito.`when`(resources.configuration).thenReturn(configuration)
        configuration.keyboard = Configuration.KEYBOARD_NOKEYS
        Mockito.`when`(prefs.contains(Settings.PREF_ENABLE_T9_MULTI_TAP)).thenReturn(false)
    }

    @Test fun `numeric keypad configuration enables an unset preference`() {
        configuration.keyboard = Configuration.KEYBOARD_12KEY

        assertTrue(Settings.readEnableT9MultiTap(prefs, context))
    }

    @Test fun `explicit off overrides numeric keypad detection`() {
        configuration.keyboard = Configuration.KEYBOARD_12KEY
        Mockito.`when`(prefs.contains(Settings.PREF_ENABLE_T9_MULTI_TAP)).thenReturn(true)
        Mockito.`when`(
            prefs.getBoolean(Settings.PREF_ENABLE_T9_MULTI_TAP, Defaults.PREF_ENABLE_T9_MULTI_TAP)
        ).thenReturn(false)

        assertFalse(Settings.readEnableT9MultiTap(prefs, context))
    }

    @Test fun `explicit on works without numeric keypad detection`() {
        Mockito.`when`(prefs.contains(Settings.PREF_ENABLE_T9_MULTI_TAP)).thenReturn(true)
        Mockito.`when`(
            prefs.getBoolean(Settings.PREF_ENABLE_T9_MULTI_TAP, Defaults.PREF_ENABLE_T9_MULTI_TAP)
        ).thenReturn(true)

        assertTrue(Settings.readEnableT9MultiTap(prefs, context))
    }
}
