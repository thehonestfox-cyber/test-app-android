# Riferimento grafico Echo Expressive per PEZ8

Riferimento: `Echo_4.1.2_Expressive.apk`, pacchetto `dev.brahmkshatriya.echo.expressive`, build 854. La copia analizzata corrisponde al file su Google Drive (SHA-256 `38b065299ea103a4dd01ae1709ff2c582e728a45ce81d9aeee676a1d765e16cd`). Sono state lette le risorse Android compilate, non eseguito il codice dell'APK. Il pacchetto non è incluso in PEZ8.

| Risorsa Echo | Misure applicate in PEZ8 |
| --- | --- |
| `fragment_home`, `item_main_header` | Padding 20dp orizzontale e 8dp verticale; margine inferiore intestazione 4dp; titolo centrato alto 48dp, fino a 22sp; azione con icona 32dp, padding 4dp e raggio 24dp. Entrambe le card e i vettori sono presenti: su PEZ8 aprono Completa e Impostazioni. |
| `dialog_settings`, `SideBarButton`, `EchoBottomSheetStyle` | Padding esterno 20dp orizzontale e 72dp in fondo; logo PEZ8 96dp, titolo 28sp, chiusura con stile Outlined Expressive e stroke 0dp; righe minime 64dp, icone laterali 24dp, pulsanti con spaziatura −4dp; apertura 512dp su telefono, lasciato l'adattamento TV di PEZ8. La barra inferiore riprende raggio, icone, spaziature e proporzioni di `extensionBar`; apre le corrispondenti schermate PEZ8, non account o estensioni Echo. |
| `item_tab`, `item_tab_container` | Padding laterale 24dp, spaziatura e margini verticali 4dp, pulsanti checkable Material3Expressive con stato selezionato a colori di superficie inversi e stato inattivo con tinta neutra traslucida. Sulle liste molto grandi PEZ8 conserva il proprio RecyclerView. |
| `fragment_media`, `ItemCover`, `item_media_header`, `item_feed_buttons` | Copertina quadrata fino a 384dp, raggio 24dp ed elevazione 4dp; mantenuti padding 24dp laterale, 64dp in alto e 80dp in basso. Vettori Echo per indietro, riproduzione e condivisione; forma del pulsante casuale già presente. La fascia dei comandi può scorrere orizzontalmente sui display stretti per evitare pulsanti tagliati. |

La texture `grain_noise.png` viene dall'APK di riferimento. Restano di PEZ8 il marchio, la palette, le azioni e i contenuti; le icone del player a schermo intero non sono state sostituite.

L’allineamento riguarda i componenti confrontabili, non una replica dell’intera app: sezioni, canali, metadati, marchio e funzioni sono di PEZ8. La compilazione verifica le risorse, non l’identità visiva a livello di pixel su tutti i dispositivi.
