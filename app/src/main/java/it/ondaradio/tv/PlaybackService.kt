package it.ondaradio.tv

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Servizio di riproduzione e "libreria" per Android Auto.
 *
 * - Telefono: la radio continua in sottofondo con la notifica; si ferma chiudendo l'app.
 * - TV: MainActivity la ferma quando si preme Home.
 * - Android Auto: elenco di Preferiti, Italia, Più ascoltate e Generi, ricerca vocale.
 * - Volume uniforme (AutoGain) e risparmio dati (stessa radio a bitrate più basso su rete a consumo).
 *
 * Il servizio deve essere esportato perché Android Auto possa collegarsi, quindi accetta
 * solo controller fidati (l'app stessa, sistema, Android Auto, Assistente) e ogni URL
 * viene rivalidato prima della riproduzione.
 */
class PlaybackService : MediaLibraryService() {

    private var session: MediaLibrarySession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var favorites: FavoritesStore
    private lateinit var settings: AppSettings
    private val agc = AutoGain()
    private val settingsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == AppSettings.KEY_NORMALIZE) agc.enabled = settings.normalize
    }

    /** Stazioni mostrate nelle liste, per riprodurle quando Android Auto chiede solo l'id. */
    private val known = ConcurrentHashMap<String, Station>()
    private val searchResults = ConcurrentHashMap<String, List<Station>>()

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        favorites = FavoritesStore(this)
        settings = AppSettings(this)
        agc.enabled = settings.normalize
        settings.onChange(settingsListener)

        // Solo sorgenti HTTP(S): niente file locali o content:// anche se qualcuno ci provasse.
        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent("OndaRadio/${BuildConfig.VERSION_NAME}")
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(15_000)
            .setAllowCrossProtocolRedirects(true)

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        // Volume uniforme: il nostro processore audio entra nella catena di ExoPlayer
        val loudness = LoudnessProcessor(agc)
        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf<AudioProcessor>(loudness))
                .build()
        }

        val player = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(httpFactory))
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        // Toccando la notifica (telefono) si torna all'app
        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            Intent(this, RouterActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaLibrarySession.Builder(this, player, LibraryCallback())
            .setSessionActivity(sessionActivity)
            .build()

        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this).build().apply {
                setSmallIcon(R.drawable.ic_radio)
            }
        )
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    /** App chiusa dalle app recenti: la radio si ferma, tranne se è collegata all'auto. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val s = session
        val inCar = s != null && s.connectedControllers.any {
            s.isAutoCompanionController(it) || s.isAutomotiveController(it)
        }
        if (!inCar) {
            s?.player?.run {
                pause()
                stop()
                clearMediaItems()
            }
            stopSelf()
        }
    }

    override fun onDestroy() {
        settings.removeOnChange(settingsListener)
        scope.cancel()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------ elementi della libreria

    private fun folder(id: String, title: String): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_RADIO_STATIONS)
                    .build()
            )
            .build()

    /** Stazione nelle liste di Android Auto (l'indirizzo dello stream non viene esposto). */
    private fun listed(station: Station): MediaItem {
        known[station.uuid] = station
        return MediaItem.Builder()
            .setMediaId(station.uuid)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(station.name)
                    .setArtist(station.subtitle)
                    .setArtworkUri(station.faviconUrl?.let(Uri::parse))
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
                    .build()
            )
            .build()
    }

    private fun paged(items: List<MediaItem>, page: Int, pageSize: Int): List<MediaItem> {
        if (pageSize <= 0 || pageSize == Int.MAX_VALUE) return items
        val from = page.toLong() * pageSize
        if (from >= items.size) return emptyList()
        return items.drop(from.toInt()).take(pageSize)
    }

    private suspend fun childrenOf(parentId: String): List<MediaItem>? = when {
        parentId == ROOT -> listOf(
            folder(FAVORITES, getString(R.string.section_favorites)),
            folder(ITALY, getString(R.string.section_italy)),
            folder(TOP, getString(R.string.section_top)),
            folder(GENRES, getString(R.string.section_genres)),
            folder(COUNTRIES, getString(R.string.section_countries)),
        )
        parentId == FAVORITES -> favorites.all().map(::listed)
        parentId == ITALY -> RadioBrowserApi.italy().take(MAX_ITEMS).map(::listed)
        parentId == TOP -> RadioBrowserApi.top().take(MAX_ITEMS).map(::listed)
        parentId == GENRES -> Genres.ALL.map { folder(GENRE_PREFIX + it.tag, it.label) }
        parentId == COUNTRIES -> {
            val list = RadioBrowserApi.countries()
            val italy = list.firstOrNull { it.code == "IT" } ?: Country.ITALY
            (listOf(italy) + list.filter { it.code != "IT" }.take(29))
                .map { folder(COUNTRY_PREFIX + it.code, "${it.flag}  ${it.name}") }
        }
        parentId.startsWith(COUNTRY_PREFIX) -> {
            val code = parentId.removePrefix(COUNTRY_PREFIX)
            if (Regex("^[A-Z]{2}$").matches(code)) RadioBrowserApi.byCountry(code).take(MAX_ITEMS).map(::listed) else null
        }
        parentId.startsWith(GENRE_PREFIX) -> Genres.ALL
            .firstOrNull { GENRE_PREFIX + it.tag == parentId }
            ?.let { genre -> RadioBrowserApi.byTag(genre.tag).take(MAX_ITEMS).map(::listed) }
        else -> null
    }

    /** Trasforma una richiesta di riproduzione in un elemento sicuro e riproducibile. */
    private suspend fun resolve(item: MediaItem): MediaItem? {
        // 1) Dall'app: la stazione viaggia nei metadati della richiesta e viene rivalidata
        val fromApp = item.requestMetadata.extras?.getString(EXTRA_STATION)?.let { raw ->
            try {
                Station.fromJson(JSONObject(raw))
            } catch (e: Exception) {
                null
            }
        }
        if (fromApp != null) return playbackItem(fromApp)

        // URI esplicito senza dati della stazione: rivalidato
        val uri = item.requestMetadata.mediaUri ?: item.localConfiguration?.uri
        if (uri != null) {
            if (!Safety.isAllowedStreamUrl(uri.toString())) return null
            val hls = item.requestMetadata.extras?.getBoolean(EXTRA_HLS, false) == true
            return item.buildUpon()
                .setUri(uri)
                .setMimeType(if (hls) MimeTypes.APPLICATION_M3U8 else null)
                .build()
        }
        // 2) Da Android Auto: solo l'id di una stazione già mostrata o dei preferiti
        val byId = known[item.mediaId] ?: favorites.all().firstOrNull { it.uuid == item.mediaId }
        if (byId != null) return playbackItem(byId)

        // 3) Comando vocale ("Ok Google, metti Radio Deejay su Onda Radio")
        val query = Safety.cleanText(item.requestMetadata.searchQuery?.toString(), 60)
        val station = if (query.length >= 2) {
            try {
                RadioBrowserApi.byName(query).firstOrNull()
            } catch (e: Exception) {
                null
            }
        } else {
            favorites.lastStation ?: favorites.all().firstOrNull()
        }
        return station?.let { playbackItem(it) }
    }

    /**
     * Elemento pronto per il player. Con il risparmio dati attivo usa, se esiste, la stessa radio
     * a qualità più bassa: id e metadati restano quelli della stazione scelta.
     */
    private suspend fun playbackItem(station: Station): MediaItem {
        known[station.uuid] = station
        favorites.lastStation = station

        val saver = settings.dataSaverActive()
        val source = if (saver && (station.bitrate == 0 || station.bitrate > AppSettings.SAVER_MAX_KBPS)) {
            try {
                withTimeoutOrNull(4_000) { RadioBrowserApi.lighterVariant(station, AppSettings.SAVER_MAX_KBPS) }
            } catch (e: Exception) {
                null
            } ?: station
        } else {
            station
        }
        // Per gli stream HLS a più qualità limita direttamente il bitrate
        session?.player?.let { p ->
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                .setMaxAudioBitrate(if (saver) AppSettings.SAVER_MAX_KBPS * 1000 else Int.MAX_VALUE)
                .build()
        }
        val uri = Uri.parse(source.streamUrl)
        return mediaItemFor(station).buildUpon()
            .setUri(uri)
            .setMimeType(if (source.isHls) MimeTypes.APPLICATION_M3U8 else null)
            .build()
    }

    // ------------------------------------------------------------------ callback della sessione

    private inner class LibraryCallback : MediaLibrarySession.Callback {

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val trusted = controller.packageName == packageName ||
                session.isMediaNotificationController(controller) ||
                session.isAutoCompanionController(controller) ||
                session.isAutomotiveController(controller) ||
                controller.packageName in TRUSTED_PACKAGES
            return if (trusted) super.onConnect(session, controller) else MediaSession.ConnectionResult.reject()
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(folder(ROOT, getString(R.string.app_name)), params))

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
            val children = try {
                childrenOf(parentId)
            } catch (e: Exception) {
                return@future LibraryResult.ofError<ImmutableList<MediaItem>>(LibraryResult.RESULT_ERROR_IO)
            }
            if (children == null) {
                LibraryResult.ofError<ImmutableList<MediaItem>>(LibraryResult.RESULT_ERROR_BAD_VALUE)
            } else {
                LibraryResult.ofItemList(paged(children, page, pageSize), params)
            }
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val station = known[mediaId]
            val result: LibraryResult<MediaItem> = if (station != null) {
                LibraryResult.ofItem(listed(station), null)
            } else {
                LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
            }
            return Futures.immediateFuture(result)
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> {
            val clean = Safety.cleanText(query, 60)
            if (clean.length < 2) {
                return Futures.immediateFuture(LibraryResult.ofError<Void>(LibraryResult.RESULT_ERROR_BAD_VALUE))
            }
            scope.launch {
                val results = try {
                    RadioBrowserApi.byName(clean).take(MAX_ITEMS)
                } catch (e: Exception) {
                    emptyList()
                }
                searchResults[query] = results
                session.notifySearchResultChanged(browser, query, results.size, params)
            }
            return Futures.immediateFuture(LibraryResult.ofVoid())
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
            val results = searchResults[query] ?: try {
                RadioBrowserApi.byName(Safety.cleanText(query, 60)).take(MAX_ITEMS)
            } catch (e: Exception) {
                emptyList()
            }
            LibraryResult.ofItemList(paged(results.map(::listed), page, pageSize), params)
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = scope.future {
            val resolved = mediaItems.mapNotNull { resolve(it) }.toMutableList()
            if (resolved.isEmpty()) throw IllegalArgumentException("Stazione non disponibile")
            resolved
        }

        /** "Riprendi" da Android Auto o dai controlli di sistema: riparte l'ultima stazione. */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val station = favorites.lastStation
                ?: return Futures.immediateFailedFuture<MediaSession.MediaItemsWithStartPosition>(
                    UnsupportedOperationException("Nessuna stazione recente")
                )
            return scope.future {
                MediaSession.MediaItemsWithStartPosition(listOf(playbackItem(station)), 0, C.TIME_UNSET)
            }
        }
    }

    companion object {
        const val EXTRA_HLS = "it.ondaradio.tv.EXTRA_HLS"
        const val EXTRA_STATION = "it.ondaradio.tv.EXTRA_STATION"

        private const val ROOT = "root"
        private const val FAVORITES = "favorites"
        private const val ITALY = "italy"
        private const val TOP = "top"
        private const val GENRES = "genres"
        private const val GENRE_PREFIX = "genre:"
        private const val COUNTRIES = "countries"
        private const val COUNTRY_PREFIX = "country:"
        private const val MAX_ITEMS = 100

        /** Controller di sistema fidati, oltre a quelli riconosciuti direttamente da Media3. */
        private val TRUSTED_PACKAGES = setOf(
            "com.android.systemui",
            "com.google.android.projection.gearhead", // Android Auto
            "com.google.android.googlequicksearchbox", // Assistente Google
            "com.google.android.carassistant",
            "com.android.bluetooth",
            "android.media.session.MediaController", // controller di sistema senza nome di pacchetto
        )

        /** Elemento da passare al player: l'URI viaggia nei RequestMetadata e viene rivalidato dal servizio. */
        fun mediaItemFor(station: Station): MediaItem {
            val uri = Uri.parse(station.streamUrl)
            val extras = Bundle().apply {
                putBoolean(EXTRA_HLS, station.isHls)
                putString(EXTRA_STATION, station.toJson().toString())
            }
            val metadata = MediaMetadata.Builder()
                .setArtist(station.name)
                .setArtworkUri(station.faviconUrl?.let(Uri::parse))
                .build()
            return MediaItem.Builder()
                .setMediaId(station.uuid)
                .setUri(uri)
                .setRequestMetadata(
                    MediaItem.RequestMetadata.Builder()
                        .setMediaUri(uri)
                        .setExtras(extras)
                        .build()
                )
                .setMediaMetadata(metadata)
                .build()
        }
    }
}
