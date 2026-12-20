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

## Righe dei server a confronto con Discover Weekly

Il confronto del 03:33 riguarda **solo** le righe dei canali. Il layout di lettura di Echo è `item_shelf_media` (`0x7f0d0091`, `res/5U.xml`), non `item_playlist_track` (le righe di modifica/riordino). Nei due screenshot le immagini sono già da 64dp con un intervallo da 8dp tra una copertina e l’altra; il bordo intorno a ogni canale di PEZ8 è invece lo stroke predefinito della `MaterialCardView` e rimane visibile anche con sfondo trasparente.

PEZ8 azzera lo stroke soltanto nei server, sposta gli 8dp verticali dentro l'area premibile (4dp per lato) e applica il ripple arrotondato con focus grigio. Mantiene immagini da 64dp con angoli da 16dp e distanza di 8dp dal testo, con una base neutra per i loghi trasparenti. Il titolo numerato rimane da 16sp su due righe; qualità o «Diretta» sostituiscono la durata e l'artista a 14sp con opacità 66%. L'overflow si allinea 12dp più a destra rispetto alla #380 (bersaglio da 48dp, feedback da 40dp). La numerazione segue il risultato visibile senza contare le intestazioni. I gruppi, i controlli sopra la lista e le altre schermate mantengono il comportamento della #380.

Nel confronto delle 03:45–03:46, su immagini larghe 724 px, il logo (x≈48 px), il testo (x≈193 px) e i tre puntini (centro x≈651 px) sono già allineati. A essere rientrato è il riquadro di focus: da circa x=48 a x=700 in PEZ8, contro l’intera larghezza in Echo. Per riprodurre il risultato dei margini compensativi di `item_shelf_media`, la lista server non ha più padding orizzontale: gli inset 24dp/12dp sono interni alla riga, quindi focus, ripple e area premibile arrivano da bordo a bordo. Le intestazioni conservano il loro allineamento; le altre liste mantengono i propri margini.

## Feedback dell’ingranaggio in Home

Nell’APK `item_main_header` (`0x7f0d0078`, `res/WY.xml`) la card `accountsCont` ha raggio 24dp e padding 4dp. Nel caso Impostazioni, `Lho;->z` sceglie `ic_settings_outline_32dp` (`0x7f0802bd`), un inset statico sul vettore dell’ingranaggio. `Lho;->o` collega la card a `Ldb1;->onClick`, che apre direttamente il foglio `Lwm3;` senza rotazione, cambio di scala o attesa; il feedback è il ripple nativo di `MaterialCardView` (`m3_card_ripple_color`). PEZ8 conserva il ripple nativo solo in quel tasto, separato dal fondo grigio del focus da telecomando, senza modificare icona, dimensioni o apertura del menu.

## Colore tema personalizzato (base PEZ8 #421)

Riferimenti in [Echo nightly](https://github.com/itsmechinmoy/echo-nightly): `SettingsLookFragment`, `ColorListPreference`, `ColorPickerDialog` e `MainActivity.applyUiChanges`. La ruota Pikolo era già presente in PEZ8 #421. Aggiunta alla raccolta e applicazione del colore sono due azioni separate; sui dispositivi con Dynamic Colors, il campione è il colore di partenza della palette Material, non il colore letterale di ogni pulsante.

Verifica manuale in **Impostazioni → Aspetto e stile**:

1. Con il selettore attivo, aprire **+**, cambiare colore con la ruota o **Casuale**, poi annullare: la raccolta e il tema non devono cambiare.
2. Ripetere e premere **Aggiungi**: compare il campione, ma la spunta resta sul colore precedente. Toccare il nuovo campione: passa al primo posto con la spunta e il tema cambia.
3. Tenere premuto un campione non selezionato: viene rimosso, senza modificare la selezione. Riavviare l’app e verificare che la raccolta e la selezione siano conservate, anche aggiornando dalla #421.
4. Spegnere l’interruttore: **+** e campioni sono disabilitati. Sui dispositivi compatibili si torna ai colori di sistema; riaccendendolo si ritrova la selezione. Ripetere in tema chiaro e scuro, con e senza AMOLED.

### Confronto con la release Expressive 854

Riferimento preciso: [TheWinner02/echo-nightly, Echo 4.1.2 Expressive](https://github.com/TheWinner02/echo-nightly/releases/tag/v4.1.2.854_6267687%28854%29), sorgenti al commit `f210820680cd5e7bdcb383e3daab3fa2c06b71e0` ([licenza](https://github.com/TheWinner02/echo-nightly/blob/f210820680cd5e7bdcb383e3daab3fa2c06b71e0/LICENSE.md)). Nel layout compilato `fragment_generic_collapsable` il pannello usa `navBackground`: `colorSurfaceContainer` normalmente, `colorSurfaceContainerLowest` in AMOLED. I vettori `ic_add_20dp` e `ic_check_20dp` e il layout adattato `echo_accent_swatch` provengono da questa versione. La maschera `colorSurfaceContainer` al 60% riguarda solo la visualizzazione del campione attivo: non modifica il colore salvato né quello passato a Material. Il titolo di categoria e lo switch usano i ruoli del tema, non il bianco o il verde campionati dalla foto.

Per confrontare su dispositivo, usare la stessa modalità chiara/scura, lo stesso colore, lo stesso contrasto di sistema e gli stessi stati di AMOLED e barra sfumata. Selezionare un secondo campione: il primo deve tornare a colore pieno. Il numero dei campioni dipende dalla raccolta dell’utente e non viene forzato per riprodurre lo screenshot.

**Regressione #423 — spegnimento del colore personalizzato.** In modalità scura, con AMOLED spento, acquisire un riferimento con il colore personalizzato disattivato dopo un avvio a freddo. Attivarlo, selezionare un rosso saturo, poi disattivarlo senza uscire da «Aspetto e stile»: pannello, titoli e interruttori devono tornare subito alla palette del riferimento. Il rosso rimane solo tra i campioni disabilitati. Riattivare e verificare che sia ancora selezionato; ripetere anche con AMOLED attivo.

## Indicatore di riproduzione nelle righe canale

Come sulla copertina della playlist «q» in Libreria, il piccolo indicatore compare in basso a destra sul logo. Non è un misuratore del volume: le tre barre seguono un ciclo e sono visibili solo mentre Media3 segnala una riproduzione effettiva. La riga mantiene il fondo normale, distinto dal feedback temporaneo al tocco o al focus del telecomando.

Verifica su dispositivo: avviare Rai 1, passare a Rai 2, mettere in pausa e riprendere. Solo il logo del canale in riproduzione deve mostrare le barre; verificare anche dopo aver filtrato o fatto scorrere il canale fuori dallo schermo e di nuovo in vista. Con le animazioni di sistema disattivate, l'indicatore rimane statico.

La #426 simulava le barre su Canvas. Il riferimento usato ora è `item_shelf_media_cover` → `SmallNowPlayingButton` → `NowPlayingButton` della release 854, non l'overlay a tutta copertina della coda. `anim_now_playing.xml` è copiato senza modifiche dal [vettore del tag](https://github.com/TheWinner02/echo-nightly/blob/f210820680cd5e7bdcb383e3daab3fa2c06b71e0/app/src/main/res/drawable/anim_now_playing.xml). Il layout riprende lo stile compilato (pulsante Material IconButton da 32dp, padding 3dp, alpha 0.66, icona 18dp `textStart`, in basso a destra senza margini). L'indicatore non sottrae il focus alla riga PEZ8.

Nel confronto delle 13:39 entrambe le copertine misurano 192px (64dp). In Echo il disco arriva ai bordi destro e inferiore e occupa metà della larghezza della copertina (96px). Nella #427 la view era già da 32dp, ma la forma visibile era di circa 72px, rientrata di 12px per lato. Il badge azzera esplicitamente i quattro inset del fondo Material: si ingrandisce solo il disco, non il vettore da 18dp.

## Colori dei box «Genres» (Echo Expressive 854)

Il sorgente del tag e l'APK Expressive non hanno lo stesso layout. Nell'APK, `item_shelf_category` (`0x7f0d0089`) usa `colorSurfaceContainerHigh`. Nel binding compilato `du.a`, senza un colore fornito dalla categoria, questo è anche il riempimento finale. Il badge parte da `shape_library_category_icon_bg`, ma per le categorie ordinarie il binding assegna `colorPrimaryContainer` e `colorOnPrimaryContainer`; le immagini proprie non vengono tinte. Titolo `colorOnSurface`, sottotitolo e freccia `colorOnSurfaceVariant`, freccia al 72%. È la palette attiva a dare ai box il tono caldo o freddo, non una tinta estratta dalle copertine vicine.

In PEZ8 le sorgenti di Completa mantengono il badge di Echo. In Home ed Eventi il badge conserva la forma arrotondata: per impostazione predefinita usa i colori dello switch acceso (sfondo `pez_switch_track`, icona `pez_switch_thumb`). Con il tema personalizzato attivo e un accento scelto usa `colorPrimaryContainer` e `colorOnPrimaryContainer`. Disattivandolo ritorna giallo; le bandiere conservano i colori originali. Le sfumature delle pagine sono indipendenti.

## Coppe UEFA in Eventi

Champions League, Europa League e Conference League usano la guida già distribuita in `eventi.json` (`sport.eventi`): solo calcio e competizione corrispondente, nella finestra del calendario (dirette e prossimi sette giorni). Non serve una playlist per vedere le partite e i canali annunciati; la selezione automatica UEFA considera solo i canali Sky annunciati (prima i numerati) e Prime Video se in guida. TV8 e i generici feed squadra non sono candidati. Uno slot Prime Events numerato richiede lo stesso numero in guida o entrambe le squadre nel titolo della playlist. La card riporta il nome della fonte trovata; senza abbinamento resta visibile la guida, con l’indicazione che il flusso non è disponibile. La copertina generica è locale e non richiede stemmi o loghi TV.

Il generatore di `eventi.json` completa `sport.eventi[].tv` con la programmazione ufficiale su sport.sky.it: cerca le righe della guida della settimana con entrambe le squadre e uno o più canali espliciti. Conserva gli abbinamenti già letti per lo stesso incontro e calcio d’inizio se la guida non risponde. Un elenco di partite sotto «Diretta Gol» non costituisce un’assegnazione di canali individuali. Il client dalla build 433 riconosce già i numerati Sky presenti in `tv`.

### Pressione dei pulsanti nel menu ingranaggio della Home

Nel DEX della build 854, `h64.a` installa il listener `g64` sui pulsanti. PEZ8 riprende il ramo `Button`: al tocco scala l’intera vista su X e Y a `0.92` in 120 ms (`DecelerateInterpolator`); al rilascio o alla cancellazione torna a `1` in 250 ms (`OvershootInterpolator(1.8)`). L’icona GitHub puramente visiva è esclusa. Per verificarlo su telefono, tenere premuta «Aspetto e stile», poi trascinare per scorrere: la riga deve tornare alla dimensione iniziale senza aprire la pagina. Un tocco normale deve invece aprirla.

### Verifica continuità HLS dopo cambio nodo

Con le statistiche flusso attive, un cambio di nodo mostra se l'allineamento temporale è verificato, non verificabile o se la nuova finestra è arretrata. Se il cambio non è verificabile, PEZ8 non sostituisce la playlist attiva e riprova; può quindi fermarsi se il server non offre un aggancio temporale utilizzabile. La verifica non riconosce nodi diversi nascosti dietro lo stesso host e non garantisce l'assenza di salti nella sorgente. Non vengono mostrati URL o token aggiuntivi. Prova su dispositivo: provocare un cambio nodo durante una diretta, controllare indicazione e continuità, quindi provare anche un flusso senza riferimenti temporali e il cambio canale.

### Pulsanti gialli senza cambiare gli sfondi

Ripristinata la palette della build 441, incluse superfici, sfumature e colori dinamici; solo i pulsanti colorati del menu (icona GitHub e pulsanti laterali tono/accento) usano la pista gialla `pez_switch_track` e il testo/icona `pez_switch_thumb`. Le normali righe grigie, sfondi e colori personalizzati del tema restano invariati. I dati di eventi e gli script del branch corrente non sono ripristinati a versioni vecchie.

Verifica su dispositivo in chiaro e scuro: confrontare gli sfondi con #441, controllare contrasto di GitHub e pulsanti laterali, ripple, selezione accenti e navigazione nel menu.
