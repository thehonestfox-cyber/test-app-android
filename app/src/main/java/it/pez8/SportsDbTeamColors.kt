package it.pez8

// I valori sono quelli visualizzati in Primary Colours su https://www.thesportsdb.com/team/<id>.
// I commenti riportano l’ID della scheda. L’importatore può rigenerare l’intero catalogo.
internal object SportsDbTeamColors {
    val entries: Map<String, List<Int>> = mapOf(
        "Inter" to listOf(0x010E80, 0x000000, 0xFFFFFF), // 133681
        "Inter Milan" to listOf(0x010E80, 0x000000, 0xFFFFFF), // 133681
        "Juventus" to listOf(0x000000, 0xFFFFFF, 0xFFC9E1), // 133676
        "Napoli" to listOf(0x12A0D7, 0x003C82, 0xFFFFFF), // 133670
        "Roma" to listOf(0x8E1F2F, 0xF0BC42, 0xCACACC), // 133682
        "Alavés" to listOf(0x0761AF, 0xFFFFFF, 0x009AD7), // 134221
        "Deportivo Alavés" to listOf(0x0761AF, 0xFFFFFF, 0x009AD7), // 134221
        "Athletic Bilbao" to listOf(0xEE2523, 0xFFFFFF, 0x000000), // 133727
        "Atlético Madrid" to listOf(0xCB3524, 0x272E61, 0xFFFFFF), // 133729
        "Barcellona" to listOf(0x004D98, 0xA50044), // 133739
        "Barcelona" to listOf(0x004D98, 0xA50044), // 133739
        "Celta Vigo" to listOf(0x8AC3EE, 0xE5254E), // 133937
        "Elche" to listOf(0x05642C, 0xFFFFFF, 0xE6C777), // 134384
        "Espanyol" to listOf(0x007FC8, 0xFFFFFF, 0xDF1116), // 133734
        "Getafe" to listOf(0x005999, 0xC43A2F, 0xFCED0B), // 133731
        "Levante" to listOf(0xC60B46), // 133732
        "Osasuna" to listOf(0x0A346F, 0xD91A21), // 133730
        "Rayo Vallecano" to listOf(0xE53027, 0xFFFFFF), // 133728
        "Real Betis" to listOf(0x0BB363, 0xFFFFFF), // 133722
        "Real Madrid" to listOf(0xFFFFFF, 0x00529F), // 133738
        "Real Sociedad" to listOf(0x0067B1, 0xFFFFFF), // 133724
        "Siviglia" to listOf(0xFFFFFF, 0xF43333, 0xC79100), // 133735
        "Sevilla" to listOf(0xFFFFFF, 0xF43333, 0xC79100), // 133735
        "Valencia" to listOf(0xFF671F, 0x000000), // 133725
        "Villarreal" to listOf(0x005187, 0xFFE667), // 133740
    )
}
