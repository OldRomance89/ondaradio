package it.ondaradio.tv

import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Servizio di riproduzione: tiene viva la radio con lo screensaver attivo e gestisce
 * i tasti multimediali. Premendo Home la riproduzione viene fermata da MainActivity.
 * Il servizio non è esportato e accetta solo URL http/https validati.
 */
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()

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

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(httpFactory))
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        mediaSession = MediaSession.Builder(this, player)
            .setCallback(SessionCallback())
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        super.onDestroy()
    }

    private class SessionCallback : MediaSession.Callback {
        /** Ricostruisce ogni elemento dalla sua URI dopo averla validata. */
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            val safe = mediaItems.mapNotNull { item ->
                val uri = item.requestMetadata.mediaUri ?: item.localConfiguration?.uri
                if (uri == null || !Safety.isAllowedStreamUrl(uri.toString())) {
                    null
                } else {
                    val hls = item.requestMetadata.extras?.getBoolean(EXTRA_HLS, false) == true
                    item.buildUpon()
                        .setUri(uri)
                        .setMimeType(if (hls) MimeTypes.APPLICATION_M3U8 else null)
                        .build()
                }
            }.toMutableList()

            return if (safe.isEmpty()) {
                Futures.immediateFailedFuture<MutableList<MediaItem>>(
                    IllegalArgumentException("URL non consentito")
                )
            } else {
                Futures.immediateFuture<MutableList<MediaItem>>(safe)
            }
        }
    }

    companion object {
        const val EXTRA_HLS = "it.ondaradio.tv.EXTRA_HLS"
    }
}
