# Riferimento grafico Echo Expressive per PEZ8

Riferimento: `Echo_4.1.2_Expressive.apk`, pacchetto `dev.brahmkshatriya.echo.expressive`, build 854. La copia analizzata corrisponde al file su Google Drive (SHA-256 `38b065299ea103a4dd01ae1709ff2c582e728a45ce81d9aeee676a1d765e16cd`). Sono state lette le risorse Android compilate, non eseguito il codice dell'APK. Il pacchetto non è incluso in PEZ8.

| Risorsa Echo | Misure applicate in PEZ8 |
| --- | --- |
| `fragment_home`, `item_main_header` | Padding 20dp orizzontale e 8dp verticale; margine inferiore intestazione 4dp; titolo centrato alto 48dp, fino a 22sp; azione con icona 32dp, padding 4dp e raggio 24dp. Lo spazio opposto bilancia il titolo senza duplicare comandi. |
| `dialog_settings`, `SideBarButton`, `EchoBottomSheetStyle` | Padding esterno 20dp orizzontale e 72dp in fondo; logo PEZ8 96dp, titolo 28sp, chiusura con stile Outlined Expressive e stroke 0dp; righe minime 64dp, icone laterali 24dp, pulsanti con spaziatura −4dp; apertura 512dp su telefono, lasciato l'adattamento TV di PEZ8. |
| `item_tab`, `item_tab_container` | Padding laterale 24dp, spaziatura e margini verticali 4dp, pulsanti checkable Material3Expressive. Sulle liste molto grandi PEZ8 conserva il proprio RecyclerView. |

La texture `grain_noise.png` viene dall'APK di riferimento. Restano di PEZ8 il marchio, la palette, le azioni e i contenuti; le icone del player a schermo intero non sono state sostituite. La scheda degli eventi terminati mantiene la copertina, il titolo che si compatta scorrendo e una sfumatura ricavata dalla copertina. La barra in alto contiene solo Indietro e Altro; sotto il titolo non ci sono pulsanti, descrizioni o punteggio.

## Rifinitura dal confronto su telefono

Il confronto tra le due immagini su telefono mantiene l'altezza di apertura della #312 e corregge il marchio visibile (58dp nella cornice da 96dp), l'allineamento della chiusura, gli inset orizzontali da 4dp e la larghezza delle azioni laterali. I campioni neutri della schermata Echo in modalità chiara guidano la palette del solo menu. La Home conserva soltanto l’ingranaggio a destra con il titolo al centro. Nel menu non ci sono scorciatoie flottanti: Playlist e Aspetto e stile restano nelle rispettive righe. Non vengono aggiunte estensioni o filtri fittizi.

## Scorrimento della copertina evento

Il filmato mostra il collasso e la riapertura durante il trascinamento verticale. Nel codice compilato di Echo, l’avanzamento `p = -offset / corsa` guida anche la dissolvenza: opacità copertina `1 - p`, separatore `p`, sfondo della barra `max(0, int(255 × p) − 191)` con sfumatura attiva (senza sfumatura non si sottrae 191). La barra usa lo snap in verticale ma non in orizzontale. PEZ8 applica le stesse regole senza aggiungere i contenuti musicali del video.

Nelle schermate di confronto, il centro di «Indietro» coincide (x≈109 px), mentre «Altro» in Echo è 12 px più all’interno (x≈972 px contro x≈984 px su immagini da 1080 px). Nelle build #332 e #334 i padding relativi non spostavano l’icona: PEZ8 non dichiara `supportsRtl` e Android dà precedenza al `paddingRight` ereditato dalla toolbar. Il dettaglio imposta quindi `paddingRight="4dp"` direttamente, senza cambiare i margini della toolbar o la spaziatura di «Indietro».

## Elenco delle sezioni Eventi

La schermata riprende il riferimento Echo Expressive: barra con Indietro e titolo, sfumatura grigio-blu e pannello arrotondato a 16dp dai lati. Le categorie hanno titoli da 20sp e caroselli con copertine orizzontali da 220 × 124dp separate da 8dp. Il bordo di ogni card include 4dp di spazio interno attorno alla copertina e ai testi, che non vengono ritagliati dagli angoli. Il titolo e il nome completo del canale restano sotto la copertina; l’orario e lo stato dell’evento sono in alto a sinistra sull’immagine. Non vengono inseriti controlli Cerca o Filtra. La schermata di dettaglio, la Home e il player restano separati.

Con il telecomando, le schede Eventi conservano il focus per la navigazione e usano solo il fondo grigio arrotondato di Echo, senza contorni. Tornando alla prima scheda di una riga si ripristina il margine iniziale; spostandosi verso l’alto il titolo della categoria viene riportato in vista insieme alla scheda.

## Evidenza del telecomando

Home, Completa, canali, Impostazioni e controlli condividono un riempimento grigio per il focus, senza anello giallo. Le schede Eventi conservano il loro fondo grigio Echo. I colori delle selezioni persistenti (ad esempio il filtro attivo) restano distinti dal focus; il giallo della sfumatura Home non cambia.

Nel filmato delle 12:55, l’animazione è il feedback alla pressione sulla scheda, non il cambio di schermata. Il layout `item_shelf_lists_media` di Echo usa `Selectable` → `ripple_item_container`: un ripple in primo piano con maschera arrotondata da 16dp e colori `#1F000000` (chiaro) e `#33FFFFFF` (scuro). PEZ8 usa la stessa onda nativa sulle schede Eventi e mantiene separato il fondo grigio del focus.

Nel filmato delle 13:50, le pressioni sulla riga «Tema» mostrano invece il ripple rettangolare delle preferenze. I layout `preference` e `preference_switch` usano come sfondo `?attr/selectableItemBackground`, che in Echo rimanda al ripple Android con maschera rettangolare. PEZ8 applica lo stesso feedback alle righe di impostazione, con il focus del telecomando ancora separato.
