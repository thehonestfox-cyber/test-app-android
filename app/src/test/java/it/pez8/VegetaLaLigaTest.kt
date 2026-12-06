package it.pez8

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VegetaLaLigaTest {
    @Test fun recognizesOnlyTheItalianDaznGroup() {
        assertTrue(VegetaPlaylists.isItalianServerGroup("⭐ DAZN - LA LIGA", dedicatedItalyServer = true))
        assertTrue(VegetaPlaylists.isItalianServerGroup("🇮🇹 IT | ⭐ DAZN - LA LIGA", dedicatedItalyServer = false))
        assertFalse(VegetaPlaylists.isItalianServerGroup("⭐ DAZN - LA LIGA", dedicatedItalyServer = false))
        assertFalse(VegetaPlaylists.isItalianServerGroup("🇪🇸 DAZN - LA LIGA", dedicatedItalyServer = true))
        assertFalse(VegetaPlaylists.isItalianServerGroup("ES: DAZN - LA LIGA", dedicatedItalyServer = true))
        assertFalse(VegetaPlaylists.isItalianServerGroup("Movistar LaLiga", dedicatedItalyServer = true))
    }

    @Test fun italianTeamFeedsAreLoadedAndMatchedWithoutIncludingForeignOrVod() {
        val playlist = """
            #EXTM3U
            #EXTINF:-1 group-title="⭐ DAZN - LA LIGA",Atletico Madrid FHD
            https://example.test/atletico-fhd.m3u8
            #EXTINF:-1 group-title="⭐ DAZN - LA LIGA",Atletico Madrid HD
            https://example.test/atletico-hd.m3u8
            #EXTINF:-1 group-title="⭐ DAZN - LA LIGA",Betis SD
            https://example.test/betis.m3u8
            #EXTINF:-1 group-title="⭐ DAZN - LA LIGA",Deportivo FHD
            https://example.test/deportivo.m3u8
            #EXTINF:-1 group-title="⭐ DAZN - LA LIGA",ES: Real Madrid
            https://example.test/foreign.m3u8
            #EXTINF:-1 group-title="⭐ DAZN - LA LIGA",Atletico Madrid
            https://example.test/movie/archived.mp4
        """.trimIndent()
        val channels = VegetaPlaylists.parseM3uStream(playlist.byteInputStream(), dedicatedItaly = true) { false }
        assertEquals(4, channels.size)
        assertTrue(channels.all { it.category == Categorizer.DAZN_LALIGA })
        val index = LaLigaChannels.Index(channels)
        val (namedMatches, teamFeeds) = index.candidates("Atletico Madrid Atletico M.", "Betis Siviglia Betis S.")
        assertTrue(namedMatches.isEmpty())
        assertEquals(listOf("FHD", "HD"), teamFeeds.map { it.quality })
        assertEquals("https://example.test/deportivo.m3u8", index.candidates("Deportivo La Coruna Deportivo L.", "Osasuna").second.single().url)
        assertTrue(VegetaPlaylists.parseM3uStream(playlist.byteInputStream(), dedicatedItaly = false) { false }.isEmpty())
    }
}
