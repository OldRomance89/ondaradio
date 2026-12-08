package it.ondaradio.tv

import android.Manifest
import android.content.ComponentName
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.common.util.concurrent.ListenableFuture
import it.ondaradio.tv.databinding.ActivityPhoneBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Interfaccia per telefono e tablet. Stessi dati, preferiti e player della versione TV;
 * qui la radio continua in sottofondo con Home (con la notifica) e si ferma chiudendo l'app
 * (tasto Indietro o chiusura dalle app recenti).
 */
class PhoneActivity : ComponentActivity() {

    private enum class Section { FAVORITES, COUNTRIES, TOP, GENRES, SEARCH }

    private lateinit var b: ActivityPhoneBinding
    private lateinit var favorites: FavoritesStore
    private lateinit var stationAdapter: StationAdapter
    private lateinit var chipAdapter: ChipAdapter
    private lateinit var appSettings: AppSettings
    private lateinit var countryPicker: CountryPicker
    private lateinit var navItems: Map<Section, TextView>

    private var section: Section? = null
    private var currentGenre: Genre = Genres.ALL.first()
    private var currentCountry: Country = Country.ITALY
    private var countries: List<Country> = emptyList()
    private var lastSearch = ""
    private var loadJob: Job? = null
    private val listCache = HashMap<String, List<Station>>()

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var currentStation: Station? = null
    private var toast: Toast? = null
    private var notificationAsked = false
    private lateinit var settingsUi: SettingsUi

    // Serve solo a mostrare i comandi nella notifica (Android 13+); la radio suona comunque.
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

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
        b = ActivityPhoneBinding.inflate(layoutInflater)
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
        countryPicker = CountryPicker(this, television = false) { picked ->
            openCountry(picked)
            showCountryChips()
        }
        chipAdapter = ChipAdapter(onFocused = { }, onClick = ::onChipClicked)
        b.chipBar.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        b.chipBar.adapter = chipAdapter
        b.chipBar.itemAnimator = null
        b.grid.layoutManager = GridLayoutManager(this, spanCount())
        b.grid.adapter = stationAdapter
        b.grid.itemAnimator = null
        b.grid.setHasFixedSize(true)

        settingsUi = SettingsUi(this)
        b.settingsButton.setOnClickListener { settingsUi.show() }
        navItems.forEach { (sec, view) -> view.setOnClickListener { selectSection(sec) } }
        b.retryButton.setOnClickListener { reloadSection() }
        b.searchButton.setOnClickListener { submitSearch() }
        b.searchInput.setOnEditorActionListener { _, actionId, event ->
            val isEnter = event != null &&
                event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || isEnter) {
                submitSearch()
                true
            } else {
                false
            }
        }
        b.playButton.setOnClickListener { togglePlayback() }
        b.favButton.setOnClickListener { currentStation?.let(::toggleFavorite) }
        b.playerStatus.isSelected = true // fa scorrere i titoli lunghi

        // Indietro = chiudi l'app: la radio si ferma. Home invece la lascia suonare in sottofondo.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                controller?.run {
                    pause()
                    stop()
                    clearMediaItems()
                }
                finish()
            }
        })

        currentStation = favorites.lastStation
        bindPlayerStation()
        updatePlayerUi()
        selectSection(if (favorites.all().isNotEmpty()) Section.FAVORITES else Section.COUNTRIES)
        settingsUi.checkOnStart()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        (b.grid.layoutManager as? GridLayoutManager)?.spanCount = spanCount()
    }

    /** 2 colonne sul telefono in verticale, di più in orizzontale e sui tablet. */
    private fun spanCount(): Int = (resources.configuration.screenWidthDp / 170).coerceIn(2, 6)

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

    override fun onStop() {
        controller?.removeListener(playerListener)
        controller = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        super.onStop()
    }

    // ---------------------------------------------------------------- sezioni

    private fun selectSection(sec: Section) {
        if (sec == section) {
            b.grid.smoothScrollToPosition(0)
            return
        }
        section = sec
        navItems.forEach { (s, v) -> v.isSelected = s == sec }
        b.searchRow.isVisible = sec == Section.SEARCH
        b.chipBar.isVisible = sec == Section.GENRES || sec == Section.COUNTRIES
        if (sec != Section.SEARCH) hideKeyboard()

        when (sec) {
            Section.FAVORITES -> showFavorites()
            Section.COUNTRIES -> {
                showCountryChips()
                openCountry(currentCountry)
                loadCountries()
            }
            Section.TOP -> loadStations("top", R.string.section_top, getString(R.string.sub_top)) {
                RadioBrowserApi.top()
            }
            Section.GENRES -> {
                chipAdapter.submit(Genres.ALL.map { Chip(it.tag, it.label) })
                openGenre(currentGenre)
            }
            Section.SEARCH -> if (lastSearch.isEmpty()) {
                loadJob?.cancel()
                setHeader(R.string.section_search, getString(R.string.sub_search))
                stationAdapter.submit(emptyList())
                showMessage(getString(R.string.search_hint_phone), retry = false)
            } else {
                runSearch(lastSearch)
            }
        }
    }

    private fun reloadSection() {
        val sec = section ?: return
        section = null
        selectSection(sec)
    }

    private fun showFavorites() {
        loadJob?.cancel()
        setHeader(R.string.section_favorites, getString(R.string.sub_favorites_phone))
        showList(favorites.all(), getString(R.string.empty_favorites_phone))
    }

    private fun onChipClicked(chip: Chip) {
        when {
            chip.key == CountryChips.ALL_KEY -> openCountryPicker()
            section == Section.GENRES -> Genres.ALL.firstOrNull { it.tag == chip.key }?.let(::openGenre)
            section == Section.COUNTRIES -> (countries.firstOrNull { it.code == chip.key }
                ?: currentCountry.takeIf { it.code == chip.key })?.let(::openCountry)
        }
    }

    private fun openCountry(country: Country) {
        currentCountry = country
        appSettings.country = country.code
        chipAdapter.selectedKey = country.code
        b.chipBar.smoothScrollToPosition(chipAdapter.positionOf(country.code))
        loadStations("country:${country.code}", R.string.section_countries, getString(R.string.sub_country, country.name)) {
            RadioBrowserApi.byCountry(country.code)
        }
    }

    private fun showCountryChips() {
        chipAdapter.submit(CountryChips.build(this, countries, currentCountry))
        chipAdapter.selectedKey = currentCountry.code
    }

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
            if (section == Section.COUNTRIES) showCountryChips()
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

    private fun openGenre(genre: Genre) {
        currentGenre = genre
        chipAdapter.selectedKey = genre.tag
        b.chipBar.smoothScrollToPosition(chipAdapter.positionOf(genre.tag))
        loadStations("genre:${genre.tag}", R.string.section_genres, getString(R.string.sub_genre_detail, genre.label)) {
            RadioBrowserApi.byTag(genre.tag)
        }
    }

    private fun submitSearch() {
        val query = Safety.cleanText(b.searchInput.text?.toString(), 60)
        if (query.length < 2) {
            showToast(R.string.search_too_short)
            return
        }
        hideKeyboard()
        runSearch(query)
    }

    private fun runSearch(query: String) {
        lastSearch = query
        loadStations(
            "search:" + query.lowercase(Locale.ROOT),
            R.string.section_search,
            getString(R.string.sub_search_results, query),
        ) { RadioBrowserApi.byName(query) }
    }

    // ---------------------------------------------------------------- caricamento

    private fun loadStations(
        key: String,
        @StringRes title: Int,
        subtitle: String,
        fetch: suspend () -> List<Station>,
    ) {
        loadJob?.cancel()
        setHeader(title, subtitle)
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
                showMessage(getString(R.string.error_catalog), retry = true)
            }
        }
    }

    private fun showList(list: List<Station>, emptyText: String) {
        b.loading.isVisible = false
        stationAdapter.submit(list)
        b.grid.scrollToPosition(0)
        if (list.isEmpty()) showMessage(emptyText, retry = false) else b.emptyState.isVisible = false
    }

    private fun showMessage(text: String, retry: Boolean) {
        b.loading.isVisible = false
        b.emptyText.text = text
        b.retryButton.isVisible = retry
        b.emptyState.isVisible = true
    }

    private fun setHeader(@StringRes title: Int, subtitle: String) {
        b.sectionTitle.setText(title)
        b.sectionSubtitle.text = subtitle
    }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(b.searchInput.windowToken, 0)
        b.searchInput.clearFocus()
    }

    // ---------------------------------------------------------------- riproduzione

    private fun play(station: Station) {
        val c = controller
        if (c == null) {
            showToast(R.string.player_not_ready)
            return
        }
        askNotificationPermissionOnce()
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

    private fun askNotificationPermissionOnce() {
        if (notificationAsked || Build.VERSION.SDK_INT < 33) return
        notificationAsked = true
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun togglePlayback() {
        val c = controller ?: return
        val station = currentStation ?: return
        when {
            c.mediaItemCount == 0 || c.playerError != null ||
                c.currentMediaItem?.mediaId != station.uuid -> play(station)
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
        if (section == Section.FAVORITES) showFavorites()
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
        b.favButton.contentDescription = getString(if (fav) R.string.cd_remove_favorite else R.string.cd_add_favorite)
    }

    private fun updatePlayerUi() {
        val stationId = currentStation?.uuid
        val c = controller?.takeIf { stationId != null && it.currentMediaItem?.mediaId == stationId }
        val error = c?.playerError != null
        val buffering = c != null && c.playbackState == Player.STATE_BUFFERING && c.playWhenReady
        val playing = c?.isPlaying == true
        val active = c != null && c.playWhenReady && !error

        b.playButton.setImageResource(if (active) R.drawable.ic_pause else R.drawable.ic_play)
        b.playButton.contentDescription = getString(if (active) R.string.cd_pause else R.string.cd_play)

        val songTitle = if (playing) Safety.cleanText(c?.mediaMetadata?.title?.toString(), 120) else ""
        b.playerStatus.text = when {
            currentStation == null -> getString(R.string.status_choose_phone)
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

    private fun showToast(@StringRes text: Int) {
        toast?.cancel()
        toast = Toast.makeText(this, text, Toast.LENGTH_SHORT).also { it.show() }
    }
}
