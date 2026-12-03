package com.dynorixz.smarthome.alice.watch

import kotlin.test.*
import org.junit.Test

class WatchCommandsTest {
    @Test fun contactCommandUsesOnlyTheUsersTarget() {
        assertEquals(WatchCommand.Call("маме"), WatchCommands.parse("Алиса, позвони маме"))
        assertEquals(WatchCommand.Call("+7 (900) 123-45-67"), WatchCommands.parse("Набери номер +7 (900) 123-45-67"))
    }

    @Test fun finalSpeechPunctuationIsRemovedWithoutChangingDecimalDurations() {
        assertEquals(WatchCommand.Call("+79991234567"), WatchCommands.parse("Позвони +79991234567."))
        assertEquals(WatchCommand.OpenApp("telegram"), WatchCommands.parse("Открой Telegram."))
        assertEquals(WatchCommand.Call("маме"), WatchCommands.parse("Позвони маме. ! ."))
        assertEquals(WatchCommand.Timer(90), WatchCommands.parse("Поставь таймер на 1.5 минуты."))
        assertEquals(WatchCommand.Alarm(7, 30), WatchCommands.parse("Поставь будильник на 7:30?!"))
    }

    @Test fun ordinaryQuestionsAndSearchAreNeverLocalActions() {
        assertNull(WatchCommands.parse("Найди в интернете как поставить будильник"))
        assertNull(WatchCommands.parse("Как позвонить маме"))
        assertNull(WatchCommands.parse("Не позвони маме"))
        assertNull(WatchCommands.parse("Запусти сценарий Ухожу"))
        assertNull(WatchCommands.parse("Включи лампу"))
    }

    @Test fun hiddenHomeStillHasExplicitCommands() {
        assertEquals(WatchCommand.OpenHome, WatchCommands.parse("Открой умный дом"))
        assertEquals(WatchCommand.OpenHomeSettings, WatchCommands.parse("Открой настройки Алисы"))
        assertEquals(WatchCommand.OpenHomeSettings, WatchCommands.parse("Открой настройки Home"))
        assertEquals(WatchCommand.OpenApp("телеграм"), WatchCommands.parse("Открой приложение Телеграм"))
    }

    @Test fun timersUnderstandDigitsWordsAndMixedUnits() {
        assertEquals(WatchCommand.Timer(300), WatchCommands.parse("Поставь таймер на пять минут"))
        assertEquals(WatchCommand.Timer(4800), WatchCommands.parse("Таймер на один час двадцать минут"))
        assertEquals(WatchCommand.Timer(90), WatchCommands.parse("Установи таймер на 1,5 минуты"))
        assertEquals(WatchCommand.Timer(90), WatchCommands.parse("Таймер на полторы минуты"))
        assertEquals(WatchCommand.Timer(330), WatchCommands.parse("Таймер на пять минут и тридцать секунд"))
        assertEquals(WatchCommand.Timer(1800), WatchCommands.parse("Таймер на полчаса"))
    }

    @Test fun invalidOrUnqualifiedDurationDoesNotStartAnArbitraryTimer() {
        for (s in listOf("Таймер на пять", "Таймер на ноль минут", "Таймер на -1 минуту", "Таймер на 999999 часов", "Таймер на 1,5 секунды"))
            assertIs<WatchCommand.Invalid>(WatchCommands.parse(s), s)
        assertEquals(WatchCommand.Timer(null), WatchCommands.parse("Открой таймер"))
    }

    @Test fun alarmsValidateTimeAndUnderstandRussianSpeech() {
        assertEquals(WatchCommand.Alarm(7, 30), WatchCommands.parse("Поставь будильник на семь тридцать"))
        assertEquals(WatchCommand.Alarm(19, 30), WatchCommands.parse("Будильник на 7:30 вечера"))
        assertEquals(WatchCommand.Alarm(21, 10), WatchCommands.parse("Будильник на двадцать один десять"))
        assertEquals(WatchCommand.Alarm(0, 0), WatchCommands.parse("Будильник на 12 ночи"))
        assertIs<WatchCommand.Invalid>(WatchCommands.parse("Будильник на 25:99"))
        assertIs<WatchCommand.Invalid>(WatchCommands.parse("Будильник на завтра на семь утра"))
    }

    @Test fun systemSettingsCommandsNeverPretendToToggleRadios() {
        assertEquals(WatchCommand.Settings(WatchSettingsPage.BLUETOOTH, true), WatchCommands.parse("Включи блютуз"))
        assertEquals(WatchCommand.Settings(WatchSettingsPage.WIFI), WatchCommands.parse("Открой настройки вай-фай"))
        assertEquals(WatchCommand.Settings(WatchSettingsPage.GENERAL), WatchCommands.parse("Открой настройки часов"))
        assertEquals(WatchCommand.Settings(WatchSettingsPage.SOUND), WatchCommands.parse("Открой звук"))
    }

    @Test fun localInformationIsDistinctFromHomeSensorReading() {
        assertEquals(WatchCommand.Battery, WatchCommands.parse("Какой заряд часов"))
        assertEquals(WatchCommand.Time, WatchCommands.parse("Который час?"))
        assertEquals(WatchCommand.Date, WatchCommands.parse("Какая сегодня дата"))
        assertNull(WatchCommands.parse("Какой заряд у датчика"))
        assertNull(WatchCommands.parse("Сколько времени в Москве"))
    }

    @Test fun phoneNumbersAreExplicitTelephoneNumbersAndNotServiceCodes() {
        assertEquals("+79001234567", WatchMatching.phoneNumber("+7 (900) 123-45-67"))
        assertNull(WatchMatching.phoneNumber("*100#"))
        assertNull(WatchMatching.phoneNumber("мама"))
        assertNull(WatchMatching.phoneNumber("12"))
    }

    @Test fun ambiguousContactsAndMultiplePhoneNumbersRequireChoice() {
        val contacts = listOf(WatchContact("1", "Иван Иванов", "79001112233"), WatchContact("2", "Иван Петров", "79001114455"))
        assertEquals(2, WatchMatching.contacts("Ивану", contacts).size)
        assertEquals(listOf("2"), WatchMatching.contacts("Ивану Петрову", contacts).map { it.id })
        val mum = listOf(WatchContact("3", "Мама", "79002223344", "Мобильный"), WatchContact("3", "Мама", "74955555555", "Домашний"))
        assertEquals(2, WatchMatching.contacts("маме", mum).size)
        assertTrue(WatchMatching.contacts("Несуществующий", contacts).isEmpty())
    }

    @Test fun contactDuplicatesDoNotCreateDuplicateIdenticalDestinations() {
        val contacts = listOf(WatchContact("1", "Мама", "+7 (900) 111-22-33"), WatchContact("1", "Мама", "+79001112233"))
        assertEquals(1, WatchMatching.contacts("маме", contacts).size)
    }

    @Test fun commonProperNamesKeepTheirIdentityThroughRussianCases() {
        val examples = mapOf("Андрей" to "Андрею", "Дмитрий" to "Дмитрию", "Максим" to "Максиму",
            "Сергей" to "Сергею", "Игорь" to "Игорю", "Любовь" to "Любови", "Павел" to "Павлу", "Лев" to "Льву")
        examples.forEach { (name, query) ->
            assertEquals(1, WatchMatching.contacts(query, listOf(WatchContact("1", name, "79001112233"))).size, "$query / $name")
        }
        assertTrue(WatchMatching.contacts("Петру", listOf(WatchContact("1", "Петров", "79001112233"))).isEmpty())
    }

    @Test fun appAliasesAndDuplicateLabelsAreDeterministic() {
        val apps = listOf(WatchApp("1", "org.telegram.watch", "Main", "Telegram", setOf("телеграм")),
            WatchApp("2", "another.telegram", "Main", "Telegram", setOf("телеграм")),
            WatchApp("3", "clock", "Main", "Часы"))
        assertEquals(setOf("1", "2"), WatchMatching.apps("Телеграм", apps).map { it.id }.toSet())
        assertTrue(WatchMatching.apps("Несуществующее приложение", apps).isEmpty())
    }
}
