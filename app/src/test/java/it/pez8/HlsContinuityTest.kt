package it.pez8

import org.junit.Assert.*
import org.junit.Test

class HlsContinuityTest {
    @Test fun renewalRequiresIndexedSequenceNotSimilarFileName() {
        val original = "old/chunk3.ts"
        val seq = mapOf(original to 104L)
        val live = mapOf(3L to "new/unrelated3.ts", 104L to "new/chunk3.ts")
        assertEquals("new/chunk3.ts", HlsContinuity.replacement(original, seq, live))
        assertNull(HlsContinuity.replacement("other/chunk3.ts", seq, live))
        assertNull(HlsContinuity.replacement(original, seq, live - 104L))
    }

    @Test fun unverifiedEdgeSwitchDoesNotReplaceTheActiveTimeline() {
        assertTrue(HlsContinuity.canSwitchEdge(false, true, false))
        assertTrue(HlsContinuity.canSwitchEdge(true, false, false))
        assertTrue(HlsContinuity.canSwitchEdge(true, true, true))
        assertFalse(HlsContinuity.canSwitchEdge(true, true, false))
    }

    @Test fun transient509RetriesSameEdgeButPersistentFailureCanRenew() {
        val retry = HlsEdgeRetry()
        assertFalse(retry.deferRenewal(509, false))
        assertFalse(retry.deferRenewal(403, true))
        assertTrue(retry.deferRenewal(509, true))
        assertFalse(retry.deferRenewal(509, true))
        retry.playlistLoaded()
        assertTrue(retry.deferRenewal(509, true))
    }

    @Test fun alignOverlappingEdgesAndKeepTranslationOnLaterPolls() {
        val timeline = HlsEdgeTimeline()
        fun segment(t: Long) = HlsEdgeTimeline.Stamp(t, 3000)
        val old = listOf(segment(0), segment(3000), segment(6000))
        timeline.accept("A", timeline.mapping("A", 100, old), 100, old)
        val incoming = listOf(segment(3000), segment(6000), segment(9000))
        val map = timeline.mapping("B", 900, incoming)
        assertTrue(map.verified)
        assertEquals(101L, 900 + map.offset)
        timeline.accept("B", map, 101, incoming)
        assertEquals(map.offset, timeline.mapping("B", 901, listOf(null)).offset)
        assertFalse(timeline.mapping("C", 900, listOf(segment(60000))).verified)
        assertFalse(timeline.mapping("C", 900, listOf(segment(3000), segment(6500))).verified)
        assertFalse(timeline.mapping("C", 900, listOf(null)).verified)
    }

    @Test fun sparseClockStopsAtDiscontinuityAndInvalidDates() {
        val tags = listOf("#EXTINF:3.0,")
        val times = HlsEdgeTimeline.stamps(listOf(listOf("#EXT-X-PROGRAM-DATE-TIME:2026-12-08T21:00:00+01:00") + tags,
            tags, listOf("#EXT-X-DISCONTINUITY") + tags, listOf("#EXT-X-PROGRAM-DATE-TIME:bad") + tags))
        assertEquals(3000L, times[1]!!.start - times[0]!!.start)
        assertNull(times[2]); assertNull(times[3])
    }

    @Test fun separateRenditionsMustNotShareOneSequenceIndex() {
        assertTrue(HlsContinuity.isMultivariant("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=3000000\nfhd.m3u8"))
        assertFalse(HlsContinuity.isMultivariant("#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:104\n#EXTINF:3,\nchunk3.ts"))
    }
}
