package it.pez8

import java.time.Instant
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test

class FixtureParsersTest {
    @Test fun readsTheSharedCalendarAndKeepsTheCurrentMatchday() {
        val fixtures = FixtureParsers.fromJson("ES", JSONArray("""
            [
              {"r":15,"h":"Sevilla","a":"Malaga","s":${ms("2026-12-04T20:00:00Z")}},
              {"r":15,"h":"Osasuna","a":"Elche","s":${ms("2026-12-06T13:00:00Z")}},
              {"r":15,"h":"Athletic Bilbao","a":"Real Madrid","s":${ms("2026-12-06T15:15:00Z")}},
              {"r":16,"h":"Celta Vigo","a":"Barcellona","s":${ms("2026-12-12T18:00:00Z")}},
              {"r":16,"h":"Valencia","a":"Sevilla","s":${ms("2026-12-13T20:00:00Z")}},
              {"r":16,"h":"Betis","a":"Villarreal"},
              {"r":16,"h":"Getafe","a":"Alaves","s":0}
            ]
        """.trimIndent()))
        assertEquals(5, fixtures.size)
        assertEquals(ms("2026-12-06T13:00:00Z"), fixtures[1].start)
        val current = FixtureParsers.pickCurrent(fixtures, ms("2026-12-06T12:00:00Z"))
        assertEquals(listOf("Sevilla", "Osasuna", "Athletic Bilbao"), current.map { it.home })
        assertEquals(listOf(16, 16), FixtureParsers.pickCurrent(fixtures, ms("2026-12-08T12:00:00Z")).map { it.round })
    }

    private fun ms(value: String) = Instant.parse(value).toEpochMilli()
}
