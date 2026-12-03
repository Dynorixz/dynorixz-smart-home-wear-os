package com.dynorixz.smarthome.alice

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import com.dynorixz.smarthome.alice.search.SearchPage
import com.dynorixz.smarthome.alice.search.SearchResult
import com.dynorixz.smarthome.data.local.ThemePreference
import com.dynorixz.smarthome.ui.DynorixzTheme
import java.io.File
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w192dp-h192dp-round-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AliceScreenTest {
    @get:Rule val compose = createComposeRule()
    @Test fun renderIdle() {
        render("alice-idle", AliceState())
        compose.onNodeWithText("Спросите Алису").assertIsDisplayed()
        compose.onNodeWithText("Кнопка часов").assertDoesNotExist()
        compose.onNodeWithText("Проверить голос").assertDoesNotExist()
        compose.onNodeWithText("Войти в Home").assertDoesNotExist()
    }
    @Test fun renderListening() = render("alice-listening", AliceState(phase = AlicePhase.LISTENING, level = .7f))
    @Test fun renderReply() {
        render("alice-reply", AliceState(phase = AlicePhase.ANSWER, heard = "Включи люстру", answer = "Люстра: включено."))
        compose.onNodeWithText("Люстра: включено.").assertIsDisplayed()
        compose.onNodeWithText("Войти в Home").assertDoesNotExist()
    }
    @Test fun actualHomeAuthErrorShowsFunctionalLoginAction() {
        var logins = 0
        render("alice-home-login", AliceState(phase = AlicePhase.ERROR, heard = "Включи люстру",
            answer = "Для управления домом войдите в Home.", requiresHomeLogin = true),
            onHomeLogin = { logins++ })
        compose.onNodeWithText("Войти в Home").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, logins) }
        compose.onNodeWithText("Кнопка часов").assertDoesNotExist()
        compose.onNodeWithText("Проверить голос").assertDoesNotExist()
    }
    @Test fun ordinaryErrorDoesNotOfferHomeLogin() {
        render("alice-search-error", AliceState(phase = AlicePhase.ERROR,
            answer = "Поиск временно недоступен. Попробуйте позже."))
        compose.onNodeWithText("Войти в Home").assertDoesNotExist()
    }
    @Test fun renderRealSearchCardsWithProvider() {
        val result = SearchResult("Как устроен умный дом", "Свет, датчики и сценарии на часах.", "https://example.org/home", "example.org")
        var opened: Pair<SearchResult, Boolean>? = null
        render("alice-search", AliceState(phase = AlicePhase.ANSWER, heard = "Найди умный дом", searchQuery = "умный дом",
            answer = result.snippet, searchPage = SearchPage("умный дом", listOf(result), "DuckDuckGo"))) { selected, phone ->
            opened = selected to phone
        }
        compose.onNodeWithText(result.title).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(result to false, opened) }
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("На телефоне"))
        compose.onNodeWithText("На телефоне").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(result to true, opened) }
        capture("alice-search-phone")
    }
    @Test fun fallbackNoticeIsVisibleBeforeEncyclopediaResults() {
        val notice = "Веб-поиск временно недоступен. Показаны статьи Википедии."
        val result = SearchResult("Умный дом", "Статья энциклопедии", "https://ru.wikipedia.org/wiki/Home", "ru.wikipedia.org")
        render("alice-search-fallback", AliceState(phase = AlicePhase.ANSWER, searchQuery = "умный дом",
            searchPage = SearchPage("умный дом", listOf(result), "Википедия", notice)))
        compose.onNodeWithText(notice).assertIsDisplayed()
    }
    @Test fun linkFailureAndPhoneActionAreVisibleWithoutFooterOverlap() {
        val result = SearchResult("Умный дом", "Статья", "https://example.org/home", "example.org")
        val message = "Браузер на часах недоступен. Можно открыть на телефоне."
        render("alice-search-status", AliceState(phase = AlicePhase.ANSWER, searchQuery = "умный дом",
            searchPage = SearchPage("умный дом", listOf(result), "DuckDuckGo"),
            activeLinkUrl = result.url, linkStatus = message))
        compose.onNodeWithText(message).assertIsDisplayed()
        compose.onNodeWithText("На телефоне").assertIsDisplayed()
    }
    private fun render(name: String, state: AliceState, onHomeLogin: () -> Unit = {},
        onOpen: (SearchResult, Boolean) -> Unit = { _, _ -> }) {
        compose.setContent { Box(Modifier.size(192.dp).clip(CircleShape)) {
            DynorixzTheme(false, ThemePreference.DARK) { AliceScreen(state, {}, {}, {}, {}, {}, onOpen, onHomeLogin) }
        } }
        compose.waitForIdle()
        capture(name)
    }
    private fun capture(name: String) {
        val target = File("build/alice-screenshots/$name.png").apply { parentFile?.mkdirs() }
        target.outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
