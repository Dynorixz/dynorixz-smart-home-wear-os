package com.dynorixz.smarthome.alice

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.dynorixz.smarthome.data.local.ThemePreference
import com.dynorixz.smarthome.ui.DynorixzTheme
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w192dp-h192dp-round-xhdpi")
class AliceSettingsScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun controlsAndRecoveryRemainAvailableWhenBothIconsAreHidden() {
        compose.setContent {
            DynorixzTheme(false, ThemePreference.DARK) {
                AliceSettingsScreen(LauncherIcons(false, false), false, true, false, false, "",
                    { _, _ -> }, {}, {}, {}, {}, {})
            }
        }
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Вернуть оба значка"))
        compose.onNodeWithText("Вернуть оба значка").assertIsDisplayed()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Кнопка часов"))
        compose.onNodeWithText("Кнопка часов").assertIsDisplayed()
    }

    @Test fun signedOutHomeCardOffersSignInWithoutPretendingAliceProfileIsConnected() {
        var opens = 0
        renderAccount(HomeConnectionStatus.SIGNED_OUT) { opens++ }
        compose.onNodeWithText("Вход в Home не выполнен").assertIsDisplayed()
        compose.onNodeWithText("Войти в Home").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, opens) }
        compose.onNodeWithText("Home подключён").assertDoesNotExist()
        compose.onNodeWithText("Открыть Home").assertDoesNotExist()
    }

    @Test fun loadingHomeCardDoesNotClaimConnectionOrOfferAnotherLogin() {
        renderAccount(HomeConnectionStatus.LOADING)
        compose.onNodeWithText("Проверка входа Home…").assertIsDisplayed()
        compose.onNodeWithText("Home подключён").assertDoesNotExist()
        compose.onNodeWithText("Войти в Home").assertDoesNotExist()
        compose.onNodeWithText("Открыть Home").assertDoesNotExist()
    }

    @Test fun connectedHomeStatusKeepsPersonalAliceProfileLimitationExplicit() {
        var opens = 0
        compose.setContent {
            DynorixzTheme(false, ThemePreference.DARK) {
                AliceSettingsScreen(LauncherIcons(true, true), false, true, false, false, "",
                    { _, _ -> }, {}, {}, {}, {}, {},
                    homeConnection = HomeConnectionStatus.CONNECTED, onHome = { opens++ })
            }
        }
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Home подключён"))
        compose.onNodeWithText("Home подключён").assertIsDisplayed()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Открыть Home"))
        compose.onNodeWithText("Открыть Home").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, opens) }
        compose.onNodeWithText("Войти в Home").assertDoesNotExist()
        val explanation = "Управление домом использует вход Home. Отдельный вход в личный профиль Алисы пока недоступен."
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(explanation))
        compose.onNodeWithText(explanation).assertIsDisplayed()
    }

    private fun renderAccount(connection: HomeConnectionStatus, onHome: () -> Unit = {}) {
        compose.setContent {
            DynorixzTheme(false, ThemePreference.DARK) { HomeAccountCard(connection, onHome) }
        }
    }
}
