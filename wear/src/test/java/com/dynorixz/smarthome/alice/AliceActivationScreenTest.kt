package com.dynorixz.smarthome.alice

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import com.dynorixz.smarthome.data.local.ThemePreference
import com.dynorixz.smarthome.ui.DynorixzTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w192dp-h192dp-round-xhdpi")
class AliceActivationScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun stoppedOptInDoesNotPretendToListenAndOffersVisibleStart() {
        render(ActivationUiState(wakeWordEnabled = true, assistantSelected = true))
        scrollTo("Запуск не активен")
        compose.onNodeWithText("Запуск не активен").assertIsDisplayed()
        compose.onNodeWithText("Слушаю слово «Алиса»").assertDoesNotExist()
        scrollTo("Включить запуск")
        compose.onNodeWithText("Включить запуск").assertIsDisplayed()
    }

    @Test fun modelErrorRemainsVisibleWithPermissionRecovery() {
        val error = "Локальная модель недоступна. Попробуйте включить запуск ещё раз."
        render(ActivationUiState(wakeWordEnabled = true, error = error))
        scrollTo(error)
        compose.onNodeWithText(error).assertIsDisplayed()
        scrollTo("Разрешения Home")
        compose.onNodeWithText("Разрешения Home").assertIsDisplayed()
        compose.onNodeWithText("Жест включён").assertDoesNotExist()
    }

    private fun render(state: ActivationUiState) {
        compose.setContent {
            DynorixzTheme(false, ThemePreference.DARK) {
                AliceActivationScreen(state, {}, {}, {}, {}, {}, {}, {})
            }
        }
    }

    private fun scrollTo(text: String) {
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text))
    }
}
