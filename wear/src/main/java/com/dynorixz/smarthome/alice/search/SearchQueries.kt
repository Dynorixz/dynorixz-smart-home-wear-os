package com.dynorixz.smarthome.alice.search

import java.util.Locale

/** User-entered search requests; this never interprets a search result as a command. */
internal object SearchQueries {
    const val MAX_QUERY_LENGTH = 240

    fun clean(value: String): String = value.replace(Regex("[\\p{Cntrl}\\s]+"), " ").trim()
        .replace(Regex("[.!?\\s]+$"), "").take(MAX_QUERY_LENGTH)

    /** null means a different intent, while an empty string asks the UI to request search terms. */
    fun explicit(utterance: String): String? {
        val text = clean(utterance).replace(Regex("^алиса[,!:.?\\s]+", RegexOption.IGNORE_CASE), "")
            .replace(Regex("^пожалуйста[,!:.?\\s]+", RegexOption.IGNORE_CASE), "")
        val match = Regex("^(?:найди|поищи|погугли|ищи|поиск|поискать)(?:[,!:]?\\s+|$)(.*)$", RegexOption.IGNORE_CASE)
            .matchEntire(text) ?: return null
        var query = match.groupValues[1]
        query = query.replace(Regex("^(?:(?:мне|пожалуйста)(?:[,\\s]+|$))+", RegexOption.IGNORE_CASE), "")
        query = query.replace(Regex("^(?:в\\s+(?:интернете|сети)|по\\s+интернету)(?:\\s+|$)", RegexOption.IGNORE_CASE), "")
        return clean(query)
    }

    internal fun cacheKey(value: String): String = clean(value).lowercase(Locale.ROOT)
}
