package app.openlisten

import android.Manifest
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.openlisten.core.LiveRecording
import app.openlisten.core.Lookup
import app.openlisten.core.SearchHit
import app.openlisten.core.SearchResult
import app.openlisten.core.Stream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Opens, plays, records and saves streams. */
class StreamActions(
    private val app: OpenListenApp,
    private val player: PlayerConnection,
    private val scope: CoroutineScope,
    private val favourites: Favourites,
) {
    var saved by mutableStateOf(favourites.load())
        private set
    var found by mutableStateOf<Stream?>(null)
        private set
    var notice by mutableStateOf<String?>(null)
    private var lookup: Job? = null

    /** Shows a stream without playing it, unless [listen] is set. */
    fun open(input: String, listen: Boolean = false) {
        lookup?.cancel()
        found = null
        notice = "Checking…"
        lookup = scope.launch {
            val result = withContext(Dispatchers.IO) { app.source.lookup(input) }
            found = (result as? Lookup.Found)?.stream
            notice = problem(result)
            if (listen && notice == null) found?.let(::listen)
        }
    }

    fun listen(stream: Stream) {
        stream.audioUrl?.let { player.play(stream.alias, stream.name, Uri.parse(it)) }
    }

    /** Records without playing, once the stream is live. Leaves any stream that is open or playing as it is. */
    fun record(input: String) {
        notice = "Checking…"
        scope.launch {
            val result = withContext(Dispatchers.IO) { app.source.lookup(input) }
            notice = obstacle(result)
            if (notice == null) app.recording.start((result as Lookup.Found).stream)
        }
    }

    fun save(stream: Stream) {
        saved = favourites.add(stream.alias, stream.name)
    }

    fun remove(id: String) {
        saved = favourites.remove(id)
    }

    /** Why the stream can't be played right now. */
    private fun problem(result: Lookup): String? = obstacle(result)
        ?: (result as Lookup.Found).stream.takeIf { !it.isLive }?.let { "${it.name} is not live right now" }

    /** Why the stream can't be played or recorded, even once it is live. */
    private fun obstacle(result: Lookup): String? = when (result) {
        is Lookup.Failed -> "Couldn't check the stream: ${result.reason}"
        Lookup.NotFound ->
            "No stream has that exact name. Pick a search result, or check the spelling."
        is Lookup.Found ->
            if (result.stream.audioUrl != null) null
            else "The site doesn't offer this stream without signing in"
    }
}

@Composable
fun ListenScreen(app: OpenListenApp, streams: StreamActions) {
    val context = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    var hits by remember { mutableStateOf(emptyList<SearchHit>()) }
    val recordings by app.recording.active.collectAsState()
    val messages by app.recording.messages.collectAsState()
    val askToNotify = rememberLauncherForActivityResult(RequestPermission()) { allowed ->
        // Android dropped the notification, so show it again.
        if (allowed && recordings.isNotEmpty()) RecordingService.start(context)
    }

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

    // Recording works without notifications too, so don't wait for the answer.
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(recordings.isNotEmpty()) {
        if (recordings.isNotEmpty() && !asked && !Notifications.areAllowed(context)) {
            asked = true
            askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (recordings.isNotEmpty()) ActiveRecordings(recordings, app.recording::stop)
        if (messages.isNotEmpty()) {
            messages.forEach { Text(it) }
            TextButton(app.recording::clearMessages) { Text("Dismiss") }
        }

        OutlinedTextField(
            query, { query = it }, Modifier.fillMaxWidth(),
            label = { Text("Exact stream name or link") },
            supportingText = { Text("Or search listed congregations") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Go,
            ),
            keyboardActions = KeyboardActions(onGo = { streams.open(query) }),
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
            Text("Tap a name to listen", style = MaterialTheme.typography.bodySmall)
            streams.saved.forEach { (savedId, savedName) ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        savedName,
                        Modifier
                            .weight(1f)
                            .clickable { streams.open(savedId, listen = true) }
                            .padding(vertical = 12.dp),
                    )
                    TextButton(
                        { streams.record(savedId) },
                        enabled = recordings.none { it.alias == savedId },
                    ) { Text("Record") }
                    TextButton({ streams.remove(savedId) }) { Text("Remove") }
                }
            }
        }
    }
}

@Composable
private fun ActiveRecordings(recordings: List<ActiveRecording>, onStop: (ActiveRecording) -> Unit) {
    val context = LocalContext.current
    val now by produceState(SystemClock.elapsedRealtime()) {
        while (true) {
            delay(1_000)
            value = SystemClock.elapsedRealtime()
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
        val seconds = (now - recording.startedAt).coerceAtLeast(0) / 1_000
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(recording.name)
                Text(
                    listOfNotNull(
                        label,
                        DateUtils.formatElapsedTime(seconds),
                        recording.live.bytes.takeIf { it > 0 }
                            ?.let { Formatter.formatShortFileSize(context, it) },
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

class Favourites(context: Context) {
    private val prefs = context.getSharedPreferences("favourites", Context.MODE_PRIVATE)

    fun load(): List<Pair<String, String>> =
        prefs.all.map { (id, name) -> id to name.toString() }.sortedBy { it.second.lowercase() }

    fun add(id: String, name: String): List<Pair<String, String>> {
        prefs.edit().putString(id, name).apply()
        return load()
    }

    fun remove(id: String): List<Pair<String, String>> {
        prefs.edit().remove(id).apply()
        return load()
    }
}
