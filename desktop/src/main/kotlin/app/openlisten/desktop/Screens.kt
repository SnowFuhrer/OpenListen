package app.openlisten.desktop

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.openlisten.core.LiveRecording
import app.openlisten.core.SearchHit
import app.openlisten.core.SearchResult
import app.openlisten.core.UpdateCheck.Result
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ScrollingPage(content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll).padding(20.dp),
            Arrangement.spacedBy(12.dp),
            content = content,
        )
        VerticalScrollbar(
            rememberScrollbarAdapter(scroll), Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
        )
    }
}

@Composable
fun ListenScreen(app: App) {
    val streams = app.streams
    var query by rememberSaveable { mutableStateOf("") }
    var hits by remember { mutableStateOf(emptyList<SearchHit>()) }
    val recordings by app.recordings.active.collectAsState()
    val messages by app.recordings.messages.collectAsState()

    // Search while typing, with the same delay rules as the website.
    LaunchedEffect(query) {
        hits = emptyList()
        val text = query.trim()
        if (text.length < 3 || '/' in text) return@LaunchedEffect
        delay(400)
        when (val result = withContext(Dispatchers.IO) { app.source.search(text) }) {
            is SearchResult.Hits -> hits = result.hits
            is SearchResult.Failed -> streams.notice = "Search failed: ${result.reason}"
        }
    }

    ScrollingPage {
        if (recordings.isNotEmpty()) ActiveRecordings(recordings, app.recordings::stop)
        if (messages.isNotEmpty()) {
            messages.forEach { Text(it) }
            TextButton(app.recordings::clearMessages) { Text("Dismiss") }
        }

        OutlinedTextField(
            query, { query = it }, Modifier.fillMaxWidth(),
            label = { Text("Exact stream name or link") },
            supportingText = { Text("Or search listed congregations") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { if (query.isNotBlank()) streams.open(query) }),
        )
        Button({ streams.open(query) }, enabled = query.isNotBlank()) { Text("Open") }
        streams.notice?.let { Text(it) }
        streams.found?.let { stream ->
            Text(stream.name, style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (stream.audioUrl != null) {
                    if (stream.isLive) Button({ streams.listen(stream) }) { Text("Listen") }
                    OutlinedButton(
                        { streams.record(stream.alias) },
                        enabled = recordings.none { it.alias == stream.alias },
                    ) { Text(if (stream.isLive) "Record" else "Record when it starts") }
                }
                if (streams.saved.none { it.first == stream.alias }) {
                    OutlinedButton({ streams.save(stream) }) { Text("Save stream") }
                }
            }
            stream.note?.let { Description(it) }
        }

        hits.forEach { hit ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .clickable { streams.open(hit.alias) }
                    .padding(vertical = 8.dp),
            ) {
                Text(hit.name)
                Text(
                    listOfNotNull(hit.location, hit.alias).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        if (streams.saved.isNotEmpty()) {
            Text("Saved streams", style = MaterialTheme.typography.titleMedium)
            Text("Click a name to listen", style = MaterialTheme.typography.bodySmall)
            streams.saved.forEach { (alias, name) ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        name,
                        Modifier
                            .weight(1f)
                            .clickable { streams.open(alias, listen = true) }
                            .padding(vertical = 12.dp),
                    )
                    TextButton(
                        { streams.record(alias) },
                        enabled = recordings.none { it.alias == alias },
                    ) { Text("Record") }
                    TextButton({ streams.remove(alias) }) { Text("Remove") }
                }
            }
        }
    }
}

@Composable
private fun ActiveRecordings(recordings: List<ActiveRecording>, onStop: (ActiveRecording) -> Unit) {
    val now by produceState(System.nanoTime()) {
        while (true) {
            delay(1_000)
            value = System.nanoTime()
        }
    }
    Text("Recording", style = MaterialTheme.typography.titleMedium)
    recordings.forEach { recording ->
        val state = recording.live.state
        val label = when (state) {
            LiveRecording.State.WAITING ->
                if (recording.live.sections == 0) "Waiting for the stream to start"
                else "Saved. Waiting in case it starts again"
            LiveRecording.State.CONNECTING -> "Connecting…"
            LiveRecording.State.RECORDING -> "Recording"
            LiveRecording.State.RECONNECTING -> "Reconnecting…"
            LiveRecording.State.FINISHED -> "Saving…"
        }
        val time = formatTime((now - recording.startedAt) / 1_000_000)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(recording.name)
                Text(
                    listOfNotNull(
                        label, time, recording.live.bytes.takeIf { it > 0 }?.let(::formatSize),
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            OutlinedButton(
                { onStop(recording) }, enabled = state != LiveRecording.State.FINISHED,
            ) { Text("Stop") }
        }
    }
}

@Composable
private fun Description(text: String) {
    var expanded by rememberSaveable(text) { mutableStateOf(false) }
    var overflows by remember(text) { mutableStateOf(false) }
    Text(
        text,
        maxLines = if (expanded) Int.MAX_VALUE else 3,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { if (!expanded) overflows = it.hasVisualOverflow },
    )
    if (overflows || expanded) {
        TextButton({ expanded = !expanded }) { Text(if (expanded) "Show less" else "Show more") }
    }
}

@Composable
fun RecordingsScreen(app: App) {
    val scope = rememberCoroutineScope()
    val saved by app.recordings.saved.collectAsState()
    val saves by app.split.saves.collectAsState()
    val player by app.player.ui.collectAsState()
    var refresh by remember { mutableIntStateOf(0) }
    var folders by remember { mutableStateOf<List<RecordingFolder>?>(null) }
    var toDelete by remember { mutableStateOf<SavedRecording?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(saved, saves, refresh) {
        folders = withContext(Dispatchers.IO) { app.recordings.load() }
    }

    val loaded = folders ?: return
    ScrollingPage {
        notice?.let { Text(it) }
        if (loaded.isEmpty()) {
            Text(
                "No recordings yet. Open a stream in the Listen tab and press Record. " +
                    "Finished recordings show up here, with a folder for each stream.",
            )
        }
        for (folder in loaded) {
            Text(folder.alias, style = MaterialTheme.typography.titleMedium)
            for (recording in folder.recordings) {
                val current = player?.takeIf { it.id == recording.file.path }
                Column {
                    Text(recording.name)
                    Text(
                        listOf(
                            recording.date(),
                            formatTime(recording.durationMs),
                            formatSize(recording.file.length()),
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row {
                        TextButton({
                            if (current != null) app.player.togglePlay()
                            else app.player.playSaved(
                                recording.file, "${recording.name}, ${recording.date()}",
                                recording.durationMs,
                            )
                        }) { Text(if (current?.isOn == true) "Pause" else "Play") }
                        TextButton({ openExternally(recording.file.parent) }) { Text("Show in folder") }
                        TextButton({ toDelete = recording }) { Text("Delete") }
                    }
                }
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
                    if (player?.id == recording.file.path) app.player.close()
                    scope.launch {
                        val deleted = withContext(Dispatchers.IO) { deleteFile(recording.file) }
                        notice = if (deleted) null else "Couldn't delete ${recording.file}"
                        refresh++
                    }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton({ toDelete = null }) { Text("Cancel") } },
        )
    }
}

fun SavedRecording.date(): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withZone(ZoneId.systemDefault())
        .format(startedAt)

@Composable
fun SettingsScreen(app: App) = ScrollingPage {
    val updates = app.updates
    Text("Updates", style = MaterialTheme.typography.titleMedium)
    Row(
        Modifier.fillMaxWidth().toggleable(
            updates.isAutomatic, role = Role.Switch, onValueChange = updates::changeAutomatic,
        ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Check when the app opens")
            Text("Asks GitHub for the newest version", style = MaterialTheme.typography.bodySmall)
        }
        Switch(updates.isAutomatic, onCheckedChange = null)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        val result = updates.result
        Column(Modifier.weight(1f)) {
            Text("Version ${updates.currentVersion}")
            val status = when (result) {
                null -> if (updates.isChecking) "Checking…" else null
                Result.UpToDate -> "Up to date"
                is Result.Available -> "${result.version} is available"
                is Result.Failed -> "Couldn't check: ${result.reason}"
            }
            status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
        if (result is Result.Available) {
            OutlinedButton({ openExternally(result.downloadUrl) }) { Text("Download") }
        } else {
            OutlinedButton(updates::checkNow, enabled = !updates.isChecking) { Text("Check now") }
        }
    }

    Text("Captions", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
    val model by app.captions.model.collectAsState()
    if (model == CaptionModel.Ready) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "The speech model uses ${formatSize(app.captions.downloadBytes)} of storage",
                Modifier.weight(1f),
            )
            TextButton(app.captions::deleteModel) { Text("Delete") }
        }
    } else {
        Text(
            "Nothing downloaded. Captions can be downloaded with the CC button by the player.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
