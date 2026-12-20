package it.pez8

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ItalianEventChannelsTest {
    private val guide = listOf(
        // Abbreviazioni e refuso ripresi dai due blocchi (fixtures e sky) di eventi.json.
        SkyMatch("TREVISO-ARZIGNANO VALCHIAMPO", listOf("Sky Sport Mix", "Sky Sport 259")),
        SkyMatch("GROSSETO-ATALANTE U23", listOf("Sky Sport Max", "Sky Sport 252")),
        SkyMatch("LECCO-OSPITALETTO FRANCIACORTA", listOf("Sky Sport 254")),
        SkyMatch("VADO-GUIDONIA MONTECELIO", listOf("Sky Sport 255"))
    )
    private fun fixture(home: String, away: String) = Fixture("C", 17, home, away, 1L)
    private fun stream(name: String, path: String, rank: Int = 1) =
        Channel(name, name, "HD", "SKY", "https://example.test/$path.m3u8", emptyList(), sourceRank = rank)

    @Test fun matchesReportedFixturesAndPutsTheNumberedChannelFirst() {
        val cases = listOf(
            fixture("Treviso", "Arzignano V.") to listOf("Sky Sport 259", "Sky Sport Mix"),
            fixture("Grosseto", "Atalanta Under 23") to listOf("Sky Sport 252", "Sky Sport Max"),
            fixture("Lecco", "Ospitaletto F.") to listOf("Sky Sport 254"),
            fixture("Vado", "Guidonia M.") to listOf("Sky Sport 255")
        )
        val playlist = listOf(
            stream("Sky Sport Mix", "mix"), stream("IT: Sky-Calcio 9 FHD", "259"),
            stream("Sky Calcio 2 [1080p]", "252"), stream("SKYSPORT254 UHD", "254"),
            stream("🇮🇹 Sky 255 • HD", "255")
        )
        val index = ItalianEventChannels.Index(playlist, compareBy { it.sourceRank })
        for ((match, names) in cases) {
            assertEquals(names, ItalianEventChannels.guideNames(match, guide))
            assertEquals("https://example.test/${names.first().takeLast(3)}.m3u8", index.fromGuide(names).first().url)
        }
    }

    @Test fun doesNotInventSkyChannelsOrMatchAnotherTeam() {
        assertTrue(ItalianEventChannels.guideNames(fixture("Grosseto", "Atalanta"), guide).isEmpty())
        assertTrue(ItalianEventChannels.guideNames(fixture("Grosseto", "Atalanta Under 21"), guide).isEmpty())
        assertTrue(ItalianEventChannels.guideNames(fixture("Guidonia M.", "Vado"), guide).isEmpty())
        val index = ItalianEventChannels.Index(listOf(stream("Sky Sport 254", "254"), stream("Sky Sport Mix", "mix")), compareBy { it.sourceRank })
        assertTrue(index.fromGuide(ItalianEventChannels.guideNames(fixture("Vado", "Guidonia M."), guide)).isEmpty())
        assertNull(ItalianEventChannels.skyKey("Sky Sport 255 +1"))
        assertNull(ItalianEventChannels.skyKey("UK: Sky Sports 255"))
        assertNull(ItalianEventChannels.skyKey("Sky Sport 5"))
    }

    @Test fun acceptsNamedLiveFeedsButNotReplaysAndKeepsSourcePriority() {
        val match = fixture("Lecco", "Ospitaletto F.")
        val catalog = listOf(
            stream("Serie C: Lecco – Ospitaletto Franciacorta FHD", "named-secondary", 3),
            stream("🇮🇹 IT | Serie C: LECCO vs. OSPITALETTO F. HD", "named-first", 1),
            stream("Serie C: Lecco – Ospitaletto [Replay]", "replay"),
            stream("Serie C: Lecco – Ospitaletto Primavera", "youth"),
            stream("Serie C: Renate – Ospitaletto", "other"),
            stream("Lecco", "team")
        )
        val index = ItalianEventChannels.Index(catalog, compareBy { it.sourceRank })
        assertEquals(listOf(catalog[1], catalog[0]), index.event(match))
        assertEquals(listOf(catalog.last()), index.home(match))
    }

    @Test fun cupOnlyUsesScheduledSkyAndPrimeNotTv8OrUnbrandedFeeds() {
        val match = "Arsenal-Real Madrid"
        val sky = stream("Sky Sport Calcio", "sky")
        val numbered = stream("IT: Sky Calcio 2 FHD", "252")
        val prime = stream("Amazon Prime Video HD", "prime")
        val catalog = listOf(stream("TV8", "tv8"), stream(match, "event"), stream("Arsenal", "home"), prime, sky, numbered)
        val index = ItalianEventChannels.Index(catalog, compareBy { it.sourceRank })
        val guide = listOf("TV8", "Amazon Prime Video", "Sky Sport Calcio", "Sky Sport 252")
        assertEquals(listOf("Sky Sport 252", "Sky Sport Calcio", "Amazon Prime Video"), ItalianEventChannels.cupGuide(guide))
        assertEquals(listOf(numbered, sky, prime), index.cupCandidates(match, guide))
        assertTrue(index.cupCandidates(match, listOf("TV8", "Sky")).isEmpty())
    }

    @Test fun primeSlotsNeedFixtureOrExplicitGuideNumber() {
        val event = stream("IT | Amazon Prime Events [03]: Paris Saint-Germain vs Inter FHD", "event")
        val unknown = stream("Amazon Prime Events 01", "unknown")
        val other = stream("Prime Video Events 2: Inter vs Celtic", "other")
        val index = ItalianEventChannels.Index(listOf(unknown, other, event), compareBy { it.sourceRank })
        assertEquals(listOf(event), index.cupCandidates("Paris Saint-Germain-Inter", listOf("Amazon Prime Video")))
        assertEquals(listOf(unknown), index.cupCandidates("Lille-Napoli", listOf("Amazon Prime Events [1]")))
        assertTrue(index.cupCandidates("Milan-PSG", listOf("Prime Video")).isEmpty())
        assertTrue(index.cupCandidates("Inter-Celtic", listOf("Sky")).isEmpty())
    }

    @Test fun mixedManualPlaylistKeepsCompactItalianSkyAliases() {
        val playlist = """
            #EXTM3U
            #EXTINF:-1 group-title="Eventi",SKYSPORT254 UHD
            https://example.test/254.m3u8
            #EXTINF:-1 group-title="Eventi",Serie C: Lecco - Ospitaletto F.
            https://example.test/lecco.m3u8
            #EXTINF:-1 group-title="UK Sports",UK: Sky Sports Football
            https://example.test/uk.m3u8
        """.trimIndent()
        val channels = M3U.parse(playlist.reader().buffered())
        assertEquals(listOf("https://example.test/254.m3u8", "https://example.test/lecco.m3u8"), channels.map { it.url })
    }
}
