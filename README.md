# Onda Radio per Fire TV e telefono Android

Web radio per Fire TV, pensata per il telecomando: decine di migliaia di stazioni dal catalogo gratuito
[Radio Browser](https://www.radio-browser.info), preferiti, ricerca, generi e titolo del brano in onda.

## Funzioni

| Sezione | Cosa mostra |
|---|---|
| Preferiti | Le tue stazioni salvate (si apre qui se ne hai) |
| Italia | Le radio italiane più ascoltate |
| Più ascoltate | Le stazioni più ascoltate nel mondo |
| Generi | Barra dei generi (Pop, Rock, Jazz, Bossa Nova, Classica…) con le stazioni sotto, già caricate |
| Cerca | Ricerca per nome |

**Telecomando**

- **OK** su una stazione: avvia la riproduzione
- **OK tenuto premuto** oppure **☰**: aggiunge o toglie dai preferiti
- **Play/Pausa**: ferma o riprende la diretta (si ricollega al momento attuale)
- **Home**: ferma la radio ed esce (con lo screensaver invece la radio continua)
- **Indietro** due volte dal menu: esce e ferma la radio

## Telefono e tablet Android

Lo **stesso APK** funziona anche su telefono e tablet (Android 7.1 o successivo): all'avvio l'app capisce
se è su una TV o su un telefono e mostra l'interfaccia giusta.

- Barra di navigazione in basso (Preferiti, Italia, Top, Generi, Cerca) e mini player.
- **Tocca** una stazione per ascoltarla, **tienila premuta** per i preferiti.
- Con **Home** la radio continua in sottofondo, con i comandi nella notifica e sulla schermata di blocco.
  Con **Indietro** o chiudendo l'app dalle app recenti la radio **si ferma**.
- Su Android 13+ l'app chiede il permesso per le notifiche: serve solo a mostrare quei comandi.
- Per installarlo: scarica lo zip dell'APK dal telefono, aprilo e consenti l'installazione da quella app
  (Android lo chiede la prima volta).

## Android Auto

Sullo schermo dell'auto Onda Radio mostra Preferiti, Italia, Più ascoltate e Generi; funzionano i comandi
al volante, la ricerca e i comandi vocali ("Ok Google, metti Radio Deejay su Onda Radio").
Se chiudi l'app dal telefono mentre sei collegato all'auto, la radio continua.

Android Auto mostra solo app installate dal Play Store, quindi una volta va sbloccata l'opzione
**Origini sconosciute** di Android Auto:

1. Apri le impostazioni di Android Auto (Impostazioni → App → Android Auto → Altre impostazioni nell'app).
2. Tocca 10 volte **Versione** in fondo alla pagina e conferma: si attivano le impostazioni sviluppatore.
3. Menu ⋮ in alto a destra → **Impostazioni sviluppatore** → attiva **Origini sconosciute**.

## Aggiornamenti senza disinstallare

Dalla versione 1.6.0 tutte le app (Fire TV, telefono, Windows) controllano una volta al giorno se c'è
una nuova release su GitHub e propongono l'aggiornamento; si può controllare anche a mano da
**Impostazioni → Controlla aggiornamenti**.

**Per pubblicare una nuova versione:** GitHub → *Actions* → **Rilascia versione** → *Run workflow* →
scrivi il numero (es. `1.6.1`) e, se vuoi, le novità. Il workflow compila, firma e pubblica tutto.

Sicurezza degli aggiornamenti:
- **Android:** l'APK è firmato con la chiave personale (secret `KEYSTORE_*`); l'app verifica lo SHA-256
  pubblicato e che il certificato sia lo stesso dell'app installata, e Android rifiuta comunque
  aggiornamenti firmati da altri. L'installazione va sempre confermata dall'utente.
- **Windows:** l'exe è firmato con una chiave Ed25519 (secret `UPDATE_SIGNING_KEY`) la cui parte pubblica è
  dentro l'app; la firma copre versione e contenuto esatto del file. Exe non firmati vengono rifiutati.
- Le action di GitHub sono bloccate su commit precisi e Dependabot segnala gli aggiornamenti.

## Impostazioni

| Opzione | Cosa fa |
|---|---|
| Volume uniforme | Alza le radio deboli e abbassa quelle forti (max ±12 dB), in modo graduale, con limitatore anti-distorsione |
| Risparmio dati | Quando esiste, usa la stessa radio a max 64 kbps (≈ 29 MB/ora invece di ≈ 58). Android: di default solo su rete mobile |

## Requisiti

Serve una Fire TV con **Fire OS 6 o successivo** (Fire TV Stick 2ª gen. e successivi, 4K, 4K Max, Cube…).

> Non funziona sui modelli con **Vega OS**, cioè Fire TV Stick 4K Select e Fire TV Stick HD 2026. Su quei modelli
> la versione software (Impostazioni → La mia Fire TV → Info) inizia con "1.".

---

## 1. Creare l'APK

Scegli **una** delle due strade.

### Strada A: GitHub, senza installare nulla

1. Crea un repository **privato** su GitHub e carica tutti i file del progetto (cartella `.github` compresa).
2. Apri la scheda **Actions**. La build parte da sola, oppure avviala da *Build APK → Run workflow*.
3. Dopo circa 5 minuti scarica l'artefatto **OndaRadio-apk** (è uno zip che contiene l'APK).

### Strada B: Android Studio

1. Apri la cartella del progetto con Android Studio, che scarica da solo SDK e dipendenze.
2. Dal terminale di Android Studio esegui:

   ```
   ./gradlew assembleRelease
   ```

3. Troverai l'APK in `app/build/outputs/apk/release/`.

### Chiave di firma (consigliata)

Senza una chiave personale l'APK viene firmato con la chiave di debug. Funziona lo stesso, ma su GitHub
la chiave cambia a ogni build: per aggiornare l'app dovresti prima disinstallarla.

Crea la chiave **una sola volta** e conservala in un posto sicuro:

```bash
keytool -genkeypair -v -keystore onda-release.jks -alias onda \
  -keyalg RSA -keysize 4096 -validity 10000
```

- **Android Studio:** copia `onda-release.jks` nella cartella del progetto e crea un file `keystore.properties`:

  ```
  storeFile=onda-release.jks
  storePassword=LA_TUA_PASSWORD
  keyAlias=onda
  keyPassword=LA_TUA_PASSWORD
  ```

  Entrambi i file sono già esclusi da git tramite `.gitignore`.

- **GitHub:** vai in *Settings → Secrets and variables → Actions* e aggiungi questi quattro secret:

  | Secret | Valore |
  |---|---|
  | `KEYSTORE_BASE64` | output di `base64 -w0 onda-release.jks` |
  | `KEYSTORE_PASSWORD` | password del keystore |
  | `KEY_ALIAS` | `onda` |
  | `KEY_PASSWORD` | password della chiave |

## 2. Installare sulla Fire TV

1. Sulla Fire TV vai in **Impostazioni → La mia Fire TV → Info** e premi 7 volte sul nome del dispositivo:
   compare **Opzioni sviluppatore**.
2. In **Opzioni sviluppatore** attiva **Debug ADB**.
3. Annota l'IP della Fire TV da **Info → Rete**.
4. Dal PC, sulla stessa rete:

   ```bash
   adb connect 192.168.1.50:5555     # il tuo IP
   adb install -r OndaRadio.apk
   ```

   Alla prima connessione conferma la richiesta che compare sulla TV.
5. Finita l'installazione, **disattiva di nuovo Debug ADB**: lasciarlo attivo espone la TV ad altri dispositivi
   della rete.

L'app compare in **Le tue app e i tuoi canali**. Tieni premuto il tasto Home → App per spostarla in prima fila.

---

## Sicurezza e privacy

- **Nessun tracker, nessuna pubblicità, nessuna analisi d'uso.** L'app si collega solo al catalogo Radio Browser
  (in HTTPS), ai server delle stazioni che scegli e ai siti che ospitano i loghi.
- **Permessi minimi:** rete, riproduzione in background e wake lock (per non interrompere l'audio).
  Non chiede posizione, microfono, contatti o archivio.
- **Solo HTTPS** per catalogo e loghi. Valgono solo i certificati di sistema: quelli aggiunti dall'utente o da
  altre app vengono ignorati, il che rende più difficile intercettare il traffico.
- Lo **stream audio** può essere in `http://`, perché molte radio trasmettono ancora così. Passa comunque in chiaro
  solo l'audio pubblico della radio, nessun tuo dato.
- **Validazione di tutto ciò che arriva dalla rete:** sono accettati solo URL `http`/`https` (niente `file://`,
  `content://`, credenziali nell'URL), i testi vengono ripuliti e limitati in lunghezza, le risposte hanno una
  dimensione massima (4 MB per il catalogo, 1 MB per i loghi) e le immagini vengono controllate prima della
  decodifica.
- Sono ammessi solo i server `*.api.radio-browser.info`.
- Il **servizio di riproduzione non è esportato**: nessun'altra app può comandarlo o fargli aprire URL.
- **Niente backup né trasferimento** dei dati dell'app. I preferiti restano solo sulla TV.
- La build release usa **R8** (codice ridotto e offuscato), non è debuggabile e non scrive nulla nei log.
- Niente WebView, niente codice scaricato a runtime. Le dipendenze vengono solo da Google Maven e Maven Central.
  In GitHub Actions il wrapper di Gradle viene verificato.

## Struttura

```
app/src/main/java/it/ondaradio/tv/
  MainActivity.kt      interfaccia e navigazione col telecomando
  PlaybackService.kt   player Media3 (ExoPlayer) in background
  RadioBrowserApi.kt   catalogo stazioni + client HTTPS limitato
  Station.kt           modello dati + controlli di sicurezza
  FavoritesStore.kt    preferiti e ultima stazione
  ImageLoader.kt       loghi (solo HTTPS, cache in memoria)
  Adapters.kt          griglie stazioni e generi
```

---

## Versione per Windows (portable)

Nella cartella `desktop/` c'è la versione per PC: un solo `OndaRadio.exe`, senza installazione,
con la stessa grafica, preferiti, generi, ricerca, volume e titolo del brano in onda.

- **Build:** automatica su GitHub (*Actions → Build Windows (portable)*), l'artefatto
  `OndaRadio-Windows-portable` contiene l'exe e il file `LEGGIMI.txt`.
- **Dati portable:** preferiti e impostazioni stanno in `OndaRadio-data` accanto all'exe.
- **Tecnologia:** Tauri 2 (backend Rust + WebView2 di Windows), quindi l'exe pesa pochi MB.
- **Sicurezza:** CSP restrittiva, nessun plugin di sistema (file, shell) abilitato, tutte le richieste
  al catalogo fatte dal backend Rust in HTTPS con le stesse validazioni dell'app Android,
  interfaccia senza `innerHTML` su dati esterni.
