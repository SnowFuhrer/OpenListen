package app.openlisten

import android.content.Context
import android.content.Intent
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun RecordingsScreen(app: OpenListenApp, player: PlayerConnection) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val exports by app.recording.exports.collectAsState()
    val saves by app.split.saves.collectAsState()
    var refresh by remember { mutableIntStateOf(0) }
    var folders by remember { mutableStateOf<List<RecordingFolder>?>(null) }
    var toDelete by remember { mutableStateOf<SavedRecording?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }

    // Files can also be deleted in other apps.
    LifecycleResumeEffect(Unit) {
        refresh++
        onPauseOrDispose {}
    }
    LaunchedEffect(exports, saves, refresh) {
        folders = withContext(Dispatchers.IO) { app.library.load() }
    }

    val loaded = folders ?: return
    if (loaded.isEmpty()) {
        Text(
            "No recordings yet. Open a stream in the Listen tab and press Record. " +
                "Finished recordings show up here, with a folder for each stream.",
            Modifier.fillMaxSize().padding(20.dp),
        )
        return
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp)) {
        notice?.let { item { Text(it) } }
        for (folder in loaded) {
            item(folder.alias ?: "") {
                Text(
                    folder.alias ?: "Earlier recordings",
                    Modifier.padding(top = 12.dp),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            items(folder.recordings, { it.uri.toString() }) { recording ->
                val id = recording.uri.toString()
                val current = player.ui?.takeIf { it.id == id }
                RecordingRow(
                    recording,
                    isPlaying = current?.playWhenReady == true,
                    onPlay = {
                        if (current != null) player.togglePlay()
                        else player.play(id, "${recording.name}, ${recording.date()}", recording.uri)
                    },
                    onShare = { share(context, recording) },
                    onDelete = { toDelete = recording },
                )
            }
        }
    }

    toDelete?.let { recording ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text("Delete this recording?") },
            text = { Text("${recording.name}, ${recording.date()}. This can't be undone.") },
            confirmButton = {
                TextButton({
                    toDelete = null
                    if (player.ui?.id == recording.uri.toString()) player.close()
                    scope.launch {
                        notice = try {
                            withContext(Dispatchers.IO) { app.library.delete(recording.uri) }
                            null
                        } catch (e: SecurityException) {
                            "Android didn't allow deleting that file. Use a file manager instead."
                        }
                        refresh++
                    }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton({ toDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun RecordingRow(
    recording: SavedRecording,
    isPlaying: Boolean,
    onPlay: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    Column(Modifier.padding(top = 8.dp)) {
        Text(recording.name)
        Text(
            listOf(
                recording.date(),
                DateUtils.formatElapsedTime(recording.durationMs / 1_000),
                Formatter.formatShortFileSize(context, recording.sizeBytes),
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
        )
        Row {
            TextButton(onPlay) { Text(if (isPlaying) "Pause" else "Play") }
            TextButton(onShare) { Text("Share") }
            TextButton(onDelete) { Text("Delete") }
        }
    }
}

fun SavedRecording.date(): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withZone(ZoneId.systemDefault())
        .format(startedAt)

private fun share(context: Context, recording: SavedRecording) {
    val send = Intent(Intent.ACTION_SEND)
        .setType("audio/mpeg")
        .putExtra(Intent.EXTRA_STREAM, recording.uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, null))
}
