package it.pez8

internal object HlsContinuity {
    // Non confrontare sequenze di nodi diversi senza una corrispondenza temporale verificata.
    fun canSwitchEdge(hasPreviousPlaylist: Boolean, switched: Boolean, verified: Boolean): Boolean =
        !hasPreviousPlaylist || !switched || verified

    // Audio, video e varianti di qualità hanno sequenze indipendenti: le gestisce Media3.
    fun isMultivariant(text: String) = text.lineSequence().any {
        it.trimStart().startsWith("#EXT-X-STREAM-INF:", ignoreCase = true)
    }

    // Il nome (es. chunk3.ts) può essere ciclico e il suo suffisso non è il MEDIA-SEQUENCE.
    fun replacement(url: String, sequences: Map<String, Long>, segments: Map<Long, String>): String? =
        sequences[url]?.let { segments[it] }?.takeUnless { it == url }
}

/** Un solo retry Media3 sul nodo corrente per serie di 509 consecutivi al refresh della playlist. */
internal class HlsEdgeRetry {
    private var retried = false

    @Synchronized fun deferRenewal(status: Int, onCurrentEdge: Boolean): Boolean {
        if (status != 509 || !onCurrentEdge || retried) return false
        retried = true
        return true
    }

    @Synchronized fun playlistLoaded() { retried = false }
}

/** Traduce i contatori locali dei nodi nella sequenza già vista dal player, solo con un aggancio temporale verificato. */
internal class HlsEdgeTimeline {
    data class Stamp(val start: Long, val duration: Long)
    data class Mapping(val offset: Long, val verified: Boolean, val switched: Boolean)
    private var edge = ""
    private var current = Mapping(0, false, false)
    private var previous = emptyMap<Long, Stamp>()

    fun mapping(node: String, first: Long, stamps: List<Stamp?>): Mapping {
        if (edge == node) return current.copy(switched = false)
        val fallback = Mapping(0, false, edge.isNotEmpty())
        if (previous.isEmpty()) return fallback
        var offset: Long? = null
        for ((i, stamp) in stamps.withIndex()) {
            if (stamp == null) continue
            val matches = previous.filterValues { sameSegment(it, stamp) }
            if (matches.size > 1) return fallback
            val seq = matches.keys.singleOrNull() ?: continue
            val found = seq - (first + i)
            if (offset != null && offset != found) return fallback
            offset = found
        }
        val delta = offset ?: return fallback
        val mappedFirst = first + delta
        if (mappedFirst < 0 || stamps.withIndex().any { (i, stamp) ->
                val known = previous[mappedFirst + i]
                known != null && (stamp == null || !sameSegment(known, stamp))
            }) return fallback
        return Mapping(delta, true, true)
    }

    private fun sameSegment(a: Stamp, b: Stamp) =
        kotlin.math.abs(a.start - b.start) <= 50 && kotlin.math.abs(a.duration - b.duration) <= 50

    fun accept(node: String, mapping: Mapping, mappedFirst: Long, stamps: List<Stamp?>) {
        edge = node
        current = mapping
        previous = stamps.mapIndexedNotNull { i, stamp -> stamp?.let { mappedFirst + i to it } }.toMap()
    }

    companion object {
        // PDT può essere presente solo sul primo segmento. Non propagarlo oltre una discontinuità.
        fun stamps(metadata: List<List<String>>): List<Stamp?> {
            var next: Long? = null
            return metadata.map { tags ->
                var duration: Long? = null
                for (line in tags) {
                    val tag = line.trim()
                    when {
                        tag == "#EXT-X-DISCONTINUITY" -> next = null
                        tag.startsWith("#EXT-X-PROGRAM-DATE-TIME:") -> next = runCatching {
                            java.time.OffsetDateTime.parse(tag.substringAfter(':').trim()).toInstant().toEpochMilli()
                        }.getOrNull()
                        tag.startsWith("#EXTINF:") -> duration = tag.substringAfter(':').substringBefore(',')
                            .trim().toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 && it < 86400 }
                            ?.let { Math.round(it * 1000) }?.takeIf { it > 0 }
                    }
                }
                val stamp = next?.let { start -> duration?.let { d -> Stamp(start, d) } }
                next = stamp?.let { it.start + it.duration }
                stamp
            }
        }
    }
}
