package it.pez8

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VegetaPlaylistsTest {
    @Test fun readsLiveChannelsFromAllRegionsOfOneServer() {
        val m3u = """
            #EXTM3U
            #EXTINF:-1 group-title="IT | Italia",RAI 1
            https://example.test/rai.m3u8
            #EXTINF:-1 group-title="ES | España",ES: LaLiga HD
            https://example.test/liga.m3u8
            #EXTINF:-1 group-title="UK | Sports",UK: Sports
            https://example.test/sports.m3u8
            #EXTINF:-1 group-title="ES | España",ES: Película
            https://example.test/movie/film.mp4
        """.trimIndent()
        val channels = VegetaPlaylists.parseM3uStream(m3u.byteInputStream(), 100) { false }
        assertEquals(listOf("rai", "liga", "sports"), channels.map { it.url.substringAfterLast('/').substringBefore('.') })
    }

    @Test fun acceptsForeignXtreamLiveEntriesButNotVodOrAdultGroups() {
        assertTrue(VegetaPlaylists.eligibleLiveEntry("Movistar LaLiga", "España", streamType = "live"))
        assertTrue(VegetaPlaylists.eligibleLiveEntry("beIN Sports", "France", streamType = "live"))
        assertFalse(VegetaPlaylists.eligibleLiveEntry("Film", "España", streamType = "movie"))
        assertFalse(VegetaPlaylists.eligibleLiveEntry("Station", "Adult", streamType = "live"))
    }
}
