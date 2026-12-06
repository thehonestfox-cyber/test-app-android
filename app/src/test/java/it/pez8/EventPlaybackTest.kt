package it.pez8

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EventPlaybackTest {
    private val match = Channel("Atlético Madrid - Real Betis", "Atlético Madrid - Real Betis", "HD",
        "LaLiga", "https://example.test/match.m3u8", emptyList(), start = 100L, end = 200L)

    @Test fun opensPlayerForMatchedLaLigaChannelBeforeAndDuringTheMatch() {
        assertFalse(EventPlayback.opensDetails(match, isLaLiga = true, now = 99L))
        assertFalse(EventPlayback.opensDetails(match, isLaLiga = true, now = 100L))
    }

    @Test fun retainsDetailsForUnmatchedLaLigaAndFinishedMatches() {
        assertTrue(EventPlayback.opensDetails(match.copy(url = ""), isLaLiga = true, now = 150L))
        assertTrue(EventPlayback.opensDetails(match, isLaLiga = true, now = 200L))
        assertTrue(EventPlayback.opensDetails(match, isLaLiga = false, now = 200L))
        assertFalse(EventPlayback.opensDetails(match.copy(url = ""), isLaLiga = false, now = 99L))
    }
}
