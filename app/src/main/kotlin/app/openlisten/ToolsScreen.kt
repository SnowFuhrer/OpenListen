package app.openlisten

import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.openlisten.core.Section
import app.openlisten.core.SoundKind
import app.openlisten.core.SplitNames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A list of tools. Each opens in place of the list. */
@Composable
fun ToolsScreen(app: OpenListenApp, player: PlayerConnection, isVisible: Boolean) {
    var isSplitOpen by rememberSaveable { mutableStateOf(false) }
    if (isSplitOpen) {
        BackHandler(isVisible) { isSplitOpen = false }
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ isSplitOpen = false }) { Text("Back") }
                Text("Split singing and talking", style = MaterialTheme.typography.titleMedium)
            }
            SplitScreen(app, player)
        }
        return
    }
    Column(Modifier.fillMaxSize().padding(20.dp), Arrangement.spacedBy(12.dp)) {
        Tool("Split singing and talking", "Saves the songs and the talking in a recording as separate files") {
            isSplitOpen = true
        }
    }
}

@Composable
private fun Tool(name: String, description: String, onOpen: () -> Unit) {
    Card(onOpen, Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(4.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium)
            Text(description, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun SplitScreen(app: OpenListenApp, player: PlayerConnection) {
    if (!app.captions.isSupported) {
        Text("This tool needs a phone with a 64-bit ARM processor.", Modifier.padding(20.dp))
        return
    }
    val state by app.split.state.collectAsState()
    when (val now = state) {
        is SplitState.Idle -> SourcePicker(app, now.problem)
        is SplitState.Working -> Working(now, app.split::cancel)
        is SplitState.Found -> Results(app.split, now, player)
    }
}

@Composable
private fun SourcePicker(app: OpenListenApp, problem: String?) {
    val context = LocalContext.current
    val exports by app.recording.exports.collectAsState()
    var recordings by remember { mutableStateOf(emptyList<SavedRecording>()) }
    LaunchedEffect(exports) {
        recordings = withContext(Dispatchers.IO) {
            app.library.load().filterNot { SplitNames.isSplitFolder(it.alias) }.flatMap { it.recordings }
        }
    }
    val picker = rememberLauncherForActivityResult(OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val name = context.contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
            ?: "audio"
        app.split.find(SplitSource(uri, name, name))
    }

    LazyColumn(
        Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                val size = Formatter.formatShortFileSize(context, app.split.downloadBytes)
                Text(
                    "Pick a file to see its songs and talking, then choose what to save. The original " +
                        "stays as it is. The first time downloads a $size model. After that it " +
                        "works offline, and no audio is sent anywhere.",
                )
                Button({ picker.launch(arrayOf("audio/*")) }) { Text("Choose a file") }
                if (recordings.isNotEmpty()) {
                    Text("Or a recording", style = MaterialTheme.typography.titleMedium)
                }
            }
        }
        items(recordings, { it.uri.toString() }) { recording ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .clickable {
                        app.split.find(
                            SplitSource(
                                recording.uri, "${recording.name}, ${recording.date()}", recording.fileName,
                            ),
                        )
                    }
                    .padding(vertical = 8.dp),
            ) {
                Text(recording.name)
                Text(
                    "${recording.date()} · ${formatLength(recording.durationMs)}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun Working(state: SplitState.Working, onCancel: () -> Unit) {
    // Android pauses the app soon after the screen turns off.
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    Column(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(12.dp)) {
        Text(state.title, style = MaterialTheme.typography.titleMedium)
        Text(state.step)
        if (state.progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else LinearProgressIndicator({ state.progress }, Modifier.fillMaxWidth())
        Text("Keep the app open until this is done.", style = MaterialTheme.typography.bodySmall)
        TextButton(onCancel) { Text("Cancel") }
    }
}

@Composable
private fun Results(split: SplitTool, found: SplitState.Found, player: PlayerConnection) {
    val sections = found.sections
    val picked = found.picked
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 20.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(found.source.title, style = MaterialTheme.typography.titleMedium)
                if (sections.isEmpty()) Text("No singing or talking was found that lasts 10 seconds or more.")
                found.notice?.let { Text(it) }
                KindChips(sections, picked) { split.pick(found, it) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (sections.isNotEmpty()) {
                        Button(
                            { split.save(found) },
                            enabled = picked.isNotEmpty(),
                        ) { Text(if (picked.size == 1) "Save 1 file" else "Save ${picked.size} files") }
                    }
                    TextButton(split::reset) { Text("Choose another file") }
                }
            }
        }
        itemsIndexed(sections) { index, section ->
            Row(
                Modifier.fillMaxWidth().toggleable(section in picked, role = Role.Checkbox) {
                    split.pick(found, if (it) picked + section else picked - section)
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(section in picked, onCheckedChange = null, Modifier.padding(end = 12.dp))
                Column(Modifier.weight(1f)) {
                    Text("${index + 1}. ${section.kind.label}")
                    Text(section.times(), style = MaterialTheme.typography.bodySmall)
                }
                TextButton({
                    player.play(
                        found.source.uri.toString(), found.source.title, found.source.uri, section.startMs,
                    )
                }) { Text("Play") }
            }
        }
    }
}

/** Each chip picks or leaves out all sections of one kind. */
@Composable
private fun KindChips(
    sections: List<Section>, picked: Set<Section>, onPick: (Set<Section>) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((kind, all) in sections.groupBy { it.kind }.toSortedMap()) {
            val isOn = picked.containsAll(all)
            FilterChip(
                selected = isOn,
                onClick = { onPick(if (isOn) picked - all.toSet() else picked + all) },
                label = { Text("${kind.label} (${all.size})") },
            )
        }
    }
}

private val SoundKind.label
    get() = when (this) {
        SoundKind.SINGING -> "Singing"
        SoundKind.TALKING -> "Talking"
        SoundKind.MUSIC -> "Music only"
    }

private fun Section.times() =
    "${formatLength(startMs)} to ${formatLength(endMs)} · ${formatLength(durationMs)} long"

private fun formatLength(ms: Long) = DateUtils.formatElapsedTime(ms / 1_000)
