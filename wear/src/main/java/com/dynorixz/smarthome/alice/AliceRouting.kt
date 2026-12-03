package com.dynorixz.smarthome.alice

import com.dynorixz.smarthome.domain.SmartHome
import java.util.Locale

/** Routing is based on the user's words and optional cached Home names, never assistant directives. */
internal object AliceRouting {
    fun hasPropertyWords(text: String): Boolean = propertyWords.containsMatchIn(normalize(text))

    fun isHomeRequest(text: String, home: SmartHome? = null): Boolean {
        val phrase = normalize(text)
        if (phrase.isBlank() || explicitSearch.containsMatchIn(phrase) || appMarker.containsMatchIn(phrase)) return false
        if (generalExplanation.containsMatchIn(phrase)) return false
        // An "open" command opens an app/screen; it must never be interpreted as powering a device.
        if (Regex("^открой\\b").containsMatchIn(phrase)) return false
        if (Regex("^запусти\\b").containsMatchIn(phrase)) return shouldPreferHomeToApp(phrase, home)
        if (powerCommand.containsMatchIn(phrase)) return true
        val device = deviceWords.containsMatchIn(phrase)
        val known = home?.let { VoiceHomeCommands.hasNamedTarget(phrase, it, includeRooms = true) } == true
        val property = hasPropertyWords(phrase)
        if (otherControl.containsMatchIn(phrase)) return device || known || property || scenarioWords.containsMatchIn(phrase)
        if (property) return device || known || roomContext.containsMatchIn(phrase) || homeContext.containsMatchIn(phrase)
        return home?.scenarios?.any { normalize(it.name) == phrase } == true
    }

    fun shouldPreferHomeToApp(text: String, home: SmartHome? = null): Boolean {
        val phrase = normalize(text)
        if (!Regex("^запусти\\b").containsMatchIn(phrase) || appMarker.containsMatchIn(phrase)) return false
        val target = phrase.removePrefix("запусти").trim()
        if (commonAppNames.matches(target)) return false
        return deviceWords.containsMatchIn(target) || scenarioWords.containsMatchIn(target) ||
            home?.let { VoiceHomeCommands.hasNamedTarget(target, it) } == true
    }

    private fun normalize(text: String): String = text.lowercase(Locale.ROOT).replace('ё', 'е')
        .replace(Regex("[^а-яa-z0-9.,% -]"), " ").replace(Regex("\\s+"), " ").trim()
        .replace(Regex("^алиса[, ]+"), "").removePrefix("пожалуйста ").removeSuffix(" пожалуйста").trim()

    private val propertyWords = Regex("\\b(?:температур|градус|влажност|яркост|громкост|освещенност|заряд|батаре|цвет|показани|состояни)[а-я]*\\b")
    private val deviceWords = Regex("\\b(?:датчик|сенсор|прибор|устройств|девайс|ламп|люстр|светильник|свет|гирлянд|розетк|увлажнител|термостат|кондиционер|пылесос|робот|чайник|вентилятор|колонк|станци|обогревател|отоплен|телевизор|штор|жалюзи|бойлер)[а-я]*\\b")
    private val scenarioWords = Regex("\\bсценар[а-я]*\\b")
    private val appMarker = Regex("\\b(?:приложени[ея]|программ[аыу])\\b")
    private val powerCommand = Regex("^(?:включи|выключи|отключи|погаси|зажги|вруби|выруби)\\b")
    private val otherControl = Regex("^(?:активируй|установи|поставь|сделай|измени|добавь|убавь|увеличь|уменьши|настрой)\\b")
    private val explicitSearch = Regex("^(?:найди|поищи|ищи|загугли)\\b|\\bв интернете\\b")
    private val generalExplanation = Regex("^(?:почему|зачем|что такое|кто|где|как (?:выбрать|работает|работают|устроен|устроена|устроены|приготовить|измерить|узнать|рассчитать|сделать|уменьшить|увеличить))\\b|\\b(?:кипени|плавлен)[а-я]*\\b")
    private val homeContext = Regex("\\b(?:умн[а-я]* дом[а-я]*|дома|в доме|у меня дома|моего дома)\\b")
    private val roomContext = Regex("\\b(?:на|в|из|для|у) (?:кухн|спальн|гостин|коридор|ванн|кабинет|детск|комнат|прихож|балкон|гараж)[а-я]*\\b")
    private val commonAppNames = Regex("(?:telegram|телеграм|телеграмм|whatsapp|ватсап|ватсапп|spotify|спотифай|youtube(?: music)?|ютуб(?: музыка)?|google maps|гугл карты|карты|samsung health|самсунг хелс|здоровье)")
}
