package it.pez8

import java.time.Instant
import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LaLigaCalendarTest {
    @Test fun calendarUrlUsesTheSeasonAcrossNewYear() {
        assertTrue(LaLigaCalendar.url(LocalDate.parse("2026-12-05")).endsWith("/2026-27/es.1.json"))
        assertTrue(LaLigaCalendar.url(LocalDate.parse("2027-05-01")).endsWith("/2026-27/es.1.json"))
        assertTrue(LaLigaCalendar.url(LocalDate.parse("2027-07-01")).endsWith("/2027-28/es.1.json"))
    }

    @Test fun parsesSpanishTimeAndDoesNotInventMissingKickoff() {
        val matches = LaLigaCalendar.parse(JSONObject("""
            {"matches":[
              {"round":"Matchday 15","date":"2026-12-06","time":"19:30","team1":"Real Madrid CF","team2":"Getafe CF"},
              {"round":"Matchday 15","date":"2026-12-06","team1":"FC Barcelona","team2":"Valencia CF"},
              {"round":"Matchday 15","date":"TBD","team1":"Sevilla FC","team2":"Málaga CF"}
            ]}
        """.trimIndent()))
        assertEquals(2, matches.size)
        val (dateOnly, timed) = matches
        assertEquals(15, timed.round)
        assertEquals(LaLigaCalendar.LEAGUE, timed.league)
        assertTrue(timed.kickoffKnown)
        assertEquals(ms("2026-12-06T18:30:00Z"), timed.start)
        assertFalse(dateOnly.kickoffKnown)
        assertEquals(ms("2026-12-05T23:00:00Z"), dateOnly.start)
        assertEquals(ms("2026-12-06T23:00:00Z"), dateOnly.endEstimate())
    }

    @Test fun dateOnlyMatchRemainsInTheCurrentRoundUntilTheEndOfTheSpanishDay() {
        val matches = LaLigaCalendar.parse(JSONObject("""
            {"matches":[
              {"round":"Matchday 15","date":"2026-12-06","team1":"FC Barcelona","team2":"Valencia CF"},
              {"round":"Matchday 16","date":"2026-12-13","team1":"FC Barcelona","team2":"Sevilla FC"}
            ]}
        """.trimIndent()))
        assertEquals(listOf(15), FixtureParsers.pickCurrent(matches, ms("2026-12-06T20:00:00Z")).map { it.round })
        assertEquals(listOf(16), FixtureParsers.pickCurrent(matches, ms("2026-12-07T00:00:00Z")).map { it.round })
    }

    @Test fun showsTheWholeCurrentMatchdayButNotTheFollowingOne() {
        val matches = LaLigaCalendar.parse(JSONObject("""
            {"matches":[
              {"round":"Matchday 15","date":"2026-12-04","time":"21:00","team1":"Sevilla FC","team2":"Málaga CF"},
              {"round":"Matchday 15","date":"2026-12-06","time":"16:15","team1":"FC Barcelona","team2":"Valencia CF"},
              {"round":"Matchday 15","date":"2026-12-07","team1":"Real Madrid CF","team2":"Getafe CF"},
              {"round":"Matchday 16","date":"2026-12-12","team1":"Celta Vigo","team2":"FC Barcelona"},
              {"round":"Matchday 16","date":"2026-12-13","team1":"Valencia CF","team2":"Sevilla FC"}
            ]}
        """.trimIndent()))
        val current = FixtureParsers.pickCurrent(matches, ms("2026-12-06T12:00:00Z"))
        assertEquals(listOf("Sevilla FC", "FC Barcelona", "Real Madrid CF"), current.map { it.home })
        val next = FixtureParsers.pickCurrent(matches, ms("2026-12-08T12:00:00Z"))
        assertEquals(listOf(16, 16), next.map { it.round })
    }

    private fun ms(value: String) = Instant.parse(value).toEpochMilli()
}
