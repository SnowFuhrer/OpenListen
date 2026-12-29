package app.openlisten.desktop

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.openlisten.core.Section
import app.openlisten.core.SoundKind
import app.openlisten.core.SplitNames
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A list of tools. Each opens in place of the list. */
@Composable
fun ToolsScreen(app: App) {
    var isSplitOpen by rememberSaveable { mutableStateOf(false) }
    if (!isSplitOpen) {
        ScrollingPage {
            Tool("Split singing and talking", "Saves the songs and the talking in a recording as separate files") {
                isSplitOpen = true
            }
        }
        return
    }
    val state by app.split.state.collectAsState()
    Column {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ isSplitOpen = false }) { Text("Back") }
            Text("Split singing and talking", style = MaterialTheme.typography.titleMedium)
        }
        when (val now = state) {
            is SplitState.Idle -> SourcePicker(app, now.problem)
            is SplitState.Working -> Working(now, app.split::cancel)
            is SplitState.Found -> Results(app, now)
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
private fun SourcePicker(app: App, problem: String?) {
    val saved by app.recordings.saved.collectAsState()
    var recordings by remember { mutableStateOf(emptyList<SavedRecording>()) }
    LaunchedEffect(saved) {
        recordings = withContext(Dispatchers.IO) {
            app.recordings.load().filterNot { SplitNames.isSplitFolder(it.alias) }.flatMap { it.recordings }
        }
    }
    ScrollingPage {
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Text(
            "Pick a file to see its songs and talking, then choose what to save. The original stays " +
                "as it is. The first time downloads a ${formatSize(app.split.downloadBytes)} model. " +
                "After that it works offline, and no audio is sent anywhere.",
        )
        Button({ chooseFile()?.let { app.split.find(SplitSource(it, it.name)) } }) { Text("Choose a file") }
        if (recordings.isNotEmpty()) Text("Or a recording", style = MaterialTheme.typography.titleMedium)
        for (recording in recordings) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clickable {
                        app.split.find(SplitSource(recording.file, "${recording.name}, ${recording.date()}"))
                    }
                    .padding(vertical = 8.dp),
            ) {
                Text(recording.name)
                Text(
                    "${recording.date()} · ${formatTime(recording.durationMs)}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

/** The desktop's own window for it. Waits until it closes, while the app keeps drawing. */
private fun chooseFile(): File? {
    val dialog = FileDialog(null as Frame?, "Choose an audio file", FileDialog.LOAD)
    dialog.isVisible = true
    return dialog.files.firstOrNull()
}

@Composable
private fun Working(state: SplitState.Working, onCancel: () -> Unit) {
    Column(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(12.dp)) {
        Text(state.title, style = MaterialTheme.typography.titleMedium)
        Text(state.step)
        if (state.progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else LinearProgressIndicator({ state.progress }, Modifier.fillMaxWidth())
        TextButton(onCancel) { Text("Cancel") }
    }
}

@Composable
private fun Results(app: App, found: SplitState.Found) {
    val sections = found.sections
    val picked = found.picked
    ScrollingPage {
        Text(found.source.title, style = MaterialTheme.typography.titleMedium)
        if (sections.isEmpty()) Text("No singing or talking was found that lasts 10 seconds or more.")
        found.notice?.let { Text(it) }
        found.folder?.let { TextButton({ openExternally(it.path) }) { Text("Show in folder") } }
        KindChips(sections, picked) { app.split.pick(found, it) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (sections.isNotEmpty()) {
                Button(
                    { app.split.save(found) },
                    enabled = picked.isNotEmpty(),
                ) { Text(if (picked.size == 1) "Save 1 file" else "Save ${picked.size} files") }
            }
            TextButton(app.split::reset) { Text("Choose another file") }
        }
        sections.forEachIndexed { index, section ->
            Row(
                Modifier.fillMaxWidth().toggleable(section in picked, role = Role.Checkbox) {
                    app.split.pick(found, if (it) picked + section else picked - section)
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(section in picked, onCheckedChange = null, Modifier.padding(end = 12.dp))
                Column(Modifier.weight(1f)) {
                    Text("${index + 1}. ${section.kind.label}")
                    Text(section.times(), style = MaterialTheme.typography.bodySmall)
                }
                // The player only knows MP3.
                val file = found.source.file
                if (file.extension.equals("mp3", ignoreCase = true)) {
                    TextButton({
                        app.player.playSaved(
                            file, found.source.title, Mp3Reader.durationMs(file), section.startMs,
                        )
                    }) { Text("Play") }
                }
            }
        }
    }
}

/** Each chip picks or leaves out all sections of one kind. */
@Composable
private fun KindChips(sections: List<Section>, picked: Set<Section>, onPick: (Set<Section>) -> Unit) {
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
    "${formatTime(startMs)} to ${formatTime(endMs)} · ${formatTime(durationMs)} long"
