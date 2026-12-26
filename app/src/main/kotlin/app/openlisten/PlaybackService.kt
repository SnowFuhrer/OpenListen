package app.openlisten

import android.app.PendingIntent
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import app.openlisten.core.ListenToChurchSource
import app.openlisten.core.ReconnectPolicy
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Plays one live stream or saved recording, also while the app is in the background. */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val policy = ReconnectPolicy()
    private val app get() = application as OpenListenApp

    private lateinit var player: ExoPlayer
    private lateinit var session: MediaSession
    private lateinit var wakeLock: PowerManager.WakeLock
    private var reconnect: Job? = null
    private var currentId: String? = null

    override fun onCreate() {
        super.onCreate()
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenListen:reconnect")
            .apply { setReferenceCounted(false) }

        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(ListenToChurchSource.USER_AGENT)
        val dataSources = DefaultDataSource.Factory(this, http) // adds local files
        val audio = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()
        player = ExoPlayer.Builder(this, CaptionedRenderers(this, app.captions))
            .setMediaSourceFactory(ProgressiveMediaSource.Factory(dataSources))
            .setAudioAttributes(audio, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.addListener(playerListener)

        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        session = MediaSession.Builder(this, player)
            .setCallback(sessionCallback)
            .setSessionActivity(openApp)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession = session

    override fun onDestroy() {
        scope.cancel()
        session.release()
        player.release()
        wakeLock.release()
        super.onDestroy()
    }

    private val sessionCallback = object : MediaSession.Callback {
        // Other apps can connect to this service, so only accept the site's own audio,
        // and saved recordings from this app itself.
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            val resolved = mediaItems.mapNotNull { item ->
                item.requestMetadata.mediaUri
                    ?.takeIf {
                        if (it.isLocal) controller.uid == Process.myUid()
                        else app.source.isAudioUrl(it.toString())
                    }
                    ?.let { item.buildUpon().setUri(it).build() }
            }
            return Futures.immediateFuture(resolved.toMutableList())
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (mediaItem?.mediaId == currentId) return // our own reconnect
            currentId = mediaItem?.mediaId
            app.captions.clear()
            reconnect?.cancel()
            policy.onHealthy()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) policy.onHealthy()
        }

        override fun onPlayerError(error: PlaybackException) = handleDrop()

        override fun onPlaybackStateChanged(playbackState: Int) {
            // A live stream only "ends" when the server closes the connection.
            if (playbackState == Player.STATE_ENDED && player.mediaItemCount > 0) handleDrop()
        }
    }

    private fun handleDrop() {
        val item = player.currentMediaItem ?: return
        if (item.localConfiguration?.uri?.isLocal == true) return // a recording just ends
        if (reconnect?.isActive == true) return
        wakeLock.acquire(60_000)
        reconnect = scope.launch {
            try {
                val status = withContext(Dispatchers.IO) { app.source.status(item.mediaId) }
                when (val next = policy.onDropped(status, SystemClock.elapsedRealtime())) {
                    is ReconnectPolicy.Decision.RetryIn -> {
                        delay(next.delayMs)
                        player.setMediaItem(item)
                        player.prepare()
                    }
                    ReconnectPolicy.Decision.GiveUp -> {
                        player.stop()
                        player.clearMediaItems()
                    }
                }
            } finally {
                wakeLock.release()
            }
        }
    }

    private val Uri.isLocal
        get() = scheme == ContentResolver.SCHEME_CONTENT && authority == MediaStore.AUTHORITY
}
