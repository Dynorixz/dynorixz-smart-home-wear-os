package com.dynorixz.smarthome.alice

import com.dynorixz.smarthome.domain.*
import kotlin.test.*
import kotlinx.serialization.json.*
import org.junit.Test

class VoiceHomeCommandsTest {
    private val power = Capability.OnOff("on", true, true, JsonPrimitive(false), null)
    private fun light(id: String, name: String, room: String) = Device(id, name, "devices.types.light", room, "h", emptyList(), listOf(power), emptyList(), true)
    private fun home(devices: List<Device> = listOf(light("a", "Лампа", "k"), light("b", "Лампа", "s")), scenarios: List<Scenario> = emptyList()) =
        SmartHome(listOf(Room("k", "Кухня", "h", listOf("a")), Room("s", "Спальня", "h", listOf("b"))), emptyList(), devices, scenarios, emptyList(), null, 1, false)

    @Test fun identicalNamesRequireUserChoice() {
        val plan = VoiceHomeCommands.resolve("Включи лампу", home())!!
        assertEquals(setOf("a", "b"), plan.targets.map { it.id }.toSet())
        assertEquals(VoiceOperation.Power(true), plan.operation)
    }
    @Test fun roomInflectionDisambiguatesTheDevice() {
        val plan = VoiceHomeCommands.resolve("Алиса включи лампу на кухне", home())!!
        assertEquals(listOf("a"), plan.targets.map { it.id })
    }
    @Test fun deviceInflectionIsRecognized() {
        val plan = VoiceHomeCommands.resolve("Выключи люстру", home(listOf(light("c", "Люстра", "s"))))!!
        assertEquals("c", plan.targets.single().id)
        assertEquals(VoiceOperation.Power(false), plan.operation)
    }
    @Test fun unknownTargetDoesNotSelectAnArbitraryLight() {
        assertTrue(VoiceHomeCommands.resolve("Включи гирлянду", home())!!.targets.isEmpty())
    }
    @Test fun negatedInstructionDoesNotProduceAControlPlan() {
        assertNull(VoiceHomeCommands.resolve("Не выключи лампу", home()))
    }
    @Test fun conflictingInstructionsAreNotAppliedAsOneAction() {
        assertFailsWith<IllegalArgumentException> { VoiceHomeCommands.resolve("Включи лампу и выключи люстру", home()) }
    }
    @Test fun scenarioRequiresItsMatchingName() {
        val scenarios = listOf(Scenario("night", "Спокойной ночи"), Scenario("away", "Ухожу"))
        val plan = VoiceHomeCommands.resolve("Запусти сценарий спокойной ночи", home(scenarios = scenarios))!!
        assertEquals("night", plan.targets.single().id)
        assertEquals(VoiceOperation.Scenario, plan.operation)
    }
    @Test fun duplicateScenarioNamesAlsoRequireChoice() {
        val plan = VoiceHomeCommands.resolve("Запусти сценарий ночь", home(scenarios = listOf(Scenario("1", "Ночь"), Scenario("2", "Ночь"))))!!
        assertEquals(2, plan.targets.size)
    }
    @Test fun rangeIsValidatedBeforeSendingAndRespectsDevicePrecision() {
        val capability = Capability.Range("temperature", "unit.temperature.celsius", true, ValueRange(16.0, 30.0, .5), true, true, JsonPrimitive(20), null)
        assertEquals(JsonPrimitive(21.5), VoiceHomeCommands.action(VoiceOperation.Range("temperature", 21.3), listOf(capability)).value)
        assertFailsWith<IllegalArgumentException> { VoiceHomeCommands.action(VoiceOperation.Range("temperature", 100.0), listOf(capability)) }
    }
    @Test fun missingSensorValueDoesNotTurnIntoZero() {
        val device = light("a", "Датчик", "s").copy(properties = listOf(DeviceProperty.FloatValue("temperature", "unit.temperature.celsius", null, true, true, null)))
        assertFailsWith<IllegalArgumentException> { VoiceHomeCommands.reading(device, "temperature") }
    }
    @Test fun colorPreservesKnownBrightnessIncludingZero() {
        val color = Capability.ColorSetting("hsv", "hsv", null, emptyList(), true, true,
            buildJsonObject { put("h", 120); put("s", 100); put("v", 0) }, null)
        val action = VoiceHomeCommands.action(VoiceOperation.Color(0, 0xFF0000), listOf(color))
        assertEquals(JsonPrimitive(0.0), action.value.jsonObject["v"])
    }
    @Test fun colorDoesNotGuessUnknownBrightness() {
        val color = Capability.ColorSetting("hsv", "hsv", null, emptyList(), true, true, null, null)
        assertFailsWith<IllegalArgumentException> { VoiceHomeCommands.action(VoiceOperation.Color(0, 0xFF0000), listOf(color)) }
    }
    @Test fun ordinaryQuestionIsLeftForAlice() {
        assertNull(VoiceHomeCommands.resolve("Как тебя зовут", home()))
    }
    @Test fun aRoomNamedKettleCannotWinOverTheRequestedLight() {
        val kettle = light("kettle", "Кухня", "k").copy(type = "devices.types.cooking.kettle")
        val plan = VoiceHomeCommands.resolve("Включи свет на кухне", home(listOf(light("a", "Лампа", "k"), kettle)))!!
        assertEquals(listOf("a"), plan.targets.map { it.id })
    }
    @Test fun explicitlyNamedLampSocketRemainsControllable() {
        val socket = light("socket", "Лампа", "k").copy(type = "devices.types.socket")
        assertEquals("socket", VoiceHomeCommands.resolve("Включи лампу", home(listOf(socket)))!!.targets.single().id)
    }
    @Test fun combinedPowerAndBrightnessIsNotSilentlyReducedToPowerOnly() {
        val brightness = Capability.Range("brightness", "unit.percent", true, ValueRange(1.0, 100.0, 1.0), true, true, JsonPrimitive(10), null)
        val device = light("a", "Лампа", "k").copy(capabilities = listOf(power, brightness))
        val plan = VoiceHomeCommands.resolve("Включи лампу с яркостью 30 процентов", home(listOf(device)))!!
        val actions = VoiceHomeCommands.actions(plan.operation, device.capabilities)
        assertEquals(listOf("brightness", "on"), actions.map { it.instance })
        assertEquals(JsonPrimitive(30.0), actions.first().value)
        assertEquals(JsonPrimitive(true), actions.last().value)
    }
    @Test fun currentBrightnessCanBeReadFromAnAdvertisedCapability() {
        val cap = Capability.Range("brightness", "unit.percent", true, ValueRange(1.0, 100.0, 1.0), true, true, JsonPrimitive(36), null)
        val device = light("a", "Лампа", "k").copy(capabilities = listOf(power, cap))
        assertEquals(VoiceOperation.Read("brightness"), VoiceHomeCommands.resolve("Какая яркость лампы", home(listOf(device)))!!.operation)
        assertEquals("Лампа: 36 процентов.", VoiceHomeCommands.reading(device, "brightness"))
    }
}
