package it.pez8

import org.junit.Assert.*
import org.junit.Test

class UefaCupTest {
    private fun event(sport: String, competition: String, title: String) =
        MandraCalendar.Event(title, sport, competition, 1L, 150, listOf("TV8"))

    @Test fun separatesFootballCupsAndKeepsTeamNames() {
        for (cup in UefaCup.entries) {
            val match = event("Calcio", "UEFA ${cup.label}", "UEFA ${cup.label}: Paris Saint-Germain-Inter")
            assertEquals(listOf(cup), UefaCup.entries.filter { it.includes(match) })
            assertEquals("Paris Saint-Germain-Inter", cup.matchName(match.title))
            assertTrue(cup.includes(match.copy(sub = "")))
        }
        assertFalse(UefaCup.CHAMPIONS.includes(event("Volley", "CEV Champions League", "Perugia-Trento")))
        assertFalse(UefaCup.CHAMPIONS.includes(event("Calcio", "UEFA Women's Champions League", "Roma-PSG")))
        assertEquals(UefaCup.CONFERENCE, UefaCup.fromLabel("UEFA Europa Conference League"))
    }
}
