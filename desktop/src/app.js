'use strict';

/*
 * Onda Radio desktop: interfaccia.
 * Sicurezza: nessun dato esterno passa da innerHTML (solo textContent / attributi validati);
 * catalogo, preferiti e titolo in onda arrivano dal backend Rust, che li valida.
 */

const { invoke } = window.__TAURI__.core;
const { listen } = window.__TAURI__.event;

const GENRES = [
  ['Pop', 'pop'], ['Rock', 'rock'], ['Jazz', 'jazz'], ['Bossa Nova', 'bossa'],
  ['Classica', 'classical'], ['Dance', 'dance'], ['Elettronica', 'electronic'],
  ['Chillout', 'chillout'], ['Lounge', 'lounge'], ['Anni 80', '80s'], ['Anni 90', '90s'],
  ['Hip Hop', 'hip hop'], ['Ambient', 'ambient'], ['Notizie', 'news'], ['Talk', 'talk'],
  ['Reggae', 'reggae'], ['Country', 'country'],
];

const SECTIONS = {
  favorites: { title: 'Preferiti', subtitle: 'Le tue stazioni, sempre a portata di clic' },
  countries: { title: 'Paesi', subtitle: '' },
  top: { title: 'Più ascoltate', subtitle: 'Le stazioni più ascoltate nel mondo' },
  genres: { title: 'Generi', subtitle: '' },
  search: { title: 'Cerca', subtitle: 'Cerca una stazione per nome' },
};

const ICON = {
  play: 'M8 5v14l11-7z',
  pause: 'M6 19h4V5H6v14zm8-14v14h4V5h-4z',
  star: 'M12 17.27 18.18 21l-1.64-7.03L22 9.24l-7.19-.61L12 2 9.19 8.63 2 9.24l5.46 4.73L5.82 21z',
  starBorder: 'M22 9.24l-7.19-.62L12 2 9.19 8.63 2 9.24l5.46 4.73L5.82 21 12 17.27 18.18 21l-1.63-7.03L22 9.24zM12 15.4l-3.76 2.27 1-4.28-3.32-2.88 4.38-.38L12 6.1l1.71 4.04 4.38.38-3.32 2.88 1 4.28L12 15.4z',
  volume: 'M3 9v6h4l5 5V4L7 9H3zm13.5 3A4.5 4.5 0 0 0 14 7.97v8.05A4.47 4.47 0 0 0 16.5 12zM14 3.23v2.06a7 7 0 0 1 0 13.42v2.06A9 9 0 0 0 14 3.23z',
  muted: 'M16.5 12A4.5 4.5 0 0 0 14 7.97v2.21l2.45 2.45c.03-.2.05-.41.05-.63zm2.5 0c0 .94-.2 1.82-.54 2.64l1.51 1.51A8.8 8.8 0 0 0 21 12c0-4.28-2.99-7.86-7-8.77v2.06c2.89.86 5 3.54 5 6.71zM4.27 3 3 4.27 7.73 9H3v6h4l5 5v-6.73l4.25 4.25c-.67.52-1.42.93-2.25 1.18v2.06a8.99 8.99 0 0 0 3.69-1.81L19.73 21 21 19.73l-9-9L4.27 3zM12 4 9.91 6.09 12 8.18V4z',
};

const COLORS = ['#5b6cff', '#00a389', '#e0567a', '#f2a33a', '#7b61ff', '#2e9cdb'];

const $ = (id) => document.getElementById(id);
const el = {
  title: $('title'), subtitle: $('subtitle'),
  searchForm: $('searchForm'), searchInput: $('searchInput'), chipBar: $('chipBar'),
  grid: $('grid'), loading: $('loading'), message: $('message'), messageText: $('messageText'), retry: $('retry'),
  playerImg: $('playerImg'), playerInitials: $('playerInitials'), playerName: $('playerName'),
  playerStatus: $('playerStatus'), liveDot: $('liveDot'),
  favBtn: $('favBtn'), favPath: $('favPath'), playBtn: $('playBtn'), playPath: $('playPath'),
  muteBtn: $('muteBtn'), volPath: $('volPath'), volume: $('volume'), toast: $('toast'),
};

const state = {
  section: 'countries',
  country: 'IT',
  countries: [],      // [{code, stations}] dal catalogo
  genre: GENRES[0],
  lastSearch: '',
  favorites: [],
  current: null,      // stazione nella barra del player
  volume: 0.8,
  muted: false,
  status: 'idle',     // idle | buffering | live | paused | error
  songTitle: '',
  nowGen: 0,
  loadToken: 0,
  normalize: true,
  dataSaver: false,
  lastUpdateCheck: 0,
  saverActive: false,  // la stazione corrente usa la versione leggera
};
const cache = new Map();

/*
 * Due elementi audio:
 * - graphAudio passa dal proxy locale (CORS) ed è collegato al volume uniforme;
 * - directAudio collega la radio direttamente, come ripiego se il proxy non riesce.
 */
const graphAudio = new Audio();
graphAudio.preload = 'none';
graphAudio.crossOrigin = 'anonymous';
const directAudio = new Audio();
directAudio.preload = 'none';
let active = graphAudio;
let mode = 'proxy';          // proxy | hls | direct
let reachedPlaying = false;
let currentSource = null;    // stazione effettivamente collegata (può essere la versione leggera)
let watchdog = 0;
let playToken = 0;
let proxyFailures = 0;       // dopo 3 ripieghi riusciti si va diretti per il resto della sessione
const leveler = new window.Leveler();
let hls = null;

let regionNames = null;
try { regionNames = new Intl.DisplayNames(['it'], { type: 'region' }); } catch (_) { /* non essenziale */ }

// ------------------------------------------------------------------ utilità

function svgIcon(path) {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('aria-hidden', 'true');
  const p = document.createElementNS('http://www.w3.org/2000/svg', 'path');
  p.setAttribute('d', path);
  svg.appendChild(p);
  return svg;
}

function initialsOf(name) {
  const letters = name.split(/[\s\-._/]+/)
    .map((w) => [...w].find((c) => /[\p{L}\p{N}]/u.test(c)))
    .filter(Boolean)
    .slice(0, 2)
    .join('')
    .toUpperCase();
  return letters || '♪';
}

function colorFor(uuid) {
  let h = 0;
  for (const c of uuid) h = (h * 31 + c.charCodeAt(0)) | 0;
  return COLORS[Math.abs(h) % COLORS.length];
}

function subtitleOf(st) {
  const parts = [];
  if (st.countryCode) {
    let country = st.countryCode;
    try { if (regionNames) country = regionNames.of(st.countryCode) || country; } catch (_) { /* */ }
    parts.push(country);
  }
  const audioInfo = [st.codec, st.bitrate > 0 ? `${st.bitrate} kbps` : ''].filter(Boolean).join(' ');
  if (audioInfo) parts.push(audioInfo);
  if (!parts.length && st.tags.length) parts.push(st.tags[0]);
  return parts.join(' · ');
}

/** Logo (solo https, già filtrato dal backend) oppure iniziali colorate. */
function fillLogo(img, initials, st) {
  initials.textContent = st ? initialsOf(st.name) : '♪';
  initials.style.background = st ? colorFor(st.uuid) : '#2a3245';
  img.classList.add('hidden');
  img.onload = null;
  img.onerror = null;
  img.removeAttribute('src');
  if (st && st.faviconUrl && st.faviconUrl.startsWith('https://')) {
    img.onload = () => img.classList.remove('hidden');
    img.onerror = () => img.classList.add('hidden');
    img.src = st.faviconUrl;
  }
}

let toastTimer = 0;
function toast(text) {
  el.toast.textContent = text;
  el.toast.classList.add('show');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => el.toast.classList.remove('show'), 2200);
}

// ------------------------------------------------------------------ stato persistente

let saveTimer = 0;
function saveState() {
  clearTimeout(saveTimer);
  saveTimer = setTimeout(() => {
    invoke('save_state', {
      state: {
        favorites: state.favorites,
        lastStation: state.current,
        volume: state.volume,
        normalize: state.normalize,
        dataSaver: state.dataSaver,
        country: state.country,
        lastUpdateCheck: state.lastUpdateCheck,
      },
    }).catch(() => toast('Impossibile salvare i preferiti'));
  }, 300);
}

const isFavorite = (uuid) => state.favorites.some((f) => f.uuid === uuid);

function toggleFavorite(st) {
  if (isFavorite(st.uuid)) {
    state.favorites = state.favorites.filter((f) => f.uuid !== st.uuid);
    toast('Rimossa dai preferiti');
  } else {
    state.favorites = [st, ...state.favorites].slice(0, 300);
    toast('Aggiunta ai preferiti');
  }
  saveState();
  updateFavButton();
  document.querySelectorAll(`.card[data-uuid="${CSS.escape(st.uuid)}"] .star`).forEach((b) => setStar(b, st.uuid));
  if (state.section === 'favorites') showFavorites();
}

// ------------------------------------------------------------------ sezioni

function selectSection(section) {
  state.section = section;
  document.querySelectorAll('.nav-item').forEach((b) => b.classList.toggle('active', b.dataset.section === section));
  el.searchForm.classList.toggle('hidden', section !== 'search');
  el.chipBar.classList.toggle('hidden', section !== 'genres' && section !== 'countries');
  setHeader(SECTIONS[section].title, SECTIONS[section].subtitle);

  switch (section) {
    case 'favorites': showFavorites(); break;
    case 'countries':
      renderCountryChips();
      openCountry(state.country);
      loadCountries();
      break;
    case 'top': load('top', 'top'); break;
    case 'genres':
      renderChips(GENRES.map((g) => ({ key: g[1], label: g[0] })), state.genre[1], (key) => openGenre(GENRES.find((g) => g[1] === key)));
      openGenre(state.genre);
      break;
    case 'search':
      if (state.lastSearch) {
        runSearch(state.lastSearch);
      } else {
        render([]);
        showMessage('Scrivi il nome di una radio e premi Invio.');
      }
      el.searchInput.focus();
      break;
    default: break;
  }
}

function setHeader(title, subtitle) {
  el.title.textContent = title;
  el.subtitle.textContent = subtitle;
}

function showFavorites() {
  state.loadToken++;
  hideStates();
  render(state.favorites);
  if (!state.favorites.length) {
    showMessage('Non hai ancora preferiti.\nClic destro su una stazione, oppure usa la stella ★.');
  }
}

// ------------------------------------------------------------------ barra generi / paesi

/** Disegna la barra: ogni chip ha una chiave, un'etichetta e (paesi) il codice del paese. */
function renderChips(chips, selectedKey, onPick) {
  const frag = document.createDocumentFragment();
  for (const chip of chips) {
    const b = document.createElement('button');
    b.className = 'chip';
    b.dataset.key = chip.key;
    b.setAttribute('role', 'tab');
    if (chip.code) {
      const cc = document.createElement('span');
      cc.className = 'cc';
      cc.textContent = chip.code;
      b.appendChild(cc);
    }
    b.appendChild(document.createTextNode(chip.label));
    b.addEventListener('click', () => onPick(chip.key));
    frag.appendChild(b);
  }
  el.chipBar.replaceChildren(frag);
  markChip(selectedKey);
}

function markChip(key) {
  for (const c of el.chipBar.children) {
    const active = c.dataset.key === key;
    c.classList.toggle('active', active);
    c.setAttribute('aria-selected', String(active));
  }
}

function openGenre(g) {
  state.genre = g;
  markChip(g[1]);
  setHeader('Generi', `Le più ascoltate · ${g[0]}`);
  load(`genre:${g[1]}`, 'tag', g[1]);
}

/** Nome del paese in italiano dal codice ISO (es. DE -> Germania). */
function countryName(code) {
  try { if (regionNames) return regionNames.of(code) || code; } catch (_) { /* */ }
  return code;
}

const ALL_COUNTRIES = '__all__';

/** Italia, l'eventuale paese scelto, i 14 paesi con più stazioni, poi "Tutti i paesi…". */
function renderCountryChips() {
  const top = state.countries.filter((c) => c.code !== 'IT').slice(0, 14).map((c) => c.code);
  const codes = ['IT'];
  if (state.country !== 'IT' && !top.includes(state.country)) codes.push(state.country);
  codes.push(...top);
  const chips = codes.map((code) => ({ key: code, code, label: countryName(code) }));
  chips.push({ key: ALL_COUNTRIES, label: 'Tutti i paesi…' });
  renderChips(chips, state.country, (key) => {
    if (key === ALL_COUNTRIES) openCountryPanel(); else openCountry(key);
  });
}

function openCountry(code) {
  if (!/^[A-Z]{2}$/.test(code)) code = 'IT';
  if (state.country !== code) { state.country = code; saveState(); }
  markChip(code);
  setHeader('Paesi', `Le più ascoltate · ${countryName(code)}`);
  load(`country:${code}`, 'country', code);
}

async function loadCountries() {
  if (state.countries.length) return;
  try {
    state.countries = await invoke('list_countries');
    if (state.section === 'countries') renderCountryChips();
  } catch (_) { /* la barra resta con l'Italia */ }
}

/** Finestra con tutti i paesi e ricerca mentre scrivi. */
async function openCountryPanel() {
  await loadCountries();
  if (!state.countries.length) { toast('Impossibile caricare l\'elenco dei paesi'); return; }
  const collator = new Intl.Collator('it');
  const all = state.countries
    .map((c) => ({ ...c, name: countryName(c.code) }))
    .sort((a, b) => collator.compare(a.name, b.name));
  const norm = (t) => t.normalize('NFD').replace(/\p{M}+/gu, '').toLowerCase();
  const panel = $('countryPanel');
  const input = $('countrySearch');
  const list = $('countryList');
  const draw = () => {
    const q = norm(input.value.trim().slice(0, 40));
    const frag = document.createDocumentFragment();
    for (const c of all) {
      if (q && !norm(c.name).includes(q)) continue;
      const b = document.createElement('button');
      b.className = 'country-row';
      const cc = document.createElement('span');
      cc.className = 'cc';
      cc.textContent = c.code;
      const name = document.createElement('span');
      name.className = 'country-name';
      name.textContent = c.name;
      const n = document.createElement('span');
      n.className = 'country-count';
      n.textContent = `${c.stations.toLocaleString('it-IT')} radio`;
      b.append(cc, name, n);
      b.addEventListener('click', () => {
        panel.classList.add('hidden');
        state.country = c.code;
        renderCountryChips();
        openCountry(c.code);
      });
      frag.appendChild(b);
    }
    list.replaceChildren(frag);
  };
  input.value = '';
  input.oninput = draw;
  draw();
  panel.classList.remove('hidden');
  input.focus();
}

function runSearch(query) {
  state.lastSearch = query;
  el.searchInput.value = query;
  setHeader('Cerca', `Risultati per «${query}»`);
  load(`search:${query.toLowerCase()}`, 'name', query);
}

async function load(key, kind, value) {
  const token = ++state.loadToken;
  hideStates();
  if (cache.has(key)) {
    render(cache.get(key));
    if (!cache.get(key).length) showMessage('Nessuna stazione trovata.');
    return;
  }
  render([]);
  el.loading.classList.remove('hidden');
  try {
    const list = await invoke('search_stations', { kind, value: value ?? null });
    cache.set(key, list);
    if (token !== state.loadToken) return; // nel frattempo l'utente ha cambiato sezione
    hideStates();
    render(list);
    if (!list.length) showMessage('Nessuna stazione trovata.');
  } catch (err) {
    if (token !== state.loadToken) return;
    hideStates();
    showMessage('Impossibile raggiungere il catalogo delle radio.\nControlla la connessione e riprova.', () => load(key, kind, value));
  }
}

function hideStates() {
  el.loading.classList.add('hidden');
  el.message.classList.add('hidden');
}

function showMessage(text, retry) {
  el.messageText.textContent = text;
  el.retry.classList.toggle('hidden', !retry);
  el.retry.onclick = retry || null;
  el.message.classList.remove('hidden');
}

// ------------------------------------------------------------------ griglia

function setStar(btn, uuid) {
  const on = isFavorite(uuid);
  btn.classList.toggle('on', on);
  btn.title = on ? 'Rimuovi dai preferiti' : 'Aggiungi ai preferiti';
  btn.replaceChildren(svgIcon(on ? ICON.star : ICON.starBorder));
}

function render(list) {
  const frag = document.createDocumentFragment();
  for (const st of list) {
    const card = document.createElement('button');
    card.className = 'card';
    card.dataset.uuid = st.uuid;
    card.title = st.name;

    const logo = document.createElement('div');
    logo.className = 'logo-box';
    const initials = document.createElement('span');
    initials.className = 'initials';
    const img = document.createElement('img');
    img.alt = '';
    img.loading = 'lazy';
    img.decoding = 'async';
    img.referrerPolicy = 'no-referrer';
    logo.append(initials, img);
    fillLogo(img, initials, st);

    const name = document.createElement('div');
    name.className = 'name';
    name.textContent = st.name;
    const meta = document.createElement('div');
    meta.className = 'meta';
    meta.textContent = subtitleOf(st);

    const star = document.createElement('span');
    star.className = 'star';
    star.setAttribute('role', 'button');
    setStar(star, st.uuid);
    star.addEventListener('click', (e) => { e.stopPropagation(); toggleFavorite(st); });

    card.append(logo, name, meta, star);
    card.addEventListener('click', () => play(st));
    card.addEventListener('contextmenu', (e) => { e.preventDefault(); toggleFavorite(st); });
    frag.appendChild(card);
  }
  el.grid.replaceChildren(frag);
  el.grid.scrollTop = 0;
  markPlayingCard();
}

function markPlayingCard() {
  const active = state.current && (state.status === 'live' || state.status === 'buffering') ? state.current.uuid : null;
  document.querySelectorAll('.card').forEach((c) => {
    const on = c.dataset.uuid === active;
    c.classList.toggle('playing', on);
    const eq = c.querySelector('.eq');
    if (on && !eq) {
      const e = document.createElement('div');
      e.className = 'eq';
      e.append(document.createElement('span'), document.createElement('span'), document.createElement('span'));
      c.appendChild(e);
    } else if (!on && eq) {
      eq.remove();
    }
  });
}

// ------------------------------------------------------------------ riproduzione

function stopAudio() {
  playToken++;
  clearTimeout(watchdog);
  if (hls) { hls.destroy(); hls = null; }
  for (const a of [graphAudio, directAudio]) {
    a.pause();
    a.removeAttribute('src');
    a.load();
  }
  invoke('close_stream').catch(() => {});
}

async function play(st) {
  if (state.current && state.current.uuid === st.uuid && (state.status === 'live' || state.status === 'buffering')) return;
  stopAudio();
  const token = playToken;
  state.current = st;
  state.songTitle = '';
  state.saverActive = false;
  reachedPlaying = false;
  setStatus('buffering');
  bindPlayer();
  saveState();
  // Il grafo audio va creato durante un'azione dell'utente (clic, tasto)
  const graphReady = leveler.attach(graphAudio);
  leveler.reset();

  // Risparmio dati: se esiste, la stessa radio a qualità più bassa
  let source = st;
  if (state.dataSaver && (st.bitrate === 0 || st.bitrate > 64)) {
    try {
      const lighter = await invoke('lighter_variant', { station: st });
      if (lighter) { source = lighter; state.saverActive = true; }
    } catch (_) { /* si usa l'originale */ }
    if (token !== playToken) return;
  }

  currentSource = source;
  if (source.hls && window.Hls && window.Hls.isSupported() && graphReady) {
    mode = 'hls';
    active = graphAudio;
    hls = new window.Hls({ enableWorker: false, lowLatencyMode: false, xhrSetup: (xhr) => { xhr.withCredentials = false; } });
    hls.on(window.Hls.Events.ERROR, (_e, data) => { if (data && data.fatal) onStreamError(); });
    if (state.saverActive || state.dataSaver) hls.on(window.Hls.Events.MANIFEST_PARSED, () => { hls.autoLevelCapping = 0; });
    hls.loadSource(source.streamUrl);
    hls.attachMedia(graphAudio);
  } else if (graphReady && proxyFailures < 3) {
    try {
      const info = await invoke('open_stream', { url: source.streamUrl });
      if (token !== playToken) return;
      state.nowGen = info.id;
      mode = 'proxy';
      active = graphAudio;
      graphAudio.src = info.url;
      armWatchdog();
    } catch (_) {
      if (token !== playToken) return;
      playDirect(source);
      return;
    }
  } else {
    playDirect(source);
    return;
  }
  applyVolume();
  // L'elemento va catturato: se nel frattempo si passa al ripiego, "active" cambia
  const el = active;
  el.play().catch((err) => { if (err && err.name !== 'AbortError') onMediaError(el); });
  invoke('register_click', { uuid: st.uuid }).catch(() => {});
  updateMediaSession();
}

/**
 * Se tramite il proxy la radio non parte entro 10 secondi (nessun errore, ma nemmeno audio),
 * si passa al collegamento diretto.
 */
function armWatchdog() {
  clearTimeout(watchdog);
  const token = playToken;
  watchdog = setTimeout(() => {
    if (token === playToken && mode === 'proxy' && !reachedPlaying) fallbackToDirect();
  }, 10000);
}

/**
 * Proxy attivo e "in riproduzione" ma l'audio che arriva al volume uniforme è silenzio digitale
 * assoluto: qualcosa blocca il flusso (es. CORS). Si controlla due volte e poi si va diretti.
 */
function checkSilence() {
  const token = playToken;
  let silentChecks = 0;
  const probe = () => {
    if (token !== playToken || mode !== 'proxy' || state.status !== 'live') return;
    silentChecks = leveler.isSilent() ? silentChecks + 1 : 0;
    if (silentChecks >= 2) { fallbackToDirect(); return; }
    if (silentChecks > 0) setTimeout(probe, 2500);
  };
  setTimeout(probe, 3000);
}

async function fallbackToDirect() {
  if (!state.current) return;
  clearTimeout(watchdog);
  const token = playToken;
  // Se il proxy l'ha rifiutata perché rimandava alla rete locale, niente collegamento diretto
  let blocked = false;
  try { blocked = await invoke('stream_blocked', { id: state.nowGen }); } catch (_) { /* */ }
  if (token !== playToken) return;
  if (blocked) {
    stopAudio();
    setStatus('error');
    toast('Indirizzo della stazione non consentito');
    return;
  }
  proxyFailures++;
  invoke('close_stream').catch(() => {});
  reachedPlaying = false;
  setStatus('buffering');
  playDirect(currentSource || state.current);
}

/** Ripiego: collegamento diretto alla radio (niente volume uniforme né titolo del brano). */
function playDirect(source) {
  mode = 'direct';
  active = directAudio;
  graphAudio.pause();
  graphAudio.removeAttribute('src');
  directAudio.src = source.streamUrl;
  applyVolume();
  const token = playToken;
  directAudio.play().catch((err) => {
    if (err && err.name !== 'AbortError' && token === playToken && active === directAudio) onStreamError();
  });
}

/** È una diretta: "pausa" chiude lo stream, "play" si ricollega al momento attuale. */
function togglePlay() {
  if (!state.current) return;
  if (state.status === 'live' || state.status === 'buffering') {
    stopAudio();
    state.songTitle = '';
    setStatus('paused');
  } else {
    play(state.current);
  }
}

function onMediaError(elem) {
  if (elem !== active || state.status === 'paused') return;
  // Il proxy non ce l'ha fatta con questa radio: si riprova collegandosi direttamente
  if (mode === 'proxy' && !reachedPlaying && state.current) {
    fallbackToDirect();
    return;
  }
  onStreamError();
}

function onStreamError() {
  stopAudio();
  setStatus('error');
  toast('Questa stazione non risponde: provane un\'altra');
}

for (const a of [graphAudio, directAudio]) {
  a.addEventListener('playing', () => {
    if (a !== active) return;
    reachedPlaying = true;
    clearTimeout(watchdog);
    setStatus('live');
    if (mode === 'proxy') checkSilence();
  });
  a.addEventListener('waiting', () => { if (a === active && state.status === 'live') setStatus('buffering'); });
  a.addEventListener('error', () => { if (a.getAttribute('src') || (a === graphAudio && hls)) onMediaError(a); });
}

function setStatus(s) {
  state.status = s;
  const active = s === 'live' || s === 'buffering';
  el.playPath.setAttribute('d', active ? ICON.pause : ICON.play);
  el.playBtn.title = active ? 'Pausa (Spazio)' : 'Riproduci (Spazio)';
  el.liveDot.className = `dot ${s === 'live' ? 'live' : s === 'buffering' ? 'buffering' : s === 'error' ? 'error' : ''}`;
  el.playerStatus.textContent = statusText();
  markPlayingCard();
  if ('mediaSession' in navigator) navigator.mediaSession.playbackState = active ? 'playing' : 'paused';
}

function statusText() {
  if (!state.current) return 'Scegli una radio';
  switch (state.status) {
    case 'buffering': return 'Connessione…';
    case 'live': return state.songTitle || (state.saverActive ? 'In diretta · risparmio dati' : 'In diretta');
    case 'error': return 'Stazione non raggiungibile';
    default: return 'In pausa';
  }
}

function bindPlayer() {
  const st = state.current;
  el.playerName.textContent = st ? st.name : 'Nessuna stazione';
  fillLogo(el.playerImg, el.playerInitials, st);
  el.playBtn.disabled = !st;
  el.favBtn.disabled = !st;
  el.playerStatus.textContent = statusText();
  updateFavButton();
}

function updateFavButton() {
  const on = !!state.current && isFavorite(state.current.uuid);
  el.favPath.setAttribute('d', on ? ICON.star : ICON.starBorder);
  el.favBtn.classList.toggle('on', on);
  el.favBtn.title = on ? 'Rimuovi dai preferiti' : 'Aggiungi ai preferiti';
}

function applyVolume() {
  const v = state.muted ? 0 : state.volume;
  // Con il volume uniforme il volume dell'utente si applica dopo l'elaborazione
  graphAudio.volume = 1;
  leveler.setVolume(v);
  directAudio.volume = v;
  const shown = state.muted ? 0 : Math.round(state.volume * 100);
  el.volume.value = String(shown);
  el.volume.style.setProperty('--vol', `${shown}%`);
  el.volPath.setAttribute('d', state.muted || state.volume === 0 ? ICON.muted : ICON.volume);
}

function updateMediaSession() {
  if (!('mediaSession' in navigator) || !state.current) return;
  try {
    const artwork = state.current.faviconUrl ? [{ src: state.current.faviconUrl }] : [];
    navigator.mediaSession.metadata = new MediaMetadata({
      title: state.songTitle || state.current.name,
      artist: state.songTitle ? state.current.name : 'Onda Radio',
      artwork,
    });
  } catch (_) { /* non essenziale */ }
}

// ------------------------------------------------------------------ eventi

function setupEvents() {
  document.querySelectorAll('.nav-item[data-section]').forEach((b) => b.addEventListener('click', () => selectSection(b.dataset.section)));

  el.searchForm.addEventListener('submit', (e) => {
    e.preventDefault();
    const q = el.searchInput.value.replace(/\s+/g, ' ').trim().slice(0, 60);
    if (q.length < 2) { toast('Scrivi almeno 2 lettere'); return; }
    runSearch(q);
  });

  el.playBtn.addEventListener('click', togglePlay);
  el.favBtn.addEventListener('click', () => state.current && toggleFavorite(state.current));
  el.muteBtn.addEventListener('click', () => { state.muted = !state.muted; applyVolume(); });
  el.volume.addEventListener('input', () => {
    state.volume = Math.min(1, Math.max(0, Number(el.volume.value) / 100));
    state.muted = false;
    applyVolume();
    saveState();
  });

  document.addEventListener('keydown', (e) => {
    const typing = e.target instanceof HTMLInputElement && e.target.type !== 'range';
    if (e.code === 'Space' && !typing) { e.preventDefault(); togglePlay(); }
    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'f') { e.preventDefault(); selectSection('search'); }
  });
  // Niente menu contestuale del browser (il clic destro serve per i preferiti)
  document.addEventListener('contextmenu', (e) => {
    if (!(e.target instanceof HTMLInputElement)) e.preventDefault();
  });

  if ('mediaSession' in navigator) {
    try {
      navigator.mediaSession.setActionHandler('play', () => { if (state.status !== 'live') togglePlay(); });
      navigator.mediaSession.setActionHandler('pause', () => { if (state.status === 'live' || state.status === 'buffering') togglePlay(); });
      navigator.mediaSession.setActionHandler('stop', () => { if (state.status === 'live' || state.status === 'buffering') togglePlay(); });
    } catch (_) { /* non essenziale */ }
  }

  listen('now-playing', (event) => {
    const p = event.payload;
    if (!p || p.generation !== state.nowGen || typeof p.title !== 'string') return;
    state.songTitle = p.title;
    if (state.status === 'live') el.playerStatus.textContent = statusText();
    updateMediaSession();
  });
}

// ------------------------------------------------------------------ impostazioni e aggiornamenti

function setupSettings() {
  const panel = $('settingsPanel');
  const optNormalize = $('optNormalize');
  const optSaver = $('optSaver');
  const open = () => {
    optNormalize.checked = state.normalize;
    optSaver.checked = state.dataSaver;
    panel.classList.remove('hidden');
    $('closeSettings').focus();
  };
  const close = () => panel.classList.add('hidden');
  $('settingsBtn').addEventListener('click', open);
  $('closeSettings').addEventListener('click', close);
  panel.addEventListener('click', (e) => { if (e.target === panel) close(); });
  document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape') { close(); $('countryPanel').classList.add('hidden'); }
  });
  $('countryPanel').addEventListener('click', (e) => { if (e.target === $('countryPanel')) $('countryPanel').classList.add('hidden'); });
  $('closeCountries').addEventListener('click', () => $('countryPanel').classList.add('hidden'));

  optNormalize.addEventListener('change', () => {
    state.normalize = optNormalize.checked;
    leveler.setEnabled(state.normalize);
    saveState();
  });
  optSaver.addEventListener('change', () => {
    state.dataSaver = optSaver.checked;
    saveState();
    toast(state.dataSaver ? 'Risparmio dati attivo dalla prossima stazione' : 'Risparmio dati disattivato');
  });
  // Su Linux non c'è l'aggiornamento automatico: la riga viene nascosta
  if (/Linux/.test(navigator.userAgent)) $('checkUpdateBtn').classList.add('hidden');
  $('checkUpdateBtn').addEventListener('click', () => checkUpdate(false));
  $('updateLater').addEventListener('click', () => $('updateBanner').classList.add('hidden'));
  $('updateNow').addEventListener('click', installUpdate);

  invoke('app_version').then((v) => { $('versionText').textContent = `Versione ${v}`; }).catch(() => {});
}

async function checkUpdate(silent) {
  state.lastUpdateCheck = Math.floor(Date.now() / 1000);
  saveState();
  try {
    const release = await invoke('check_update');
    if (!release) { if (!silent) toast('Hai già l\'ultima versione'); return; }
    $('updateText').textContent = `È disponibile Onda Radio ${release.version}`;
    $('updateNow').disabled = false;
    $('updateLater').disabled = false;
    $('updateBanner').classList.remove('hidden');
    $('settingsPanel').classList.add('hidden');
  } catch (_) {
    if (!silent) toast('Impossibile controllare gli aggiornamenti');
  }
}

async function installUpdate() {
  $('updateText').textContent = 'Scarico e verifico l\'aggiornamento…';
  $('updateNow').disabled = true;
  $('updateLater').disabled = true;
  try {
    await invoke('install_update'); // in caso di successo l'app si riavvia da sola
  } catch (err) {
    $('updateText').textContent = typeof err === 'string' ? err : 'Aggiornamento non riuscito';
    $('updateLater').disabled = false;
  }
}

// ------------------------------------------------------------------ avvio

async function start() {
  setupEvents();
  try {
    const saved = await invoke('load_state');
    state.favorites = Array.isArray(saved.favorites) ? saved.favorites : [];
    state.current = saved.lastStation || null;
    state.volume = typeof saved.volume === 'number' ? saved.volume : 0.8;
    state.normalize = saved.normalize !== false;
    state.dataSaver = saved.dataSaver === true;
    if (typeof saved.country === 'string' && /^[A-Z]{2}$/.test(saved.country)) state.country = saved.country;
    state.lastUpdateCheck = Number(saved.lastUpdateCheck) || 0;
  } catch (_) { /* primo avvio */ }
  leveler.setEnabled(state.normalize);
  setupSettings();
  applyVolume();
  bindPlayer();
  setStatus('idle');
  selectSection(state.favorites.length ? 'favorites' : 'countries');
  // Al massimo un controllo al giorno, in silenzio se non c'è nulla di nuovo
  if (Date.now() / 1000 - state.lastUpdateCheck > 86400) checkUpdate(true);
}

start();
