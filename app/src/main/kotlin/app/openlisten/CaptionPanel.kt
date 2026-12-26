package app.openlisten

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect

/** Turns captions on or off, and offers the download the first time. */
@Composable
fun CaptionButton(captions: Captions) {
    if (!captions.isSupported) return
    val enabled by captions.enabled.collectAsState()
    val model by captions.model.collectAsState()
    var offer by remember { mutableStateOf(false) }

    FilterChip(
        selected = enabled,
        onClick = {
            if (enabled || model == CaptionModel.Ready) captions.setEnabled(!enabled) else offer = true
        },
        label = { Text("CC") },
        modifier = Modifier.semantics { contentDescription = "Captions" },
    )

    if (offer) {
        val size = Formatter.formatShortFileSize(LocalContext.current, captions.downloadBytes)
        AlertDialog(
            onDismissRequest = { offer = false },
            title = { Text("Download captions?") },
            text = {
                Text(
                    "Captions need a one-time $size download. After that they are made on " +
                        "your phone, and no audio is sent anywhere.\n\nThey are in English only, " +
                        "and will get some words wrong, above all names and singing.",
                )
            },
            confirmButton = {
                TextButton({
                    offer = false
                    captions.setEnabled(true)
                    captions.startDownload()
                }) { Text("Download") }
            },
            dismissButton = { TextButton({ offer = false }) { Text("Cancel") } },
        )
    }
}

/** Sits above the player bar while captions are on. */
@Composable
fun CaptionPanel(captions: Captions) {
    val enabled by captions.enabled.collectAsState()
    if (!enabled) return
    val model by captions.model.collectAsState()
    LifecycleStartEffect(captions) {
        captions.setVisible(true)
        onStopOrDispose { captions.setVisible(false) }
    }

    Surface(Modifier.fillMaxWidth(), tonalElevation = 1.dp) {
        Column(
            Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            Arrangement.spacedBy(8.dp),
        ) {
            when (val state = model) {
                is CaptionModel.Downloading -> {
                    Text("Downloading captions…")
                    LinearProgressIndicator(
                        { state.bytes.toFloat() / captions.downloadBytes }, Modifier.fillMaxWidth(),
                    )
                }
                is CaptionModel.Missing -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        state.problem?.let { "Couldn't download captions: $it" }
                            ?: "Captions aren't downloaded",
                        Modifier.weight(1f),
                    )
                    TextButton(captions::startDownload) { Text("Download") }
                }
                CaptionModel.Ready -> CaptionText(captions)
            }
        }
    }
}

@Composable
private fun CaptionText(captions: Captions) {
    val text by captions.text.collectAsState()
    val problem by captions.problem.collectAsState()
    problem?.let {
        Text(
            it, color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
    }
    // Reversed, so that it stays at the newest words unless the user scrolls back.
    Text(
        text.ifEmpty { "Listening for speech…" },
        Modifier
            .fillMaxWidth()
            .heightIn(max = 140.dp)
            .verticalScroll(rememberScrollState(), reverseScrolling = true),
        style = MaterialTheme.typography.titleMedium,
    )
}

/** Lets the user get the storage back. */
@Composable
fun CaptionStorage(captions: Captions) {
    val model by captions.model.collectAsState()
    if (model != CaptionModel.Ready) {
        Text(
            "Nothing downloaded. Captions can be downloaded with the CC button by the player.",
            style = MaterialTheme.typography.bodySmall,
        )
        return
    }
    val size = Formatter.formatShortFileSize(LocalContext.current, captions.downloadBytes)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "The speech model uses $size of storage", Modifier.weight(1f),
        )
        TextButton(captions::deleteModel) { Text("Delete") }
    }
}
