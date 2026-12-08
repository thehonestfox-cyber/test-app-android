package it.pez8

/** Nomi delle competizioni nel calendario sport.eventi di eventi.json. */
internal enum class UefaCup(val label: String) {
    CHAMPIONS("Champions League"), EUROPA("Europa League"), CONFERENCE("Conference League");

    fun includes(event: MandraCalendar.Event): Boolean {
        if (!event.sport.equals("Calcio", true)) return false
        val competition = event.sub.ifBlank { event.title.substringBefore(':', "") }
        return fromLabel(competition) == this
    }

    fun matchName(title: String): String {
        val prefix = title.substringBefore(':', "")
        return if (fromLabel(prefix) == this) title.substringAfter(':').trim() else title
    }

    companion object {
        fun fromLabel(value: String): UefaCup? {
            val label = value.trim().removePrefixIgnoreCase("UEFA ")
            if (label.equals("Europa Conference League", true)) return CONFERENCE
            return entries.firstOrNull { it.label.equals(label, true) }
        }

        private fun String.removePrefixIgnoreCase(prefix: String) =
            if (startsWith(prefix, ignoreCase = true)) substring(prefix.length).trim() else this
    }
}
