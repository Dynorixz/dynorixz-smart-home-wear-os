package com.dynorixz.smarthome.alice.search

import kotlin.test.*
import kotlinx.serialization.json.*
import org.junit.Test

class SearchQueriesTest {
    @Test fun explicitSearchRemovesOnlyCommandAndKeepsTheActualQuestion() {
        assertEquals("умные часы Samsung", SearchQueries.explicit("Алиса, найди в интернете умные часы Samsung"))
        assertEquals("что такое Wear OS", SearchQueries.explicit("Поищи что такое Wear OS"))
        assertEquals("погода Москва", SearchQueries.explicit("Пожалуйста, найди мне в сети погода Москва"))
        assertNull(SearchQueries.explicit("Включи люстру"))
        assertNull(SearchQueries.explicit("Позвони маме"))
        assertEquals("", SearchQueries.explicit("Найди в интернете"))
    }

    @Test fun queryIsBoundedAndWhitespaceNormalized() {
        assertEquals("a b c", SearchQueries.clean("a\nb\tc"))
        assertEquals(240, SearchQueries.clean("x".repeat(500)).length)
    }

    @Test fun russianUppercaseInstructionsAreCaseInsensitive() {
        assertEquals("умные часы Samsung", SearchQueries.explicit("АЛИСА, НАЙДИ В ИНТЕРНЕТЕ умные часы Samsung"))
        assertEquals("погода Москва", SearchQueries.explicit("ПОЖАЛУЙСТА, ПОИЩИ МНЕ В СЕТИ погода Москва"))
    }

    @Test fun terminalAsrPunctuationDoesNotTurnAnEmptySearchIntoSearchTerms() {
        assertEquals("", SearchQueries.explicit("Найди в интернете."))
        assertEquals("", SearchQueries.explicit("Алиса, поищи в сети?!"))
        assertEquals("", SearchQueries.explicit("Поищи!"))
        assertEquals("часы Samsung", SearchQueries.explicit("Найди часы Samsung?"))
    }

    @Test fun punctuationInsideActualQueryAndDotNetArePreserved() {
        assertEquals(".NET 9.0", SearchQueries.explicit("НАЙДИ В ИНТЕРНЕТЕ .NET 9.0."))
        assertEquals(".NET", SearchQueries.clean(".NET!"))
        assertEquals("developer.android.com", SearchQueries.clean("developer.android.com?"))
    }

    @Test fun aliceSearchSuggestionIsDataFromKnownSearchHostOnly() {
        fun directive(uri: String, name: String = "open_uri") = buildJsonObject {
            put("name", name); putJsonObject("payload") { put("uri", uri) }
        }
        val valid = directive("https://yandex.ru/search/touch/?text=%D1%87%D0%B0%D1%81%D1%8B+Samsung")
        assertEquals("часы Samsung", AliceSearchMetadata.query(buildJsonObject { putJsonArray("cards") { add(valid) } }))
        assertNull(AliceSearchMetadata.query(directive("https://yandex.ru.evil.example/search/?text=bad")))
        assertNull(AliceSearchMetadata.query(directive("http://yandex.ru/search/?text=bad")))
        assertNull(AliceSearchMetadata.query(directive("https://example.org/search/?text=bad")))
        assertNull(AliceSearchMetadata.query(directive("https://yandex.ru/search/?text=bad", "open_app")))
    }
}
