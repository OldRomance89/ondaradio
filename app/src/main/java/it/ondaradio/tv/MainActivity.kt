package it.ondaradio.tv

import android.content.ComponentName
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import it.ondaradio.tv.databinding.ActivityMainBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : ComponentActivity() {

    private enum class Section { FAVORITES, COUNTRIES, TOP, GENRES, SEARCH }

    private lateinit var b: ActivityMainBinding
    private lateinit var favorites: FavoritesStore
    private lateinit var stationAdapter: StationAdapter
    private lateinit var chipAdapter: ChipAdapter
    private lateinit var appSettings: AppSettings
    private lateinit var countryPicker: CountryPicker
    private lateinit var navItems: Map<Section, TextView>

    private var section = Section.COUNTRIES
    private var sectionShown = false
    private var currentGenre: Genre = Genres.ALL.first()
    private var currentCountry: Country = Country.ITALY
    private var countries: List<Country> = emptyList()
    private var chipSelectJob: Job? = null
    private var lastSearch = ""
    private var loadJob: Job? = null
    private var focusContentWhenLoaded = false
    private val listCache = HashMap<String, List<Station>>()

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var currentStation: Station? = null
    private var lastBackPress = 0L
    private var toast: Toast? = null
    private lateinit var settingsUi: SettingsUi

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) = updatePlayerUi()
        override fun onPlaybackStateChanged(playbackState: Int) = updatePlayerUi()
        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) = updatePlayerUi()
        override fun onPlayerError(error: PlaybackException) {
            showToast(R.string.error_stream)
            updatePlayerUi()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        favorites = FavoritesStore(this)
        navItems = linkedMapOf(
            Section.FAVORITES to b.navFavorites,
            Section.COUNTRIES to b.navCountries,
            Section.TOP to b.navTop,
            Section.GENRES to b.navGenres,
            Section.SEARCH to b.navSearch,
        )

        stationAdapter = StationAdapter(lifecycleScope, favorites, ::play, ::toggleFavorite)
        appSettings = AppSettings(this)
        currentCountry = Country(appSettings.country, Country.italianName(appSettings.country), 0)
        countryPicker = CountryPicker(this, television = true) { picked ->
            openCountry(picked)
            showCountryChips()
            focusFirstItem()
        }
        chipAdapter = ChipAdapter(::onChipFocused, ::onChipClicked)
        b.chipBar.layoutManager = TvRowLayoutManager(this)
        b.chipBar.adapter = chipAdapter
        b.chipBar.itemAnimator = null
        b.grid.layoutManager = TvGridLayoutManager(this, 4)
        b.grid.itemAnimator = null
        b.grid.setHasFixedSize(true)

        settingsUi = SettingsUi(this)
        b.navSettings.setOnClickListener { settingsUi.show() }

        setupNavigation()
        setupSearch()
        setupPlayerBar()
        setupBackHandling()

        currentStation = favorites.lastStation
        bindPlayerStation()
        updatePlayerUi()

        val start = if (favorites.all().isNotEmpty()) Section.FAVORITES else Section.COUNTRIES
        selectSection(start)
        navItems[start]?.requestFocus()
        settingsUi.checkOnStart()
    }

    override fun onStart() {
        super.onStart()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            if (controllerFuture !== future) return@addListener
            val c: MediaController = (
                try {
                    future.get()
                } catch (e: Exception) {
                    null
                }
                ) ?: return@addListener
            controller = c
            c.addListener(playerListener)
            bindPlayerStation()
            updatePlayerUi()
        }, ContextCompat.getMainExecutor(this))
    }

    /**
     * Chiamato quando l'utente lascia l'app di sua scelta (tasto Home, o apre un'altra app dal menu):
     * la radio si ferma. Non scatta con lo screensaver, quindi l'ascolto non si interrompe da solo.
     */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        controller?.run {
            pause()
            stop()
        }
    }

    override fun onStop() {
        controller?.removeListener(playerListener)
        controller = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        super.onStop()
    }

    // ---------------------------------------------------------------- navigazione

    private fun setupNavigation() {
        navItems.forEach { (sec, view) ->
            view.setOnClickListener {
                selectSection(sec)
                if (sec == Section.SEARCH) {
                    b.searchInput.requestFocus()
                    showKeyboard()
                } else if (sec == Section.GENRES || sec == Section.COUNTRIES) {
                    focusSelectedChip()
                } else {
                    focusFirstItem()
                }
            }
        }

        // Spostandosi nel menu a sinistra la sezione cambia subito. Se invece si arriva nel menu
        // dalla griglia, il focus torna sulla voce della sezione corrente (non su quella più vicina).
        b.root.viewTreeObserver.addOnGlobalFocusChangeListener { oldFocus, newFocus ->
            // Stessa regola per la barra di generi/paesi: entrando dall'esterno si torna sulla voce scelta,
            // così salire dalla griglia non la cambia per sbaglio.
            if (isInside(newFocus, b.chipBar) && !isInside(oldFocus, b.chipBar)) {
                val selected = b.chipBar.layoutManager?.findViewByPosition(chipAdapter.positionOf(selectedChipKey()))
                if (selected != null && selected !== newFocus) selected.requestFocus()
                return@addOnGlobalFocusChangeListener
            }
            val newSection = sectionOf(newFocus) ?: return@addOnGlobalFocusChangeListener
            val fromOutside = oldFocus == null || sectionOf(oldFocus) == null
            if (fromOutside && newSection != section) {
                navItems[section]?.requestFocus()
            } else {
                selectSection(newSection)
            }
        }

        b.retryButton.setOnClickListener { reloadSection() }
    }

    private fun sectionOf(view: View?): Section? =
        navItems.entries.firstOrNull { it.value === view }?.key

    private fun isInRail(view: View?): Boolean = isInside(view, b.rail)

    private fun isInside(view: View?, container: View): Boolean {
        var v: View? = view
        while (v != null) {
            if (v === container) return true
            v = v.parent as? View
        }
        return false
    }

    private fun selectSection(sec: Section) {
        if (sec == section && sectionShown) return
        section = sec
        sectionShown = true
        chipSelectJob?.cancel()
        navItems.forEach { (s, v) -> v.isSelected = s == sec }
        b.searchInput.isVisible = sec == Section.SEARCH
        b.chipBar.isVisible = sec == Section.GENRES || sec == Section.COUNTRIES
        showSection()
    }

    private fun reloadSection() {
        focusContentWhenLoaded = true
        sectionShown = false
        selectSection(section)
    }

    private fun showSection() {
        when (section) {
            Section.FAVORITES -> showFavorites()
            Section.COUNTRIES -> {
                showCountryChips()
                openCountry(currentCountry)
                loadCountries()
            }
            Section.TOP -> loadStations(
                "top", getString(R.string.section_top), getString(R.string.sub_top)
            ) { RadioBrowserApi.top() }
            Section.GENRES -> {
                chipAdapter.submit(Genres.ALL.map { Chip(it.tag, it.label) })
                openGenre(currentGenre)
            }
            Section.SEARCH -> {
                if (lastSearch.isEmpty()) {
                    loadJob?.cancel()
                    setHeader(getString(R.string.section_search), getString(R.string.sub_search))
                    b.grid.adapter = stationAdapter
                    stationAdapter.submit(emptyList())
                    showMessage(getString(R.string.search_hint), retry = false)
                } else {
                    runSearch(lastSearch)
                }
            }
        }
    }

    private fun showFavorites() {
        loadJob?.cancel()
        setHeader(getString(R.string.section_favorites), getString(R.string.sub_favorites))
        b.grid.adapter = stationAdapter
        showList(favorites.all(), getString(R.string.empty_favorites))
    }

    // ---------------------------------------------------------------- barra generi / paesi

    private fun selectedChipKey(): String =
        if (section == Section.GENRES) currentGenre.tag else currentCountry.code

    /** Spostandosi sulla barra le stazioni cambiano dopo una breve pausa (niente richieste a raffica). */
    private fun onChipFocused(chip: Chip) {
        chipSelectJob?.cancel()
        if (chip.key == CountryChips.ALL_KEY || chip.key == selectedChipKey()) return
        chipSelectJob = lifecycleScope.launch {
            delay(300)
            openChip(chip)
        }
    }

    private fun onChipClicked(chip: Chip) {
        chipSelectJob?.cancel()
        if (chip.key == CountryChips.ALL_KEY) {
            openCountryPicker()
            return
        }
        if (chip.key != selectedChipKey()) openChip(chip)
        focusFirstItem()
    }

    private fun openChip(chip: Chip) {
        when (section) {
            Section.GENRES -> Genres.ALL.firstOrNull { it.tag == chip.key }?.let(::openGenre)
            Section.COUNTRIES -> (countries.firstOrNull { it.code == chip.key }
                ?: currentCountry.takeIf { it.code == chip.key })?.let(::openCountry)
            else -> Unit
        }
    }

    private fun openGenre(genre: Genre) {
        currentGenre = genre
        chipAdapter.selectedKey = genre.tag
        loadStations(
            "genre:${genre.tag}",
            getString(R.string.section_genres),
            getString(R.string.sub_genre_detail, genre.label),
        ) { RadioBrowserApi.byTag(genre.tag) }
    }

    private fun openCountry(country: Country) {
        currentCountry = country
        appSettings.country = country.code
        chipAdapter.selectedKey = country.code
        loadStations(
            "country:${country.code}",
            getString(R.string.section_countries),
            getString(R.string.sub_country, country.name),
        ) { RadioBrowserApi.byCountry(country.code) }
    }

    private fun showCountryChips() {
        chipAdapter.submit(CountryChips.build(this, countries, currentCountry))
        chipAdapter.selectedKey = currentCountry.code
    }

    /** Scarica l'elenco dei paesi (una volta al giorno) e aggiorna la barra se non la si sta usando. */
    private fun loadCountries() {
        if (countries.isNotEmpty()) return
        lifecycleScope.launch {
            val list = try {
                RadioBrowserApi.countries()
            } catch (e: Exception) {
                return@launch
            }
            countries = list
            list.firstOrNull { it.code == currentCountry.code }?.let { currentCountry = it }
            if (section == Section.COUNTRIES && !b.chipBar.hasFocus()) showCountryChips()
        }
    }

    private fun openCountryPicker() {
        lifecycleScope.launch {
            val list = countries.ifEmpty {
                try {
                    RadioBrowserApi.countries().also { countries = it }
                } catch (e: Exception) {
                    showToast(R.string.countries_error)
                    return@launch
                }
            }
            countryPicker.show(list)
        }
    }

    private fun focusSelectedChip() {
        val pos = chipAdapter.positionOf(selectedChipKey())
        b.chipBar.scrollToPosition(pos)
        b.chipBar.post { b.chipBar.layoutManager?.findViewByPosition(pos)?.requestFocus() }
    }

    // ---------------------------------------------------------------- caricamento

    private fun loadStations(
        key: String,
        title: String,
        subtitle: String,
        fetch: suspend () -> List<Station>,
    ) {
        loadJob?.cancel()
        setHeader(title, subtitle)
        b.grid.adapter = stationAdapter

        listCache[key]?.let {
            showList(it, getString(R.string.empty_results))
            return
        }

        stationAdapter.submit(emptyList())
        b.emptyState.isVisible = false
        b.loading.isVisible = true

        loadJob = lifecycleScope.launch {
            try {
                val list = fetch()
                listCache[key] = list
                showList(list, getString(R.string.empty_results))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                b.loading.isVisible = false
                showMessage(getString(R.string.error_catalog), retry = true)
            }
        }
    }

    private fun showList(list: List<Station>, emptyText: String) {
        b.loading.isVisible = false
        stationAdapter.submit(list)
        b.grid.scrollToPosition(0)
        if (list.isEmpty()) {
            showMessage(emptyText, retry = false)
        } else {
            b.emptyState.isVisible = false
            b.grid.isVisible = true
            if (focusContentWhenLoaded) focusFirstItem()
        }
        focusContentWhenLoaded = false
    }

    private fun showMessage(text: String, retry: Boolean) {
        b.loading.isVisible = false
        b.emptyText.text = text
        b.retryButton.isVisible = retry
        b.emptyState.isVisible = true
        if (retry && focusContentWhenLoaded) b.retryButton.requestFocus()
        focusContentWhenLoaded = false
    }

    private fun setHeader(title: String, subtitle: String) {
        b.sectionTitle.text = title
        b.sectionSubtitle.text = subtitle
    }

    /** Porta il focus sulla prima card; se la griglia non è ancora disegnata riprova per un istante. */
    private fun focusFirstItem(attempt: Int = 0) {
        b.grid.postDelayed({
            val first = b.grid.layoutManager?.findViewByPosition(0)
            val hasItems = (b.grid.adapter?.itemCount ?: 0) > 0
            when {
                first != null -> first.requestFocus()
                b.retryButton.isVisible && b.emptyState.isVisible -> b.retryButton.requestFocus()
                hasItems && attempt < 5 -> focusFirstItem(attempt + 1)
                else -> focusContentWhenLoaded = true
            }
        }, if (attempt == 0) 0L else 60L)
    }

    // ---------------------------------------------------------------- ricerca

    private fun setupSearch() {
        b.searchInput.setOnEditorActionListener { v, actionId, event ->
            val isEnter = event != null &&
                event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE || isEnter) {
                val query = Safety.cleanText(v.text?.toString(), 60)
                if (query.length < 2) {
                    showToast(R.string.search_too_short)
                } else {
                    hideKeyboard()
                    focusContentWhenLoaded = true
                    runSearch(query)
                }
                true
            } else {
                false
            }
        }
    }

    private fun runSearch(query: String) {
        lastSearch = query
        loadStations(
            "search:" + query.lowercase(Locale.ROOT),
            getString(R.string.section_search),
            getString(R.string.sub_search_results, query),
        ) { RadioBrowserApi.byName(query) }
    }

    private fun showKeyboard() {
        val imm = getSystemService(InputMethodManager::class.java) ?: return
        b.searchInput.post { imm.showSoftInput(b.searchInput, InputMethodManager.SHOW_IMPLICIT) }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(InputMethodManager::class.java) ?: return
        imm.hideSoftInputFromWindow(b.searchInput.windowToken, 0)
    }

    // ---------------------------------------------------------------- riproduzione

    private fun setupPlayerBar() {
        b.playButton.setOnClickListener { togglePlayback() }
        b.favButton.setOnClickListener { currentStation?.let(::toggleFavorite) }
        b.playerStatus.isSelected = true // fa scorrere i titoli lunghi
    }

    private fun play(station: Station) {
        val c = controller
        if (c == null) {
            showToast(R.string.player_not_ready)
            return
        }
        val alreadyPlaying = station.uuid == currentStation?.uuid &&
            c.currentMediaItem?.mediaId == station.uuid && c.playWhenReady && c.playerError == null
        currentStation = station
        favorites.lastStation = station
        bindPlayerStation()
        if (!alreadyPlaying) {
            c.setMediaItem(PlaybackService.mediaItemFor(station))
            c.prepare()
            c.play()
            lifecycleScope.launch { RadioBrowserApi.registerClick(station.uuid) }
        }
        updatePlayerUi()
    }

    private fun togglePlayback() {
        val c = controller ?: return
        val station = currentStation ?: return
        when {
            // Nessuna stazione caricata, oppure errore: riparte da capo
            c.mediaItemCount == 0 || c.playerError != null ||
                c.currentMediaItem?.mediaId != station.uuid -> {
                c.setMediaItem(PlaybackService.mediaItemFor(station))
                c.prepare()
                c.play()
            }
            // È una diretta: "pausa" chiude lo stream, "play" si ricollega al momento attuale
            c.playWhenReady -> {
                c.pause()
                c.stop()
            }
            else -> {
                c.prepare()
                c.play()
            }
        }
    }

    private fun toggleFavorite(station: Station) {
        val nowFavorite = favorites.toggle(station)
        showToast(if (nowFavorite) R.string.favorite_added else R.string.favorite_removed)
        stationAdapter.refreshFavorite(station.uuid)
        updateFavoriteButton()
        if (section == Section.FAVORITES) {
            val hadFocusInGrid = b.grid.hasFocus()
            showFavorites()
            if (hadFocusInGrid) {
                if (favorites.all().isEmpty()) navItems[section]?.requestFocus() else focusFirstItem()
            }
        }
    }

    private fun bindPlayerStation() {
        val station = currentStation
        b.playerStation.text = station?.name ?: getString(R.string.no_station)
        LogoBinder.bind(lifecycleScope, b.playerLogo, b.playerInitials, station)
        b.favButton.isEnabled = station != null
        b.playButton.isEnabled = station != null
        updateFavoriteButton()
    }

    private fun updateFavoriteButton() {
        val fav = currentStation?.let { favorites.isFavorite(it.uuid) } == true
        b.favButton.setImageResource(if (fav) R.drawable.ic_star else R.drawable.ic_star_border)
        b.favButton.contentDescription = getString(
            if (fav) R.string.cd_remove_favorite else R.string.cd_add_favorite
        )
    }

    private fun updatePlayerUi() {
        // Si considera il player solo se sta gestendo la stazione mostrata nella barra
        val stationId = currentStation?.uuid
        val c = controller?.takeIf { stationId != null && it.currentMediaItem?.mediaId == stationId }
        val error = c?.playerError != null
        val buffering = c != null && c.playbackState == Player.STATE_BUFFERING && c.playWhenReady
        val playing = c?.isPlaying == true
        val active = c != null && c.playWhenReady && !error

        b.playButton.setImageResource(if (active) R.drawable.ic_pause else R.drawable.ic_play)
        b.playButton.contentDescription = getString(if (active) R.string.cd_pause else R.string.cd_play)

        val songTitle = if (playing) {
            Safety.cleanText(c?.mediaMetadata?.title?.toString(), 120)
        } else {
            ""
        }
        b.playerStatus.text = when {
            currentStation == null -> getString(R.string.status_choose)
            error -> getString(R.string.status_error)
            buffering -> getString(R.string.status_buffering)
            playing && songTitle.isNotEmpty() -> songTitle
            playing -> getString(R.string.status_live)
            else -> getString(R.string.status_paused)
        }

        val dotColor = when {
            error -> R.color.error
            buffering -> R.color.warning
            playing -> R.color.accent
            else -> R.color.text_tertiary
        }
        b.liveDot.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, dotColor))
    }

    // ---------------------------------------------------------------- tasto Indietro

    private fun setupBackHandling() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    (section == Section.GENRES || section == Section.COUNTRIES) && !isInRail(currentFocus) &&
                        !isInside(currentFocus, b.chipBar) -> focusSelectedChip()
                    !isInRail(currentFocus) -> navItems[section]?.requestFocus()
                    else -> {
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastBackPress < 2_000) {
                            controller?.run {
                                stop()
                                clearMediaItems()
                            }
                            finish()
                        } else {
                            lastBackPress = now
                            showToast(R.string.press_back_again)
                        }
                    }
                }
            }
        })
    }

    private fun showToast(@StringRes text: Int) {
        toast?.cancel()
        toast = Toast.makeText(this, text, Toast.LENGTH_SHORT).also { it.show() }
    }
}
