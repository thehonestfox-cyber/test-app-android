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

### Pagine delle Impostazioni

Riferimenti analizzati: filmato Drive `Screen_Recording_20261206_135010_Echo Expressive.mp4` e `Echo_4.1.2_Expressive.apk` scaricato da Drive (SHA-256 `38b065299ea103a4dd01ae1709ff2c582e728a45ce81d9aeee676a1d765e16cd`).

- `fragment_generic_collapsable`, `TopCollapsingBar`, `EchoCollapsingBar`, `Toolbar`: barra Material con titolo che interpola verso la toolbar fissata e icona 48dp. Margini del pannello 16dp orizzontali / 12dp verticali, raggio 16dp. `scroll|exitUntilCollapsed|snap` in verticale, senza `snap` in orizzontale.
- DEX: `Lxm3;` («Aspetto e stile») eredita `Lbk;`, che carica quel layout e registra `La64;`. `La64;` ricava `p = -offset / totalScrollRange`; `Lak;` applica `1 − p` all'icona e `p` al separatore. Echo applica anche uno sfondo con `max(0, floor(255*p) + offset)` (offset −191 con sfumatura); PEZ8 mantiene invece la barra Impostazioni trasparente: l’AppBarLayout non ha un drawable di sfondo e il suo `liftOnScrollColor` è trasparente, così lo stato compatto non può riprendere il colore ereditato da Material 3. `Lxm3$a;` costruisce le categorie e le preferenze.
- `preference`, `preference_common`, `preference_switch`, `preference_color_list` e `item_color_card`: riga 24dp/20dp, titolo 18sp, testo secondario attenuato, `MaterialSwitch` e campioni da 48dp. La riga usa `selectableItemBackground` (ripple rettangolare confinato); il telecomando ha un riempimento grigio stabile, senza il ripple.
- Il layout delle pagine riusa lo stesso pannello e le stesse righe in PEZ8. Le opzioni restano quelle supportate; i due interruttori della sezione Animazione agiscono su apertura e ritorno delle sole Impostazioni. Le opzioni specifiche del player musicale di Echo non sono replicate. Il menu inferiore non usa questo layout e mantiene il fix della #349.

Controlli su dispositivo: aprire «Aspetto e stile», far scorrere fino alle ultime opzioni e tornare in cima; verificare tasto Indietro, titolo compatto e dissolvenza dell'icona. Tenere premuto «Tema» e trascinare via per vedere l'onda senza aprire il dialogo. Navigare con D-pad fino all'ultima riga e risalire; il grigio non deve uscire dal pannello. Cambiare tema/colore e verificare che la posizione non salti.

### Dimensioni di Indietro e Altro

Nell’APK di riferimento `ic_back` e `ic_more_horiz` hanno la stessa dimensione intrinseca, 24 × 24dp. `Toolbar` usa il pulsante di navigazione del tema Material/AppCompat, largo almeno 56dp e centrato; in altezza lo vincola come gli altri comandi della barra. `more_menu` usa un'azione AppCompat: `EchoActionButton` aggiunge 4dp di padding start/end al pulsante Material da almeno 48 × 48dp. PEZ8 rende esplicite le misure nei suoi stili, usa lo stesso vettore Indietro in ogni toolbar e applica 48 × 48dp anche al menu delle categorie. Nei pulsanti con etichetta si allinea l'icona senza stringere la riga o il testo.

I due screenshot delle 14:56/14:57 confrontano il cerchio di feedback, non le dimensioni dell’icona o la sua area premibile. Nell’APK Echo `m3_default_control_background` (Indietro) e `m3_action_bar_item_background` (Altro) definiscono entrambi `android:radius="20dp"`. In PEZ8 il ripple al tocco e il riempimento grigio del telecomando sono quindi confinati a un cerchio centrato di 40dp, senza cambiare le misure del pulsante o la posizione dell’icona.

## Cambio categoria nelle sezioni

Nel video della Libreria, la barra resta fissa: il pulsante selezionato cambia forma, le righe rimosse/inserite sfumano e le righe comuni scorrono verso la nuova posizione. Nell’APK, `item_tab` usa `Widget.Material3Expressive.Button` in `item_tab_container` (`MaterialButtonGroup`), e `fragment_library` usa il `RecyclerView` con l’animatore predefinito (`120 ms` per aggiunte/rimozioni, `250 ms` per spostamenti). PEZ8 conserva il gruppo e aggiorna lo stato selezionato una sola volta per tocco; la lista canali usa notifiche per intervalli solo quando si cambia categoria, lasciando ferme la barra e la ricerca. La lista lunga di categorie rimane riciclata.

L’`item_tab` di Echo eredita `m3_button_ripple_color_selector` da `Widget.Material3.Button`: il ripple è mascherato dalla sagoma Material, anche nel passaggio fra pillola e rettangolo arrotondato. In PEZ8 il tocco usa la stessa maschera nativa (anche nelle categorie riciclate), senza un livello grigio ad angoli fissi. Il focus del telecomando resta grigio e segue la sagoma selezionata o non selezionata.

## Eventi per paese

La scheda Eventi apre un selettore a pagina intera come Completa: un riquadro per riga, palette grigia delle Impostazioni e sfondo giallo della Home anche dietro la barra di sistema. Italia riusa la sezione condivisa e le categorie Serie A/B/C; Spagna usa la stessa galleria con LaLiga. Il tasto Indietro torna dalla galleria al selettore, poi alla Home.

LaLiga usa `fixtures.ES` nello stesso `eventi.json` di Serie A/B/C: il job `Aggiorna eventi` legge [il calendario Liga di Sky Sport](https://sport.sky.it/calcio/liga/calendario-risultati) e pubblica le partite con un orario effettivo. PEZ8 non contatta il sito del calendario; conserva la cache del feed, ignorando le vecchie date senza orario salvate da OpenFootball. Gli eventuali flussi dipendono dai canali già disponibili nell’app. Le immagini non cambiano.

Aprendo Spagna il calendario e le playlist si caricano in parallelo. LaLiga mostra tutta la giornata corrente (anche le partite concluse della stessa giornata), come le Serie A/B/C, e passa alla successiva quando la giornata finisce. L’abbinamento facoltativo a un canale arriva senza bloccare il calendario.

La ricerca dei canali di LaLiga legge anche i canali live esteri delle M3U configurate dall'utente. Riusa il file originale salvato in cache, ma non cambia la vista italiana di Completa né l'ambito delle fonti automatiche. Cerca prima un canale che riporti entrambe le squadre, poi il nome esatto della squadra di casa; i nomi duplicati di Sky vengono normalizzati. Non assegna un'emittente generica senza informazioni sul palinsesto.

Il filtro italiano di Vegeta TV resta attivo. Su server dedicati all’Italia viene riconosciuto anche il gruppo `⭐ DAZN - LA LIGA`, osservato sul Server 15. In Completa ha una categoria propria; in Eventi → Spagna un flusso con il nome della partita resta prioritario, altrimenti per la squadra di casa sono preferiti i canali di quel gruppo. La presenza del canale non garantisce che stia trasmettendo prima del calcio d’inizio.

La bandiera spagnola con stemma in Eventi deriva dal [file SVG di country-flags](https://github.com/hampusborgos/country-flags/blob/82f0f0233e949ec4268d36d5f73720917082e26c/svg/es.svg) (da Wikimedia Commons, pubblico dominio), rasterizzato in PNG a 192 × 128. La sfumatura conserva le fasce senza stemma.

## Playlist musicale → canali del server (Completa)

Verificato nuovamente il file APK di Drive con lo SHA-256 riportato sopra. Sono stati decodificati `resources.arsc`, gli XML binari e i riferimenti ai layout nelle istruzioni DEX con Androguard, senza installare né eseguire Echo. Lo screenshot «Discover Weekly» mostra la playlist in stato **compatto**, non una schermata priva di copertina.

| Evidenza nell’APK | Adattamento ai canali TV |
| --- | --- |
| `fragment_media` `0x7f0d0056` (`res/GH.xml`, DEX `Ld42;`): `CoordinatorLayout`, `AppBarLayout`, toolbar fissata, copertina quadrata con margini laterali 24dp, limite 384dp, raggio 24dp, elevazione 4dp. `EchoCollapsingBar` applica `scroll\|exitUntilCollapsed\|snap` in verticale e non usa `snap` in orizzontale. | La pagina del server parte compatta come nello screenshot. La copertina TV può essere espansa scorrendo in cima o da «Altro»; il catalogo non fornisce un'immagine del server. Titolo, copertina e separatore seguono l’offset della barra. In orizzontale la copertina è limitata a 144dp per lasciare spazio al contenuto. |
| `fragment_media_details` `0x7f0d0057` (`res/g3.xml`), caricato da `MediaDetailsFragment`: `RecyclerView` con 20dp ai lati e 8dp sopra. `item_media_header` `0x7f0d0079` (`res/nz.xml`, `Ll42;`): descrizione sotto il gruppo di azioni. | Metadati reali (tipo, numero di canali e bandiere del server) e comandi scorrono nello stesso elenco delle righe. Le funzioni musicali/Spotify non vengono emulate. |
| `item_feed_buttons` `0x7f0d0070` (`res/Vb.xml`, `Lgo;`): forma `art_twelve_sided_cookie` per Shuffle, pulsante Expressive con icona Play da 24dp e padding 16/24dp, spazio flessibile, Cerca tonale e filtro con contorno. Ricerca da 48dp, angoli da 24dp e pulsante di chiusura. | «Casuale» sceglie una diretta tra i canali mostrati senza riordinare il catalogo; «Riproduci» avvia la prima. Il comando a destra filtra per gruppi nativi, senza cambiare l’ordine del provider. La palette dei due pulsanti principali riprende il riferimento, con una variante chiara. |
| `item_shelf_media` `0x7f0d0091` (`res/5U.xml`, `Ld52;`/`Lqe2;`): copertina da 64dp (`collapsed_cover_size`), 8dp fra immagine e testo, titolo da 16sp su due righe, testo secondario ad alfa 0,66, Altro a fine riga, ripple `Selectable` con maschera `itemCorner` da 16dp. `item_playlist_track` `0x7f0d0082` è invece la riga con rimuovi/riordina, non quella da riprodurre qui. | Numerazione della lista visibile, logo del canale con raggio 16dp, nome, qualità o «Diretta» e Altro con area premibile 48dp e feedback 40dp. Il logo è contenuto (non ritagliato) per rispettare i rapporti dei marchi; il filtro e il D-pad non dipendono dall’immagine. |

La riproduzione usa il player TV esistente, anche a schermo intero. Le playlist manuali, la pagina principale Completa e la selezione dei server italiani di Eventi non usano questo layout.
