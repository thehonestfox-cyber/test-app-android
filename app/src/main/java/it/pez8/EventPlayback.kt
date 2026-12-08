package it.pez8

internal object EventPlayback {
    fun endMs(channel: Channel): Long =
        if (channel.end > channel.start) channel.end else channel.start + 3 * 3_600_000L

    fun opensDetails(channel: Channel, isLaLiga: Boolean, now: Long = System.currentTimeMillis()): Boolean {
        // La durata UEFA è stimata: finché la card è visibile, apri la diretta del canale abbinato.
        if (channel.url.isNotBlank() && UefaCup.fromLabel(channel.category) != null) return false
        if (channel.start > 0L && now >= endMs(channel)) return true
        // Un canale può trasmettere il prepartita: il calcio d'inizio non blocca il player.
        return isLaLiga && channel.url.isBlank()
    }
}
