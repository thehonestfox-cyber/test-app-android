# Colori delle copertine

Lo snapshot Kotlin `SportsDbTeamColors.kt` è incluso nell’APK: le copertine non fanno chiamate a TheSportsDB. La fonte sono le schede [TheSportsDB](https://www.thesportsdb.com/) (sezione *Primary Colours*, campi API `strColour1`, `strColour2`, `strColour3`). Gli ID delle schede corrispondono a quelli di `fp-pez8/pez8-images/index.json`; gli stemmi continuano a provenire da quel repository.

Lo snapshot corrente include le **43 palette** presenti nell’estrazione delle 120 schede del catalogo (26 in Italia e 17 in LaLiga).

L’aggiornamento dei colori è manuale e non è richiesto per compilare l’app. Per rigenerare lo snapshot in locale, da una rete che può accedere all’API pubblica di TheSportsDB:

```sh
python3 scripts/aggiorna_colori_squadre.py
```

L’importatore rispetta il limite pubblico di richiesta, verifica che l’ID della risposta sia quello richiesto e segnala le schede senza colori. Non sostituisce lo snapshot se la maggior parte delle risposte attese non è disponibile. Dopo la rigenerazione, controllare la copertura e il diff prima della build. La tabella originaria resta una riserva per le squadre senza una palette TheSportsDB; se non c’è nemmeno quella, la copertina usa lo sfondo grigio. Non vengono estratti colori dagli stemmi.
