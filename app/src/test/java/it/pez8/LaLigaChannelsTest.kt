package it.pez8

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LaLigaChannelsTest {
    @Test fun eventSearchReadsForeignLiveEntriesWithoutChangingTheDefaultItalianList() {
        val text = """
            #EXTM3U
            #EXTINF:-1 group-title="IT | Italia",RAI 1 HD
            https://example.test/rai.m3u8
            #EXTINF:-1 group-title="ES | España",ES: Atlético de Madrid vs Betis FHD
            https://example.test/match.m3u8
            #EXTINF:-1 group-title="ES | España",ES: Partido archivado
            https://example.test/movie/file.mp4
        """.trimIndent()
        assertEquals(listOf("https://example.test/rai.m3u8"), M3U.parse(text).map { it.url })
        val international = M3U.parse(text, includeForeign = true)
        assertEquals(listOf("https://example.test/rai.m3u8", "https://example.test/match.m3u8"), international.map { it.url })
        val event = LaLigaChannels.Index(international).candidates("Atletico Madrid Atletico M.", "Betis Siviglia Betis S.")
        assertEquals(listOf("https://example.test/match.m3u8"), event.first.map { it.url })
        assertEquals("Atlético Madrid", LaLigaChannels.displayName("Atletico Madrid Atletico M."))
    }

    @Test fun neverGuessesAnUnrelatedBroadcasterOrAYouthMatch() {
        val index = LaLigaChannels.Index(listOf(
            channel("DAZN LaLiga"),
            channel("ES: Sevilla - Atletico Madrid"),
            channel("ES: Atlético Madrid - Real Betis U19"),
            channel("🇪🇸 ES: Atlético Madrid")
        ))
        val (matches, dedicated) = index.candidates("Atletico Madrid Atletico M.", "Betis Siviglia Betis S.")
        assertTrue(matches.isEmpty())
        assertEquals(listOf("🇪🇸 ES: Atlético Madrid"), dedicated.map { it.name })
    }

    private fun channel(name: String) = Channel(name, name, "", "Altro", "https://example.test/live.m3u8", emptyList())
}
