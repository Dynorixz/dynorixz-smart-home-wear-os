package com.dynorixz.smarthome.alice.watch

import java.util.Locale

internal sealed interface WatchCommand {
    data class Call(val query: String) : WatchCommand
    data class OpenApp(val query: String) : WatchCommand
    data object OpenHome : WatchCommand
    data object OpenHomeSettings : WatchCommand
    data class Timer(val seconds: Int?) : WatchCommand
    data class Alarm(val hour: Int?, val minute: Int = 0) : WatchCommand
    data class Settings(val page: WatchSettingsPage, val changeRequested: Boolean = false) : WatchCommand
    data object Battery : WatchCommand
    data object Time : WatchCommand
    data object Date : WatchCommand
    data class Invalid(val message: String) : WatchCommand
}

internal enum class WatchSettingsPage { GENERAL, WIFI, BLUETOOTH, SOUND, DISPLAY, BATTERY }

/** Only explicit user utterances are parsed. Assistant/server directives never enter this parser. */
internal object WatchCommands {
    fun parse(text: String): WatchCommand? {
        val phrase = clean(text).removePrefix("алиса ").removePrefix("пожалуйста ").removeSuffix(" пожалуйста").trim()
        Regex("^(?:позвони|набери|сделай звонок)(?: (?:контакту|абоненту))? (.+)$").matchEntire(phrase)?.let {
            return WatchCommand.Call(it.groupValues[1].removePrefix("по номеру ").removePrefix("на номер ").removePrefix("номер ").trim())
        }
        if (phrase in setOf("который час", "сколько времени", "какое время", "какое сейчас время", "время", "время сейчас")) return WatchCommand.Time
        if (phrase in setOf("какая сегодня дата", "какая дата", "какое сегодня число", "какой сегодня день", "какой сегодня день недели", "сегодняшняя дата")) return WatchCommand.Date
        if (Regex("^(?:какой (?:сейчас )?заряд(?: (?:батареи|часов))?|сколько (?:заряда|батареи)(?: осталось)?(?: на часах)?|сколько процентов (?:заряда|батареи)(?: осталось)?(?: на часах)?|заряд часов|батарея часов)$").matches(phrase)) return WatchCommand.Battery

        val settingsArgument = Regex("^(?:открой|покажи|включи|выключи) (.+)$").matchEntire(phrase)?.groupValues?.get(1)
            ?: phrase.takeIf { it.startsWith("настройки") }
        if (settingsArgument != null) {
            if (settingsArgument in setOf("настройки home", "настройки хоум", "настройки умного дома", "настройки алисы")) return WatchCommand.OpenHomeSettings
            val page = when (settingsArgument.removePrefix("настройки ").removePrefix("настройку ")) {
                "настройки", "настройки часов", "настройки устройства", "часов", "устройства" -> WatchSettingsPage.GENERAL
                "wi-fi", "wifi", "вайфай", "вай-фай", "вай фай", "wi fi" -> WatchSettingsPage.WIFI
                "bluetooth", "блютуз", "блютус" -> WatchSettingsPage.BLUETOOTH
                "звук", "звука", "громкость", "громкости", "звук часов", "громкость часов" -> WatchSettingsPage.SOUND
                "экран", "экрана", "дисплей", "дисплея", "яркость экрана", "яркости экрана" -> WatchSettingsPage.DISPLAY
                "батарею", "батареи", "энергосбережение", "энергосбережения" -> WatchSettingsPage.BATTERY
                else -> null
            }
            if (page != null) return WatchCommand.Settings(page, phrase.startsWith("включи ") || phrase.startsWith("выключи "))
        }

        Regex("^(?:(?:поставь|установи|запусти|создай|открой) (?:мне )?)?таймер(?: (.*))?$").matchEntire(phrase)?.let {
            val duration = it.groupValues[1].removePrefix("на ").trim()
            if (duration.isBlank()) return WatchCommand.Timer(null)
            val seconds = durationSeconds(duration)
            return if (seconds != null) WatchCommand.Timer(seconds)
                else WatchCommand.Invalid("Назовите длительность таймера: например, пять минут или один час двадцать минут.")
        }
        Regex("^(?:(?:поставь|установи|заведи|создай|открой) (?:мне )?)?будильник(?: (.*))?$").matchEntire(phrase)?.let {
            val time = it.groupValues[1].removePrefix("на ").removePrefix("в ").trim()
            if (time.isBlank()) return WatchCommand.Alarm(null)
            val parsed = alarmTime(time)
            return if (parsed != null) WatchCommand.Alarm(parsed.first, parsed.second)
                else WatchCommand.Invalid("Скажите время будильника без даты: например, на семь тридцать или на 19:30.")
        }
        Regex("^(?:открой|запусти) (?:приложение |программу )?(.+)$").matchEntire(phrase)?.let {
            val query = it.groupValues[1].trim()
            if (query.startsWith("сценар")) return null
            return if (query in setOf("home", "хоум", "умный дом", "дом")) WatchCommand.OpenHome else WatchCommand.OpenApp(query)
        }
        return null
    }

    internal fun clean(text: String): String = text.lowercase(Locale.ROOT).replace('ё', 'е')
        .replace(Regex("[!?«»\";]|(?<!\\d),|,(?!\\d)"), " ").replace(Regex("\\s+"), " ")
        .trim().trimEnd('.', '!', '?', ',', ';', ' ')

    internal fun durationSeconds(text: String): Int? {
        if (text in setOf("полчаса", "пол часа")) return 1800
        val tokens = text.replace(',', '.').split(' ').filter(String::isNotBlank)
        val amount = mutableListOf<String>()
        var total = 0.0
        var units = 0
        for (token in tokens) {
            val multiplier = when {
                token.matches(Regex("час(?:а|ов)?")) -> 3600
                token.matches(Regex("минут(?:а|ы|у)?")) -> 60
                token.matches(Regex("секунд(?:а|ы|у)?")) -> 1
                else -> null
            }
            if (multiplier == null) {
                if (token != "и") amount += token
            } else {
                val n = number(amount) ?: return null
                if (n < 0) return null
                total += n * multiplier
                amount.clear(); units++
            }
        }
        if (units == 0 || amount.isNotEmpty() || !total.isFinite() || total !in 1.0..604800.0 || total != total.toInt().toDouble()) return null
        return total.toInt()
    }

    private fun alarmTime(text: String): Pair<Int, Int>? {
        val marker = Regex(" (утра|вечера|дня|ночи)$").find(text)?.groupValues?.get(1)
        val raw = (if (marker == null) text else text.removeSuffix(" $marker"))
            .replace(Regex(" (?:час(?:а|ов)?|минут(?:а|ы|у)?)\\b"), "").trim()
        val digit = Regex("^(\\d{1,2})(?:(?::| )([0-5]?\\d))?(?: (?:час|часа|часов))?$").matchEntire(raw)
        val times = if (digit != null) listOf(digit.groupValues[1].toInt() to (digit.groupValues[2].toIntOrNull() ?: 0)) else {
            val tokens = raw.split(' ').filter { it !in setOf("час", "часа", "часов") }
            val possibilities = mutableListOf<Pair<Int, Int>>()
            number(tokens)?.toInt()?.takeIf { it in 0..23 }?.let { possibilities += it to 0 }
            for (split in 1 until tokens.size) {
                val h = number(tokens.take(split)) ?: continue
                val m = number(tokens.drop(split)) ?: continue
                if (h == h.toInt().toDouble() && m == m.toInt().toDouble() && h in 0.0..23.0 && m in 0.0..59.0) possibilities += h.toInt() to m.toInt()
            }
            possibilities.distinct()
        }
        if (times.size != 1) return null
        val (h, m) = times.single()
        if (h !in 0..23 || m !in 0..59 || marker != null && h !in 1..12) return null
        val hour = when (marker) {
            "вечера", "дня" -> h % 12 + 12
            "утра", "ночи" -> h % 12
            else -> h
        }
        return hour to m
    }

    private fun number(tokens: List<String>): Double? {
        if (tokens.size == 1) {
            tokens.single().toDoubleOrNull()?.let { return it }
            if (tokens.single() in setOf("полтора", "полторы")) return 1.5
        }
        val small = mapOf("ноль" to 0, "один" to 1, "одна" to 1, "одну" to 1, "два" to 2, "две" to 2,
            "три" to 3, "четыре" to 4, "пять" to 5, "шесть" to 6, "семь" to 7, "восемь" to 8, "девять" to 9,
            "десять" to 10, "одиннадцать" to 11, "двенадцать" to 12, "тринадцать" to 13, "четырнадцать" to 14,
            "пятнадцать" to 15, "шестнадцать" to 16, "семнадцать" to 17, "восемнадцать" to 18, "девятнадцать" to 19)
        val tens = mapOf("двадцать" to 20, "тридцать" to 30, "сорок" to 40, "пятьдесят" to 50,
            "шестьдесят" to 60, "семьдесят" to 70, "восемьдесят" to 80, "девяносто" to 90)
        if (tokens.size == 1) return (small[tokens[0]] ?: tens[tokens[0]])?.toDouble()
        if (tokens.size == 2 && tokens[0] in tens && small[tokens[1]]?.let { it in 1..9 } == true) return (tens.getValue(tokens[0]) + small.getValue(tokens[1])).toDouble()
        return null
    }
}

internal data class WatchContact(val id: String, val name: String, val number: String, val label: String = "")
internal data class WatchApp(val id: String, val packageName: String, val className: String, val label: String, val aliases: Set<String> = emptySet())

/** Pure matching helpers keep ambiguous labels/names as choices rather than choosing an arbitrary first. */
internal object WatchMatching {
    fun contacts(query: String, contacts: List<WatchContact>): List<WatchContact> {
        val scored = contacts.map { it to score(query, it.name, inflection = true) }
        val max = scored.maxOfOrNull { it.second } ?: 0
        return scored.filter { it.second == max && max > 0 }.map { it.first }
            .distinctBy { it.id to phoneNumber(it.number) }.sortedWith(compareBy({ it.name }, { it.label }, { it.number }))
    }

    fun apps(query: String, apps: List<WatchApp>): List<WatchApp> {
        val scored = apps.map { app -> app to maxOf(score(query, app.label), app.aliases.maxOfOrNull { score(query, it) } ?: 0) }
        val max = scored.maxOfOrNull { it.second } ?: 0
        return scored.filter { it.second == max && max > 0 }.map { it.first }.distinctBy { it.id }.sortedBy { it.label }
    }

    fun phoneNumber(text: String): String? {
        val raw = text.trim()
        if (!raw.matches(Regex("\\+?[0-9() .-]+"))) return null
        val digits = raw.filter(Char::isDigit)
        if (digits.length !in 3..15) return null
        return (if (raw.startsWith('+')) "+" else "") + digits
    }

    private fun score(query: String, name: String, inflection: Boolean = false): Int {
        val q = WatchCommands.clean(query)
        val n = WatchCommands.clean(name)
        if (q.isBlank() || n.isBlank()) return 0
        if (q == n) return 100
        val requested = words(q).toSet()
        val candidate = words(n).toSet()
        val matches = requested.isNotEmpty() && requested.all { wanted ->
            candidate.any { actual -> wanted == actual || inflection && inflectedName(wanted, actual) }
        }
        return if (matches) 70 + requested.size else 0
    }
    private fun words(text: String) = Regex("[а-яa-z0-9]+").findAll(text).map { it.value }.toList()
    private fun inflectedName(query: String, name: String): Boolean {
        if (name.length < 3 || !name.all { it in 'а'..'я' }) return false
        // Generate cases from the actual phonebook name instead of stripping surname suffixes
        // (otherwise Петров could incorrectly match a request for Пётр).
        val variants = mutableSetOf<String>()
        fun ending(drop: Int, vararg suffixes: String) { suffixes.forEach { variants += name.dropLast(drop) + it } }
        when {
            name.endsWith("а") -> ending(1, "е", "у", "ы", "и", "ой", "ою")
            name.endsWith("я") -> ending(1, "е", "и", "ю", "ей", "ею")
            name.endsWith("й") -> ending(1, "я", "ю", "ем", "е")
            name.endsWith("ь") -> ending(1, "я", "ю", "ем", "е", "и", "ью")
            else -> ending(0, "а", "у", "ом", "е")
        }
        if (name.endsWith("ая")) ending(2, "ой", "ую", "ою")
        if (name.endsWith("ый") || name.endsWith("ий")) ending(2, "ого", "ому", "ым", "им", "ом", "ем")
        if (name == "лев") variants += setOf("льва", "льву", "львом", "льве")
        if (name == "павел") variants += setOf("павла", "павлу", "павлом", "павле")
        return query in variants
    }
}
