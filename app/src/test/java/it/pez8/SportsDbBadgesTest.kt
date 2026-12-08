package it.pez8

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SportsDbBadgesTest {
    private val base = "https://raw.githubusercontent.com/fp-pez8/pez8-images/main/"
    private val laLigaBadge = "laliga/campionato.png"
    private val index = listOf(
        SportsDb.RepoTeam("Atlético Madrid", "laliga/squadre/atletico-madrid.png", laLigaBadge),
        SportsDb.RepoTeam("Betis", "laliga/squadre/real-betis.png", laLigaBadge),
        SportsDb.RepoTeam("Siviglia", "laliga/squadre/sevilla.png", laLigaBadge),
        SportsDb.RepoTeam("Roma", "serie-a/squadre/Roma.png", "serie-a/campionato.png"),
        SportsDb.RepoTeam("Inter", "serie-a/squadre/Inter_Milan.png", "serie-a/campionato.png")
    )

    @Test fun laLigaUsesTheRepoBadgeAndBothTeamImagesWithAliases() {
        val result = SportsDb.resolveBadges("Atletico Madrid Atletico M. - Real Betis", true, index)
        assertEquals(SportsDb.Info(
            base + "laliga/squadre/atletico-madrid.png",
            base + "laliga/squadre/real-betis.png",
            base + laLigaBadge
        ), result)
        assertEquals(base + "laliga/squadre/sevilla.png", SportsDb.resolveBadges("Sevilla - Betis", true, index)?.home)
    }

    @Test fun laLigaDoesNotUseItalianBadgesAndItalianEventsStillUseTheirIndex() {
        assertNull(SportsDb.resolveBadges("Roma - Inter", true, index))
        assertEquals("", SportsDb.resolveBadges("Roma - Betis", true, index)?.home)
        assertEquals(base + "serie-a/campionato.png", SportsDb.resolveBadges("Roma - Inter Milan", false, index)?.league)
    }
}
