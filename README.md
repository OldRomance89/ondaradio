# Onda Radio

Web radio per **Fire TV**, **telefono e tablet Android** (con **Android Auto**), **Windows** e **Linux**.
Decine di migliaia di stazioni dal catalogo gratuito [Radio Browser](https://www.radio-browser.info),
senza account, pubblicità o tracciamento.

**[⬇ Scarica l'ultima versione](https://github.com/OldRomance89/ondaradio/releases/latest)**

## Funzioni

| | |
|---|---|
| **Sezioni** | Preferiti, Paesi (Italia e tutto il mondo), Più ascoltate, Generi, Cerca |
| **Player** | Titolo del brano in onda, play/pausa, preferiti a portata di tasto |
| **Volume uniforme** | Stesso volume percepito su tutte le radio |
| **Risparmio dati** | Usa la stessa radio a qualità ridotta (max 64 kbps) quando esiste |
| **Aggiornamenti** | L'app avvisa quando esce una nuova versione e si aggiorna senza perdere i preferiti |

## Installazione

| Dispositivo | File | Requisiti |
|---|---|---|
| Fire TV | `OndaRadio-x.y.z.apk` | Fire OS 6 o successivo |
| Telefono / tablet | `OndaRadio-x.y.z.apk` (lo stesso) | Android 7.1 o successivo |
| Windows | `OndaRadio-x.y.z-windows-portable.zip` | Windows 10/11 |
| Linux | `OndaRadio-x.y.z-linux-amd64.deb` | Ubuntu 24.04 o successivo, 64 bit |

### Fire TV

1. **Impostazioni → La mia Fire TV → Info**: premi 7 volte sul nome del dispositivo per sbloccare
   le **Opzioni sviluppatore**.
2. Installa dall'Appstore **LocalSend** (o **Downloader**) e abilitalo in
   **Opzioni sviluppatore → Installa app sconosciute**.
3. Invia l'APK dal PC con LocalSend (o scaricalo con Downloader) e installalo.

> Non funziona sui modelli con **Vega OS** (Fire TV Stick 4K Select, Fire TV Stick HD 2026):
> lì la versione software in *Info* inizia con "1.".

**Telecomando:** OK = ascolta · OK tenuto premuto o ☰ = preferiti · Home = ferma la radio ·
Indietro due volte = esci.

### Telefono e tablet

Scarica l'APK dal browser del telefono, aprilo e consenti l'installazione quando Android lo chiede.

- Tocca una stazione per ascoltarla, tienila premuta per i preferiti.
- Con **Home** la radio continua in sottofondo (comandi nella notifica e sulla schermata di blocco);
  con **Indietro** o chiudendo l'app dalle recenti si ferma.

### Android Auto

L'app compare nell'auto con Preferiti, Paesi, Più ascoltate e Generi; funzionano comandi al volante e voce
("Ok Google, metti Radio Deejay su Onda Radio").

Android Auto mostra solo app del Play Store, quindi una volta va attivata l'opzione **Origini sconosciute**:
Impostazioni di Android Auto → tocca 10 volte **Versione** → menu ⋮ → **Impostazioni sviluppatore** →
**Origini sconosciute**.

### Windows

Estrai lo zip e avvia `OndaRadio.exe`: non serve installare nulla. I dati restano nella cartella
`OndaRadio-data` accanto all'exe. Al primo avvio Windows potrebbe mostrare *"PC protetto da Windows"*
(l'exe non ha una firma commerciale): **Ulteriori informazioni → Esegui comunque**.

Tieni l'exe in una cartella sua, non in *Download*. Spazio = play/pausa, Ctrl+F = cerca.

### Linux

```bash
sudo apt install ./OndaRadio-x.y.z-linux-amd64.deb
```

Preferiti e impostazioni stanno in `~/.local/share/it.ondaradio.desktop`. Su Linux l'app non si
aggiorna da sola: per una nuova versione si installa il nuovo pacchetto.

## Privacy

- Niente account, pubblicità, statistiche d'uso o tracker.
- L'app si collega solo a: catalogo Radio Browser, server delle radio che ascolti, siti che ospitano i loghi
  e GitHub (al massimo una volta al giorno, per controllare gli aggiornamenti).
- Preferiti e impostazioni restano sul dispositivo: nessun backup su cloud.

## Sicurezza

- **Aggiornamenti verificati.** Android: l'app controlla il codice SHA-256 pubblicato e che l'APK sia firmato
  con la stessa chiave dell'app installata (Android comunque rifiuta aggiornamenti firmati da altri);
  l'installazione va sempre confermata. Windows: l'exe deve avere una firma Ed25519 valida, legata alla versione
  e al contenuto del file.
- **Catalogo e loghi solo in HTTPS**, accettando solo i certificati di sistema.
- **Dati dalla rete validati:** solo indirizzi `http`/`https`, testi ripuliti e limitati, risposte di dimensione
  massima, mai inseriti come HTML o codice.
- **Android:** delle schermate solo quella di avvio è raggiungibile da altre app; il servizio di riproduzione è accessibile
  (serve ad Android Auto e ai comandi di sistema) ma accetta solo controller fidati e rivalida ogni indirizzo.
  Build ottimizzata con R8, non debuggabile, senza log.
- **Windows:** CSP restrittiva, nessun accesso a file o shell dall'interfaccia; l'audio passa da un proxy
  locale (solo 127.0.0.1, protetto da token) che blocca gli indirizzi della rete locale, anche dopo un redirect.
- **Build:** action di GitHub bloccate su commit precisi, Dependabot attivo, chiavi di firma solo nei Secrets.

**Limiti noti:** molte radio trasmettono solo in `http://`, quindi l'audio (pubblico) viaggia in chiaro;
su Android gli indirizzi della rete locale non sono ancora bloccati come su Windows;
l'exe Windows non ha una firma Authenticode.

## Crediti

Catalogo stazioni: [Radio Browser](https://www.radio-browser.info) (dati della comunità).
Riproduzione: [Media3/ExoPlayer](https://developer.android.com/media/media3) su Android,
[Tauri](https://tauri.app) e [hls.js](https://github.com/video-dev/hls.js) su Windows.

Per compilare o pubblicare una versione vedi [docs/SVILUPPO.md](docs/SVILUPPO.md).
