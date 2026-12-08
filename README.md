# PEZ8 per Android

Scarica `pez8.apk` dalle [Release](https://github.com/thehonestfox-cyber/test-app-android/releases/latest). L’APK è universale ARM64/ARMv7. L’app usa l’ID `it.pez8`, richiede Android 8.0 o successivo e ha come target l’API 35.

## Sviluppo

Apri la cartella del progetto in Android Studio e usa **Run** per installare l’app su un dispositivo o emulatore. Da terminale, con JDK 17, Gradle 8.13 e Android SDK con piattaforma API 36:

```sh
# Test Android e degli script
gradle testDebugUnitTest --no-daemon
python3 -m unittest discover -s scripts -p 'test_*.py'

# APK di prova: app/build/outputs/apk/debug/app-debug.apk
gradle assembleDebug --no-daemon
```

## Struttura

| Percorso | Contenuto |
| --- | --- |
| `app/` | App Android, risorse e test unitari. |
| `eventi.json` | Calendario condiviso: Serie A/B/C, LaLiga e sport di MandraKodi. |
| `sezioni.json` | Configurazione delle sezioni condivise. |
| `scripts/` | Aggiornamento del calendario, importazione locale dei colori e gestione delle release. |
| `docs/` | [Colori delle squadre](docs/colori-squadre.md) e [note sull’interfaccia](docs/echo-expressive.md). |

## Automazioni

- **Aggiorna eventi** aggiorna `eventi.json` tramite `scripts/aggiorna_eventi.py`.
- **Test automatici della pull request** esegue i test Android e Python senza creare un APK di release.
- **Build APK** compila, verifica e pubblica `pez8.apk` quando viene avviato manualmente su un branch o quando `main` viene aggiornato. Le release si chiamano `Build #n`, riportano le modifiche nella descrizione e conservano i tre APK più recenti. La rimozione delle vecchie release non elimina i tag Git.

## Server Vegeta TV

In **Completa**, scegli un server per vedere i canali live con i gruppi indicati dalla sua playlist (categorie Xtream oppure `group-title` / `#EXTGRP` in M3U). I server non sono filtrati per paese. Per gli **Eventi** l’app usa un catalogo Vegeta separato: cerca i canali italiani solo nei server che indicano l’Italia, inclusi i server multiregione con Italia. L’apertura di un server in Completa non modifica il catalogo usato per gli eventi.
