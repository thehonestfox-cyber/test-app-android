package it.pez8

internal object HlsContinuity {
    // Audio, video e varianti di qualità hanno sequenze indipendenti: le gestisce Media3.
    fun isMultivariant(text: String) = text.lineSequence().any {
        it.trimStart().startsWith("#EXT-X-STREAM-INF:", ignoreCase = true)
    }

    // Il nome (es. chunk3.ts) può essere ciclico e il suo suffisso non è il MEDIA-SEQUENCE.
    fun replacement(url: String, sequences: Map<String, Long>, segments: Map<Long, String>): String? =
        sequences[url]?.let { segments[it] }?.takeUnless { it == url }
}
