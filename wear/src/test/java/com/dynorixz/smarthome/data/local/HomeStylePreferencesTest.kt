package com.dynorixz.smarthome.data.local

import android.app.Application
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HomeStylePreferencesTest {
    @Test fun allFourViewsRoundTripThroughTheExistingSettingsStore() = runBlocking {
        withTimeout(10_000) {
            val preferences = UserPreferences(RuntimeEnvironment.getApplication())
            val expected = listOf(HomeStylePreference.LIST, HomeStylePreference.DASHBOARD,
                HomeStylePreference.GALLERY, HomeStylePreference.APARTMENT)
            assertEquals(expected, HomeStylePreference.entries.toList())
            for (style in expected) {
                val options = AppSettings(homeStyle = style, theme = ThemePreference.DARK, syncIntervalMinutes = 15)
                preferences.updateSettings(options)
                assertEquals(options, preferences.settings.first())
            }
        }
    }
}
