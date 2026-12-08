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

    @Test fun cupLooksUpTheFixtureThenBroadcasterThenHomeInThePlaylist() {
        val named = stream("IT | UEFA Champions League: Napoli vs. Bruges FHD", "event")
        val tv = stream("IT: Sky Calcio 2 HD", "252")
        val home = stream("Napoli", "home")
        val index = ItalianEventChannels.Index(listOf(home, tv, named,
            stream("Napoli-Bruges Replay", "replay"), stream("Napoli-Bruges U19", "youth"),
            stream("Bruges-Napoli", "reversed")), compareBy { it.sourceRank })
        assertEquals(listOf(named, tv, home), index.cupCandidates("Napoli-Bruges", listOf("Sky", "Sky Sport 252")) { error(it) })
        assertEquals(listOf(named, home), index.cupCandidates("Napoli-Bruges", emptyList()) { error(it) })
        assertTrue(index.cupCandidates("Roma-PSG", listOf("Sky")) { error(it) }.isEmpty())
    }

    @Test fun cupRetainsNonSkyBroadcastersAndHyphenatedClubNames() {
        val prime = stream("Amazon Prime Video HD", "prime")
        val named = stream("Paris Saint-Germain vs Inter", "event")
        val index = ItalianEventChannels.Index(listOf(named, prime), compareBy { it.sourceRank })
        assertEquals(listOf(named, prime), index.cupCandidates("Paris Saint-Germain-Inter", listOf("Amazon Prime Video")) {
            if (it == "Amazon Prime Video") listOf(prime) else emptyList()
        })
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
