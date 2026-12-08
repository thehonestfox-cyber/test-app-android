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

    @Test fun separateRenditionsMustNotShareOneSequenceIndex() {
        assertTrue(HlsContinuity.isMultivariant("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=3000000\nfhd.m3u8"))
        assertFalse(HlsContinuity.isMultivariant("#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:104\n#EXTINF:3,\nchunk3.ts"))
    }
}
