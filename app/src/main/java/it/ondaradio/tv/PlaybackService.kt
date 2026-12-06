package it.ondaradio.tv

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Servizio di riproduzione. Sul telefono la radio continua in sottofondo con la notifica;
 * sulla TV MainActivity la ferma quando si preme Home.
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

        // Toccando la notifica (telefono) si torna all'app
        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            Intent(this, RouterActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        mediaSession = MediaSession.Builder(this, player)
            .setCallback(SessionCallback())
            .setSessionActivity(sessionActivity)
            .build()

        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this).build().apply {
                setSmallIcon(R.drawable.ic_radio)
            }
        )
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

        /** Elemento da passare al player: l'URI viaggia nei RequestMetadata e viene rivalidato dal servizio. */
        fun mediaItemFor(station: Station): MediaItem {
            val uri = Uri.parse(station.streamUrl)
            val extras = Bundle().apply { putBoolean(EXTRA_HLS, station.isHls) }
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
