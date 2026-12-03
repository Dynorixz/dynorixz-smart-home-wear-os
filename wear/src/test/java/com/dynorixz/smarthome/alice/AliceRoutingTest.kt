package com.dynorixz.smarthome.alice

import com.dynorixz.smarthome.domain.*
import kotlin.test.*
import org.junit.Test

class AliceRoutingTest {
    private val home = SmartHome(
        listOf(Room("office", "Офис", "h", listOf("stream"))), emptyList(),
        listOf(Device("stream", "Поток", "devices.types.fan", "office", "h", emptyList(), emptyList(), emptyList(), true)),
        listOf(Scenario("away", "Ухожу")), emptyList(), null, 0, false,
    )

    @Test fun propertyWordsAloneDoNotRequireHomeOrAuthentication() {
        for (query in listOf("Температура на Марсе", "Температура кипения воды", "Почему батарея быстро садится?", "Какой цвет неба?", "Какая температура?")) {
            assertTrue(AliceRouting.hasPropertyWords(query), query)
            assertFalse(AliceRouting.isHomeRequest(query), query)
        }
    }

    @Test fun explicitSensorQueriesRemainHomeEvenForAnOutdoorSensor() {
        for (query in listOf("Температура датчика на улице", "Какой заряд датчика", "Покажи влажность сенсора", "Сколько градусов на кухне"))
            assertTrue(AliceRouting.isHomeRequest(query), query)
        assertFalse(AliceRouting.isHomeRequest("Температура на улице"))
    }

    @Test fun deviceControlAndNumericPropertiesStayHome() {
        for (query in listOf("Яркость люстры 30", "Включи свет", "Выключи неизвестный прибор", "Сделай лампу красной", "Установи громкость 20"))
            assertTrue(AliceRouting.isHomeRequest(query), query)
    }

    @Test fun launchDeviceClassesIsDistinctFromLaunchingApps() {
        for (query in listOf("Запусти пылесос", "Запусти увлажнитель", "Запусти сценарий Ухожу")) {
            assertTrue(AliceRouting.shouldPreferHomeToApp(query), query)
            assertTrue(AliceRouting.isHomeRequest(query), query)
        }
        for (query in listOf("Запусти Telegram", "Запусти приложение пылесос", "Запусти программу Spotify")) {
            assertFalse(AliceRouting.shouldPreferHomeToApp(query, home), query)
            assertFalse(AliceRouting.isHomeRequest(query, home), query)
        }
        val conflictingName = home.copy(devices = listOf(home.devices.single().copy(name = "Telegram")))
        assertFalse(AliceRouting.shouldPreferHomeToApp("Запусти Telegram", conflictingName))
    }

    @Test fun cachedDeviceNamesRouteWithoutRequiringItsClassInTheName() {
        assertTrue(AliceRouting.shouldPreferHomeToApp("Запусти Поток", home))
        assertTrue(AliceRouting.isHomeRequest("Громкость Потока", home))
        assertFalse(AliceRouting.shouldPreferHomeToApp("Запусти Поток"))
        assertFalse(AliceRouting.shouldPreferHomeToApp("Запусти неизвестное приложение", home))
    }

    @Test fun cachedRoomNamesArePropertyContextButNotADeviceToLaunch() {
        assertTrue(AliceRouting.isHomeRequest("Температура в офисе", home))
        assertFalse(AliceRouting.isHomeRequest("Температура в офисе"))
        assertFalse(AliceRouting.shouldPreferHomeToApp("Запусти офис", home))
    }

    @Test fun openingADeviceNameNeverMeansPoweringItOn() {
        assertFalse(AliceRouting.shouldPreferHomeToApp("Открой пылесос", home))
        assertFalse(AliceRouting.isHomeRequest("Открой Поток", home))
        assertFalse(AliceRouting.isHomeRequest("Открой яркость лампы", home))
    }

    @Test fun explicitSearchAndExplanationsDoNotExecuteHomeCommands() {
        for (query in listOf("Найди как включить свет", "Включи лампу в интернете", "Что такое температура датчика", "Как работает умный дом", "Почему лампа не включается"))
            assertFalse(AliceRouting.isHomeRequest(query, home), query)
    }

    @Test fun assistantPrefixAndPolitenessDoNotBreakLocalRouting() {
        assertTrue(AliceRouting.isHomeRequest("Алиса, пожалуйста включи люстру"))
        assertTrue(AliceRouting.shouldPreferHomeToApp("Пожалуйста запусти Поток", home))
        assertFalse(AliceRouting.isHomeRequest("Алиса, какой цвет неба?"))
    }

    @Test fun exactScenarioNameCanUseTheExistingVoiceScenarioResolver() {
        assertTrue(AliceRouting.isHomeRequest("Ухожу", home))
        assertFalse(AliceRouting.isHomeRequest("Ухожу в отпуск", home))
    }
}
