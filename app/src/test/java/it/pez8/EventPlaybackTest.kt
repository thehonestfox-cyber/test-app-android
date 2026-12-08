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

    @Test fun matchedUefaChannelStillPlaysAfterEstimatedFinish() {
        for (cup in UefaCup.entries) {
            val channel = match.copy(category = cup.label, rawName = "Sky Sport 255 FHD")
            for (now in listOf(99L, 150L, 200L, 200L + 13 * 60_000L)) {
                assertFalse(EventPlayback.opensDetails(channel, isLaLiga = false, now = now))
            }
            assertTrue(EventPlayback.opensDetails(channel.copy(url = ""), isLaLiga = false, now = 200L))
        }
    }

    @Test fun retainsDetailsForUnmatchedLaLigaAndFinishedMatches() {
        assertTrue(EventPlayback.opensDetails(match.copy(url = ""), isLaLiga = true, now = 150L))
        assertTrue(EventPlayback.opensDetails(match, isLaLiga = true, now = 200L))
        assertTrue(EventPlayback.opensDetails(match, isLaLiga = false, now = 200L))
        assertFalse(EventPlayback.opensDetails(match.copy(url = ""), isLaLiga = false, now = 99L))
    }
}
