package app.openlisten

import android.content.ComponentName
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import java.util.concurrent.ExecutionException

data class PlayerUi(
    /** The stream's alias, or the address of a saved recording. */
    val id: String,
    val name: String,
    val label: String,
    val playWhenReady: Boolean,
)

private fun Player.toUi(): PlayerUi? {
    val item = currentMediaItem ?: return null
    val isRecording = item.mediaId.startsWith("content:")
    val ended = playbackState == Player.STATE_ENDED
    return PlayerUi(
        id = item.mediaId,
        name = item.mediaMetadata.title?.toString() ?: item.mediaId,
        label = when {
            isRecording && playerError != null -> "Couldn't play this recording"
            isRecording && ended -> "Finished"
            playerError != null || ended -> "Reconnecting…"
            playbackState == Player.STATE_BUFFERING -> "Connecting…"
            isPlaying -> "Playing"
            else -> "Paused"
        },
        playWhenReady = playWhenReady && !(isRecording && (ended || playerError != null)),
    )
}

/** The screen's link to [PlaybackService]. */
class PlayerConnection {
    var controller by mutableStateOf<MediaController?>(null)
    var ui by mutableStateOf<PlayerUi?>(null)
    var failed by mutableStateOf(false)

    fun play(id: String, name: String, uri: Uri, startMs: Long = 0) {
        val player = controller ?: return
        player.setMediaItem(
            MediaItem.Builder()
                .setMediaId(id)
                .setMediaMetadata(MediaMetadata.Builder().setTitle(name).build())
                .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
                .build(),
            startMs,
        )
        player.prepare()
        player.play()
    }

    fun togglePlay() {
        val player = controller ?: return
        if (ui?.playWhenReady == true) {
            player.pause()
        } else {
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            player.prepare()
            player.play()
        }
    }

    fun close() {
        controller?.stop()
        controller?.clearMediaItems()
    }
}

@Composable
fun rememberPlayerConnection(): PlayerConnection {
    val context = LocalContext.current
    val connection = remember { PlayerConnection() }
    DisposableEffect(Unit) {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener({
            if (!future.isCancelled) {
                try {
                    val controller = future.get()
                    controller.addListener(object : Player.Listener {
                        override fun onEvents(player: Player, events: Player.Events) {
                            connection.ui = player.toUi()
                        }
                    })
                    connection.controller = controller
                    connection.ui = controller.toUi()
                } catch (e: ExecutionException) {
                    connection.failed = true
                }
            }
        }, context.mainExecutor)
        onDispose { MediaController.releaseFuture(future) }
    }
    return connection
}

/** Pinned to the bottom, so no description can push it off the screen. */
@Composable
fun PlayerBar(player: PlayerConnection, captions: Captions) {
    if (player.failed) Text("Couldn't start the player", Modifier.padding(20.dp))
    val ui = player.ui ?: return
    Surface(tonalElevation = 3.dp) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
            Arrangement.spacedBy(8.dp),
            Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    ui.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(ui.label, style = MaterialTheme.typography.bodySmall)
            }
            CaptionButton(captions)
            Button(player::togglePlay) { Text(if (ui.playWhenReady) "Pause" else "Play") }
            TextButton(player::close) { Text("Close") }
        }
    }
}
