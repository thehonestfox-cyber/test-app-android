# Riferimento grafico Echo Expressive per PEZ8

Riferimento: `Echo_4.1.2_Expressive.apk`, pacchetto `dev.brahmkshatriya.echo.expressive`, build 854. La copia analizzata corrisponde al file su Google Drive (SHA-256 `38b065299ea103a4dd01ae1709ff2c582e728a45ce81d9aeee676a1d765e16cd`). Sono state lette le risorse Android compilate, non eseguito il codice dell'APK. Il pacchetto non è incluso in PEZ8.

| Risorsa Echo | Misure applicate in PEZ8 |
| --- | --- |
| `fragment_home`, `item_main_header` | Padding 20dp orizzontale e 8dp verticale; margine inferiore intestazione 4dp; titolo centrato alto 48dp, fino a 22sp; azione con icona 32dp, padding 4dp e raggio 24dp. Lo spazio opposto bilancia il titolo senza duplicare comandi. |
| `dialog_settings`, `SideBarButton`, `EchoBottomSheetStyle` | Padding esterno 20dp orizzontale e 72dp in fondo; logo PEZ8 96dp, titolo 28sp, chiusura con stile Outlined Expressive e stroke 0dp; righe minime 64dp, icone laterali 24dp, pulsanti con spaziatura −4dp; apertura 512dp su telefono, lasciato l'adattamento TV di PEZ8. |
| `item_tab`, `item_tab_container` | Padding laterale 24dp, spaziatura e margini verticali 4dp, pulsanti checkable Material3Expressive. Sulle liste molto grandi PEZ8 conserva il proprio RecyclerView. |
| `fragment_media`, `ItemCover`, `item_media_header`, `item_feed_buttons` | Copertina quadrata fino a 384dp, raggio 24dp ed elevazione 4dp; mantenuti padding 24dp laterale, 64dp in alto e 80dp in basso. Vettori Echo per indietro, riproduzione e condivisione; forma del pulsante casuale già presente. |

La texture `grain_noise.png` viene dall'APK di riferimento. Restano di PEZ8 il marchio, la palette, le azioni e i contenuti; le icone del player a schermo intero non sono state sostituite.

## Rifinitura dal confronto su telefono

Il confronto tra le due immagini su telefono mantiene l'altezza di apertura della #312 e corregge il marchio visibile (58dp nella cornice da 96dp), l'allineamento della chiusura, gli inset orizzontali da 4dp e la larghezza delle azioni laterali. I campioni neutri della schermata Echo in modalità chiara guidano la palette del solo menu. La Home conserva soltanto l’ingranaggio a destra con il titolo al centro. Nel menu non ci sono scorciatoie flottanti: Playlist e Aspetto e stile restano nelle rispettive righe. Non vengono aggiunte estensioni o filtri fittizi.
