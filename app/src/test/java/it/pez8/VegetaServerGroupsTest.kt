package it.pez8

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VegetaServerGroupsTest {
    @Test fun completeKeepsOriginalM3uGroupsAndDoesNotMergeSameChannelAcrossGroups() {
        val playlist = """
            #EXTM3U
            #EXTINF:-1 group-title="🇪🇸 | ES: Deportes",Sky Sport Uno HD
            https://example.test/es.m3u8
            #EXTINF:-1 group-title="🇮🇹 | IT: Sport",Sky Sport Uno HD
            https://example.test/it.m3u8
            #EXTINF:-1,BBC One
            #EXTGRP:UK | General
            https://example.test/uk.m3u8
            #EXTINF:-1,Canale senza gruppo
            https://example.test/other.m3u8
            #EXTINF:-1 group-title="🇪🇸 | ES: Deportes",Archivio
            https://example.test/movie/archivio.mp4
        """.trimIndent()
        val complete = VegetaPlaylists.parseM3uStream(playlist.byteInputStream(), false, providerGroups = true) { false }
        assertEquals(listOf("🇪🇸 | ES: Deportes", "🇮🇹 | IT: Sport", "UK | General", Categorizer.ALTRI), complete.map { it.category })
        assertEquals(complete[0].name, complete[1].name)
        assertEquals(listOf("https://example.test/es.m3u8", "https://example.test/it.m3u8"), complete.take(2).map { it.url })

        val forEvents = VegetaPlaylists.parseM3uStream(playlist.byteInputStream(), false) { false }
        assertEquals(listOf("https://example.test/it.m3u8"), forEvents.map { it.url })
    }

    @Test fun eventScanSelectsOnlyItalianServersButDirectoryRetainsAll() {
        val directory = VegetaPlaylists.parseServersText("""
            https://es.example.test/get.php 🇪🇸
            https://it.example.test/get.php 🇮🇹
            https://global.example.test/get.php
            https://multi.example.test/get.php 🇬🇧 🇮🇹
        """.trimIndent())
        assertEquals(listOf(1, 2, 3, 4), directory.map { it.index })
        assertEquals(listOf(2, 4), VegetaPlaylists.selectItalianServers(directory).map { it.index })
        assertTrue(VegetaPlaylists.selectItalianServers(listOf(directory[0], directory[2])).isEmpty())
    }

    @Test fun providerGroupOrderKeepsExactXtreamLabelsAndAddsUnlistedGroupsLast() {
        val groups = listOf("★ España Deportes", "IT | Canali TV", "DE | Allgemein")
        val channels = groups.mapIndexed { i, group ->
            VegetaPlaylists.buildProviderChannel("Canale $i", group, "", "https://example.test/$i.m3u8")!!
        }
        val ordered = VegetaPlaylists.inProviderOrder(channels, listOf(groups[1], groups[0], groups[1]))
        assertEquals(listOf(groups[1], groups[0], groups[2]), ordered.map { it.category })
    }
}
