# Sviluppo e rilascio

## Struttura

```
app/                    App Android (Fire TV, telefono, Android Auto) — Kotlin, Media3
  .../RouterActivity    sceglie interfaccia TV o telefono
  .../MainActivity      interfaccia TV (telecomando)
  .../PhoneActivity     interfaccia touch
  .../PlaybackService   player + libreria per Android Auto
  .../AutoGain          volume uniforme (con LoudnessProcessor)
  .../Updates           controllo e installazione aggiornamenti
desktop/                App Windows portable — Tauri 2 (Rust) + HTML/CSS/JS
  src-tauri/src/        backend: catalogo, proxy audio locale, aggiornamenti firmati
  src/                  interfaccia
  scripts/              set-version.mjs, sign-update.mjs (usati dal rilascio)
.github/workflows/      build.yml, build-desktop.yml, release.yml
```

## Workflow

| Workflow | Quando parte | Cosa fa |
|---|---|---|
| Build APK | push su `main` (fuori da `desktop/`) | compila l'APK, artefatto di prova |
| Build Windows (portable) | push che tocca `desktop/` | test del backend + exe di prova |
| **Rilascia versione** | a mano | compila e firma APK ed exe, pubblica la release |

## Pubblicare una versione

GitHub → **Actions** → **Rilascia versione** → **Run workflow** → numero di versione (es. `1.6.1`,
più alto dell'ultima) e novità facoltative.

La release contiene `OndaRadio-x.y.z.apk`, `OndaRadio-x.y.z-windows.exe` + `.sig`,
lo zip portable e `SHA256SUMS.txt`. Le app installate la trovano entro un giorno (o subito con
*Impostazioni → Controlla aggiornamenti*).

## Secret richiesti

*Settings → Secrets and variables → Actions → Repository secrets*

| Secret | Uso |
|---|---|
| `KEYSTORE_BASE64` | keystore Android codificato in base64 |
| `KEYSTORE_PASSWORD`, `KEY_PASSWORD` | password del keystore e della chiave |
| `KEY_ALIAS` | alias della chiave |
| `UPDATE_SIGNING_KEY` | chiave privata Ed25519 (PEM) che firma gli exe Windows |

Il backup delle chiavi va conservato fuori dal repository. **Se le chiavi vanno perse** le app installate non
accetteranno più aggiornamenti: andrebbero disinstallate e reinstallate con chiavi nuove (e, per Windows,
la nuova chiave pubblica va messa in `desktop/src-tauri/src/update.rs`).

## Build locali

- **Android:** Android Studio, oppure `./gradlew assembleRelease -PappVersion=1.6.1`.
  Senza `keystore.properties` la build viene firmata con la chiave di debug (solo per prove).
- **Windows:** `cd desktop && npm ci && npx tauri build --no-bundle` (serve Rust).
  Test del backend: `cd desktop/src-tauri && cargo test`.

## Note di sicurezza per chi modifica il codice

- Mai inserire dati della rete con `innerHTML` (desktop) o senza passare da `Safety`/`safety.rs`.
- Nuove dipendenze solo da Google Maven, Maven Central, crates.io, npm; le action vanno bloccate su SHA.
- Il servizio Android è esportato per Android Auto: nuovi comandi vanno validati in `PlaybackService`.
