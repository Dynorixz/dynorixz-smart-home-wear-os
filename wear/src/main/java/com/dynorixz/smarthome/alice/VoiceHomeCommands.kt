package com.dynorixz.smarthome.alice

import com.dynorixz.smarthome.domain.*
import kotlinx.serialization.json.*
import java.util.Locale

internal enum class VoiceTargetKind { DEVICE, GROUP, SCENARIO }
internal data class VoiceTarget(val id: String, val name: String, val kind: VoiceTargetKind, val room: String = "")
internal sealed interface VoiceOperation {
    data class Power(val on: Boolean) : VoiceOperation
    data class Range(val instance: String, val value: Double, val turnOn: Boolean = false) : VoiceOperation
    data class Color(val hue: Int, val rgb: Int, val turnOn: Boolean = false) : VoiceOperation
    data class Read(val instance: String) : VoiceOperation
    data object Scenario : VoiceOperation
}
internal data class VoicePlan(val targets: List<VoiceTarget>, val operation: VoiceOperation)

/** Resolve only the user's final recognized utterance, never directives returned by the assistant. */
internal object VoiceHomeCommands {
    /** Lexical target context only: unlike resolve(), this never infers a lone sensor. */
    fun hasNamedTarget(text: String, home: SmartHome, includeRooms: Boolean = false): Boolean {
        val phrase = normalize(text)
        val tokens = words(phrase)
        val names = home.devices.map { it.name } + home.groups.map { it.name } +
            if (includeRooms) home.rooms.map { it.name } else emptyList()
        return names.any { score(phrase, tokens, it) > 0 }
    }

    fun resolve(utterance: String, home: SmartHome): VoicePlan? {
        val phrase = normalize(utterance).removePrefix("алиса ").trim()
        val tokens = words(phrase)
        if (Regex("\\bне\\s+(включ|выключ|отключ|запуска|активир)").containsMatchIn(phrase)) return null
        val powerOn = Regex("\\b(включи|зажги|запусти|активируй)\\b").containsMatchIn(phrase)
        val powerOff = Regex("\\b(выключи|отключи|погаси|выруби)\\b").containsMatchIn(phrase)
        require(!(powerOn && powerOff)) { "Скажите одну команду за раз, чтобы я точно выбрала действие." }
        val number = Regex("-?\\d+(?:[.,]\\d+)?").find(phrase)?.value?.replace(',', '.')?.toDoubleOrNull()
        val scenarioRequested = phrase.contains("сценар") || Regex("^(запусти|активируй|выполни) ").containsMatchIn(phrase)
        if (scenarioRequested || home.scenarios.any { normalize(it.name) == phrase }) {
            val scenarios = home.scenarios.map { VoiceTarget(it.id, it.name, VoiceTargetKind.SCENARIO) }
            val matches = best(phrase, tokens, scenarios)
            if (matches.isNotEmpty() || phrase.contains("сценар")) return VoicePlan(matches, VoiceOperation.Scenario)
        }
        val colors = listOf(Triple("красн", 0, 0xFF0000), Triple("оранж", 30, 0xFF8000),
            Triple("желт", 60, 0xFFFF00), Triple("зелен", 120, 0x00FF00),
            Triple("голуб", 180, 0x00FFFF), Triple("син", 240, 0x0000FF),
            Triple("фиолет", 275, 0x9500FF), Triple("розов", 320, 0xFF00AA), Triple("бел", 0, 0xFFFFFF))
        val color = colors.firstOrNull { (name) -> tokens.any { it.startsWith(name) } }
        val operation: VoiceOperation = when {
            powerOff -> VoiceOperation.Power(false)
            number != null && phrase.contains("ярк") -> VoiceOperation.Range("brightness", number, powerOn)
            number != null && phrase.contains("громк") -> VoiceOperation.Range("volume", number, powerOn)
            number != null && (phrase.contains("температур") || phrase.contains("градус")) -> VoiceOperation.Range("temperature", number, powerOn)
            color != null && (powerOn || phrase.contains("цвет") || phrase.contains("сделай") || phrase.contains("поставь")) -> VoiceOperation.Color(color.second, color.third, powerOn)
            powerOn -> VoiceOperation.Power(true)
            phrase.contains("яркост") -> VoiceOperation.Read("brightness")
            phrase.contains("громкост") -> VoiceOperation.Read("volume")
            phrase.contains("температур") -> VoiceOperation.Read("temperature")
            phrase.contains("влажност") -> VoiceOperation.Read("humidity")
            phrase.contains("заряд") || phrase.contains("батаре") -> VoiceOperation.Read("battery_level")
            phrase.contains("освещенност") -> VoiceOperation.Read("illumination")
            else -> return null
        }
        val requestedKinds = listOf("devices.types.light", "devices.types.socket", "devices.types.humidifier", "devices.types.thermostat", "devices.types.smart_speaker", "devices.types.vacuum_cleaner", "devices.types.cooking.kettle", "devices.types.fan")
            .map(::aliases).filter { family -> family.any { alias -> tokens.any { it.startsWith(alias) } } }
        require(requestedKinds.size <= 1) { "Назовите один прибор или группу за раз." }
        val requestedKind = requestedKinds.firstOrNull()
        val mentionedRooms = home.rooms.filter { room -> words(room.name).let { it.isNotEmpty() && tokens.containsAll(it) } }.map { it.id }.toSet()
        val targets = mutableListOf<Pair<VoiceTarget, Int>>()
        for (device in home.devices) {
            if (mentionedRooms.isNotEmpty() && device.roomId !in mentionedRooms) continue
            if (!matchesKind(requestedKind, device.name, device.type)) continue
            if (!supports(operation, device.capabilities, device.properties)) continue
            val room = home.rooms.firstOrNull { it.id == device.roomId }?.name.orEmpty()
            val target = VoiceTarget(device.id, device.name, VoiceTargetKind.DEVICE, room)
            val nameScore = score(phrase, tokens, device.name)
            val aliasScore = if (aliases(device.type).any { alias -> tokens.any { it.startsWith(alias) } }) 30 else 0
            targets += target to maxOf(nameScore, aliasScore)
        }
        if (operation !is VoiceOperation.Read) for (group in home.groups) {
            if (mentionedRooms.isNotEmpty() && home.devices.none { it.id in group.deviceIds && it.roomId in mentionedRooms }) continue
            if (!supports(operation, group.capabilities, emptyList())) continue
            if (!matchesKind(requestedKind, group.name, group.type)) continue
            targets += VoiceTarget(group.id, group.name, VoiceTargetKind.GROUP, "Группа") to score(phrase, tokens, group.name)
        }
        val highest = targets.maxOfOrNull { it.second } ?: 0
        val selected = targets.filter { it.second == highest && highest > 0 }.map { it.first }
        // A lone sensor may be queried without its name; commands always require a target.
        val inferred = if (selected.isEmpty() && operation is VoiceOperation.Read && targets.size == 1) targets.map { it.first } else selected
        return VoicePlan(inferred, operation)
    }

    fun actions(operation: VoiceOperation, capabilities: List<Capability>): List<CapabilityAction> {
        val property = action(operation, capabilities)
        val turnOn = (operation as? VoiceOperation.Range)?.turnOn == true || (operation as? VoiceOperation.Color)?.turnOn == true
        if (!turnOn) return listOf(property)
        val power = capabilities.filterIsInstance<Capability.OnOff>().firstOrNull()
        require(power != null) { "Прибор не поддерживает отдельную команду включения." }
        return listOf(property, CapabilityActionFactory.boolean(power, true))
    }

    fun action(operation: VoiceOperation, capabilities: List<Capability>): CapabilityAction = when (operation) {
        is VoiceOperation.Power -> CapabilityActionFactory.boolean(capabilities.filterIsInstance<Capability.OnOff>().first(), operation.on)
        is VoiceOperation.Range -> {
            val cap = capabilities.filterIsInstance<Capability.Range>().first { it.instance == operation.instance }
            require(operation.value.isFinite() && operation.value in cap.range.min..cap.range.max) {
                "Доступный диапазон: ${number(cap.range.min)}–${number(cap.range.max)}"
            }
            require(cap.randomAccess) { "Прибор не поддерживает установку точного значения" }
            CapabilityActionFactory.range(cap, operation.value)
        }
        is VoiceOperation.Color -> {
            val cap = capabilities.filterIsInstance<Capability.ColorSetting>().first { it.colorModel in setOf("hsv", "rgb") }
            if (cap.colorModel == "rgb") CapabilityActionFactory.color(cap, "rgb", JsonPrimitive(operation.rgb))
            else {
                val brightness = capabilities.filterIsInstance<Capability.Range>().firstOrNull { it.instance == "brightness" }
                    ?.value?.jsonPrimitive?.doubleOrNull ?: (cap.value as? JsonObject)?.get("v")?.jsonPrimitive?.doubleOrNull
                require(brightness != null) { "Неизвестна текущая яркость. Обновите состояние прибора в Home." }
                CapabilityActionFactory.color(cap, "hsv", buildJsonObject {
                    put("h", operation.hue); put("s", if (operation.rgb == 0xFFFFFF) 0 else 100); put("v", brightness)
                })
            }
        }
        else -> error("Для этого действия команда прибора не требуется")
    }

    fun confirmation(target: VoiceTarget, operation: VoiceOperation): String = when (operation) {
        is VoiceOperation.Power -> "${target.name}: ${if (operation.on) "включено" else "выключено"}."
        is VoiceOperation.Range -> "${target.name}: ${number(operation.value)}${if (operation.instance == "temperature") " градусов" else " процентов"}${if (operation.turnOn) ", включено" else ""}."
        is VoiceOperation.Color -> "Цвет изменён: ${target.name}${if (operation.turnOn) ", включено" else ""}."
        VoiceOperation.Scenario -> "Сценарий «${target.name}» запущен."
        is VoiceOperation.Read -> target.name
    }

    fun reading(device: Device, instance: String): String {
        val value = device.properties.filterIsInstance<DeviceProperty.FloatValue>().firstOrNull { it.instance == instance }?.value
            ?: device.capabilities.filterIsInstance<Capability.Range>().firstOrNull { it.instance == instance }?.value?.jsonPrimitive?.doubleOrNull
            ?: throw IllegalArgumentException("Показание пока недоступно")
        val suffix = when (instance) { "temperature" -> "градусов"; "illumination" -> "люкс"; else -> "процентов" }
        return "${device.name}: ${number(value)} $suffix."
    }

    private fun supports(op: VoiceOperation, capabilities: List<Capability>, properties: List<DeviceProperty>): Boolean = when (op) {
        is VoiceOperation.Power -> capabilities.any { it is Capability.OnOff }
        is VoiceOperation.Range -> capabilities.any { it is Capability.Range && it.instance == op.instance }
        is VoiceOperation.Color -> capabilities.any { it is Capability.ColorSetting && it.colorModel in setOf("hsv", "rgb") }
        is VoiceOperation.Read -> properties.any { it is DeviceProperty.FloatValue && it.instance == op.instance } ||
            capabilities.any { it is Capability.Range && it.instance == op.instance }
        VoiceOperation.Scenario -> false
    }

    private fun best(phrase: String, tokens: Set<String>, targets: List<VoiceTarget>): List<VoiceTarget> {
        val scored = targets.map { it to score(phrase, tokens, it.name) }
        val highest = scored.maxOfOrNull { it.second } ?: 0
        return scored.filter { it.second == highest && highest > 0 }.map { it.first }
    }
    private fun score(phrase: String, tokens: Set<String>, name: String): Int {
        val cleaned = normalize(name)
        val named = words(cleaned)
        if (named.isEmpty()) return 0
        return when {
            Regex("(?:^| )${Regex.escape(cleaned)}(?: |$)").containsMatchIn(phrase) -> 100 + named.size
            tokens.containsAll(named) -> 80 + named.size
            else -> 0
        }
    }
    private fun aliases(type: String) = when {
        type.contains("light") -> listOf("свет", "ламп", "люстр", "светильник")
        type.contains("socket") -> listOf("розетк")
        type.contains("humidifier") -> listOf("увлажнител")
        type.contains("thermostat") -> listOf("термостат", "отоплен", "кондиционер")
        type.contains("speaker") -> listOf("колонк", "станц")
        type.contains("vacuum") -> listOf("пылесос", "робот")
        type.contains("kettle") -> listOf("чайник")
        type.contains("fan") -> listOf("вентилятор")
        else -> emptyList()
    }
    private fun matchesKind(requested: List<String>?, name: String, type: String): Boolean = requested == null ||
        aliases(type).any { it in requested } || words(name).any { token -> requested.any { token.startsWith(it) } }
    private fun normalize(text: String) = text.lowercase(Locale.ROOT).replace('ё', 'е').replace(Regex("[^а-яa-z0-9.,% -]"), " ").replace(Regex("\\s+"), " ").trim()
    private fun words(text: String): Set<String> = Regex("[а-яa-z]+|\\d+").findAll(normalize(text)).map { stem(it.value) }.toSet()
    private fun stem(word: String): String {
        val ending = listOf("иями", "ами", "ями", "ого", "ему", "ому", "ыми", "ая", "яя", "ое", "ее", "ий", "ый", "ой", "ым", "им", "ов", "ев", "ам", "ям", "ом", "ем", "ах", "ях", "ы", "и", "а", "я", "у", "ю", "е", "о").firstOrNull { word.endsWith(it) && word.length - it.length >= 3 }
        return if (ending == null) word else word.dropLast(ending.length)
    }
    private fun number(value: Double) = if (value == value.toLong().toDouble()) value.toLong().toString() else String.format(Locale.forLanguageTag("ru"), "%.1f", value)
}
