package it.pez8

// Colori letti da «Primary Colours» su https://www.thesportsdb.com/team/<id>.
// Gli ID corrispondono al catalogo pez8-images/index.json; i nomi alternativi condividono la stessa palette.
internal object SportsDbTeamColors {
    val entries: Map<String, List<Int>> = mapOf(
        // Serie A
        "Milan" to listOf(0xFB090B, 0x000000), // 133667
        "Atalanta" to listOf(0x1E71B8, 0x000000), // 134782
        "Bologna" to listOf(0xA21C26, 0x1A2F48), // 134781
        "Cagliari" to listOf(0x002350, 0xAD002A, 0xFFFFFF), // 134783
        "Como" to listOf(0x114169, 0xFFFFFF), // 134243
        "Fiorentina" to listOf(0x482E92, 0xFFFFFF, 0xA29160), // 133674
        "Frosinone" to listOf(0xFFDD00, 0x004393, 0x006AB3), // 133818
        "Genoa" to listOf(0xAD1919, 0x05232F, 0xFFD400), // 133675
        "Inter" to listOf(0x010E80, 0x000000, 0xFFFFFF), // 133681
        "Inter Milan" to listOf(0x010E80, 0x000000, 0xFFFFFF), // 133681
        "Juventus" to listOf(0x000000, 0xFFFFFF, 0xFFC9E1), // 133676
        "Lazio" to listOf(0x87D8F7, 0xFFFFFF), // 133668
        "Lecce" to listOf(0xFFF200, 0xED1B23), // 133678
        "Monza" to listOf(0xEC173A, 0xFFFFFF), // 134270
        "Napoli" to listOf(0x12A0D7, 0x003C82, 0xFFFFFF), // 133670
        "Parma" to listOf(0xFFFFFF, 0x1B4094, 0xFFD200), // 135728
        "Roma" to listOf(0x8E1F2F, 0xF0BC42, 0xCACACC), // 133682
        "Sassuolo" to listOf(0x00A752, 0x000000), // 133701
        "Torino" to listOf(0x8A1E03, 0xFFFFFF, 0xEEB111), // 133687
        "Udinese" to listOf(0xFFFFFF, 0x000000, 0x8B7D37), // 133679
        "Venezia" to listOf(0x101010, 0xFF6B00, 0x006937), // 134234
        // Serie B
        "Cremonese" to listOf(0x808285, 0xED1C24), // 134224
        "Empoli" to listOf(0x00579C, 0xFFFFFF), // 133695
        "Hellas Verona" to listOf(0xFFE74A, 0x005395), // 134784
        "Sampdoria" to listOf(0x1B5497, 0xC21718, 0x000000), // 133683
        // Serie C Girone B
        "Spezia" to listOf(0xFFFFFF, 0x99834A, 0x1F1A17), // 133879
        // Serie C Girone C
        "Salernitana" to listOf(0x681A12, 0xFFFFFF), // 133846
        // LaLiga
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
