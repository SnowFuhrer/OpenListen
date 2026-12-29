package app.openlisten.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.decodeToImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.openlisten.core.UpdateCheck
import java.awt.Dimension
import java.awt.Toolkit
import java.io.File
import kotlin.system.exitProcess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

fun main() {
    if (!isWindows) loadCppRuntime()
    val showRequests = Channel<Unit>(Channel.CONFLATED)
    if (isWindows) Windows.onClick = { showRequests.trySend(Unit) }
    if (!SingleInstance.claim(File(Folders.runtime, "openlisten.sock")) { showRequests.trySend(Unit) }) {
        exitProcess(0)
    }
    // Names the window after this class, which is how the desktop finds its icon. Whichever
    // thread comes first decides the name.
    Toolkit.getDefaultToolkit()
    // Set by the installed app. Otherwise captions say that they couldn't start.
    System.getProperty("compose.application.resources.dir")
        ?.let { System.setProperty("sherpa_onnx.native.path", it) }

    val app = App(CoroutineScope(SupervisorJob() + Dispatchers.Main))
    val icon = object {}.javaClass.getResourceAsStream("/icon.png")!!.readBytes().decodeToImageBitmap()

    application {
        val scope = rememberCoroutineScope()
        val recordings by app.recordings.active.collectAsState()
        var askToQuit by remember { mutableStateOf(false) }
        val state = rememberWindowState(size = DpSize(560.dp, 760.dp))

        Window(
            onCloseRequest = { if (recordings.isEmpty()) exitApplication() else askToQuit = true },
            state = state,
            title = "OpenListen",
            icon = BitmapPainter(icon),
        ) {
            LaunchedEffect(Unit) {
                window.minimumSize = Dimension(420, 480)
                for (request in showRequests) {
                    state.isMinimized = false
                    // Windows only lets the app that is in use bring its windows forward.
                    if (isWindows) window.isAlwaysOnTop = true
                    window.toFront()
                    if (isWindows) window.isAlwaysOnTop = false
                }
            }
            MaterialTheme(darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) { MainScreen(app) }
                if (askToQuit) {
                    QuitDialog(
                        count = recordings.size,
                        onDismiss = { askToQuit = false },
                        onQuit = {
                            scope.launch {
                                // Files that take longer are finished when the app next opens.
                                withTimeoutOrNull(5_000) { app.recordings.stopAll() }
                                exitApplication()
                            }
                        },
                    )
                }
            }
        }
    }
    exitProcess(0)
}

/**
 * The library that draws the window has its own copy of the C++ runtime inside. If that comes
 * first, the system's copy mixes with it, and the captions' recogniser crashes the whole app.
 * Some builds of Java load the system's copy themselves, but the one in the release doesn't.
 */
private fun loadCppRuntime() {
    try {
        System.load("/usr/lib/x86_64-linux-gnu/libstdc++.so.6")
    } catch (_: UnsatisfiedLinkError) {
        // Not a Debian system, so not one that the package is made for.
    }
}

@Composable
private fun QuitDialog(count: Int, onDismiss: () -> Unit, onQuit: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (count == 1) "Stop recording?" else "Stop $count recordings?") },
        text = {
            Text(
                "The app can't record or wait for a stream while it is closed. Anything recorded " +
                    "so far is saved. To keep going, minimise the window instead.",
            )
        },
        confirmButton = { TextButton(onQuit) { Text("Stop and close") } },
        dismissButton = { TextButton(onDismiss) { Text("Keep recording") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreen(app: App) {
    val player by app.player.ui.collectAsState()
    val screens = rememberSaveableStateHolder()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showSettings by rememberSaveable { mutableStateOf(false) }

    Column {
        UpdateBanner(app.updates)
        if (showSettings) {
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ showSettings = false }) { Text("Back") }
                Text("Settings", style = MaterialTheme.typography.titleLarge)
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PrimaryTabRow(tab, Modifier.weight(1f)) {
                    listOf("Listen", "Recordings", "Tools").forEachIndexed { index, title ->
                        Tab(tab == index, { tab = index }, text = { Text(title) })
                    }
                }
                TextButton({ showSettings = true }) { Text("Settings") }
            }
        }
        val screen = if (showSettings) "settings" else "tab $tab"
        Box(Modifier.weight(1f)) {
            // Keeps what was typed while another screen is open.
            screens.SaveableStateProvider(screen) {
                when {
                    showSettings -> SettingsScreen(app)
                    tab == 0 -> ListenScreen(app)
                    tab == 1 -> RecordingsScreen(app)
                    else -> ToolsScreen(app)
                }
            }
        }
        player?.let {
            CaptionPanel(app.captions)
            PlayerBar(app, it)
        }
    }
}

/** Only shows up when there is something to install. A failed check stays quiet. */
@Composable
private fun UpdateBanner(updates: Updates) {
    val update = updates.result as? UpdateCheck.Result.Available ?: return
    if (updates.isPutOff) return
    Surface(Modifier.fillMaxWidth(), tonalElevation = 3.dp) {
        Row(
            Modifier.padding(start = 20.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("OpenListen ${update.version} is out", Modifier.weight(1f))
            TextButton({ openExternally(update.downloadUrl) }) { Text("Download") }
            TextButton({ updates.isPutOff = true }) { Text("Later") }
        }
    }
}
