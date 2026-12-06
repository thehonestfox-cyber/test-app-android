package it.pez8

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TeamColorsTest {
    @Test fun usesTheSportsDbColorsForInterAndItsAliases() {
        val palette = listOf(0x010E80, 0x000000, 0xFFFFFF)
        assertEquals(palette, TeamColors.palette("Inter"))
        assertEquals(palette, TeamColors.palette("Inter Milan"))
        assertEquals(palette, TeamColors.palette("Internazionale"))
        assertEquals(0xFF010E80.toInt(), TeamColors.background("Inter"))
        assertEquals(0xFF000000.toInt(), TeamColors.alternative("Inter"))
    }

    @Test fun recognizesLaLigaAliasesAndDoesNotInventColors() {
        assertNotNull(TeamColors.palette("Atlético Madrid"))
        assertEquals(TeamColors.palette("Atlético Madrid"), TeamColors.palette("Atletico Madrid Atletico M."))
        assertNull(TeamColors.background("Squadra sconosciuta"))
        assertNull(TeamColors.background("Atlético Madrid U21"))
    }

    @Test fun keepsTheLocalFallbackAndDoesNotInventASecondColor() {
        assertEquals(listOf(0x5B2C83, 0xFFFFFF), TeamColors.palette("Fiorentina"))
        assertEquals(0xFFC60B46.toInt(), TeamColors.background("Levante"))
        assertNull(TeamColors.alternative("Levante"))
    }
}
