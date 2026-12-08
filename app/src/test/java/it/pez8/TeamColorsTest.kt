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
        assertEquals(listOf(0xF4A6B8, 0x1A1A1A), TeamColors.palette("Palermo"))
        assertEquals(0xFFC60B46.toInt(), TeamColors.background("Levante"))
        assertNull(TeamColors.alternative("Levante"))
    }

    @Test fun usesTheImportedColorsInPlaceOfTheOldPalette() {
        assertEquals(listOf(0x002350, 0xAD002A, 0xFFFFFF), TeamColors.palette("Cagliari"))
        assertEquals(listOf(0xFB090B, 0x000000), TeamColors.palette("AC Milan"))
        assertEquals(listOf(0x482E92, 0xFFFFFF, 0xA29160), TeamColors.palette("Fiorentina"))
        assertEquals(listOf(0xFFFFFF, 0x99834A, 0x1F1A17), TeamColors.palette("Spezia"))
    }
}
