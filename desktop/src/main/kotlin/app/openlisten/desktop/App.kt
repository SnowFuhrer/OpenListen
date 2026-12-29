package app.openlisten.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.openlisten.core.ListenToChurchSource
import app.openlisten.core.Lookup
import app.openlisten.core.Stream
import app.openlisten.core.StreamSource
import app.openlisten.core.UpdateCheck
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Everything that lives as long as the app does. */
class App(scope: CoroutineScope) {
    val source: StreamSource = ListenToChurchSource()
    val captions = Captions(scope)
    val player = Player(source, captions)
    val recordings = Recordings(source, scope)
    val split = SplitTool(scope)
    val streams = Streams(this, scope)
    val updates = Updates(scope)

    init {
        val awake = AwakeLock()
        combine(player.ui, recordings.active, split.state) { ui, active, split ->
            ui?.isOn == true || active.isNotEmpty() || split is SplitState.Working
        }
            .distinctUntilChanged()
            .onEach { awake.set(it) }
            .launchIn(scope)
        player.ui.map { it != null }
            .distinctUntilChanged()
            .onEach { captions.setVisible(it) }
            .launchIn(scope)
    }
}

/** Opens, plays, records and saves streams. */
class Streams(private val app: App, private val scope: CoroutineScope) {
    private val favourites = Settings(Folders.settings("favourites"))
    private var lookup: Job? = null

    /** Aliases and names. */
    var saved by mutableStateOf(load())
        private set
    var found by mutableStateOf<Stream?>(null)
        private set
    var notice by mutableStateOf<String?>(null)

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
        stream.audioUrl?.let { app.player.playLive(stream.alias, stream.name, it) }
    }

    /** Records without playing, once the stream is live. Leaves any stream that is open or playing as it is. */
    fun record(input: String) {
        notice = "Checking…"
        scope.launch {
            val result = withContext(Dispatchers.IO) { app.source.lookup(input) }
            notice = obstacle(result)
            if (notice == null) app.recordings.start((result as Lookup.Found).stream)
        }
    }

    fun save(stream: Stream) {
        favourites.set(stream.alias, stream.name)
        saved = load()
    }

    fun remove(alias: String) {
        favourites.set(alias, null)
        saved = load()
    }

    private fun load() = favourites.all.toList().sortedBy { it.second.lowercase() }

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

/** Finds newer releases. The user's browser and installer do the rest. */
class Updates(private val scope: CoroutineScope) {
    private val settings = Settings(Folders.settings("updates"))
    private val check = UpdateCheck(if (isWindows) ".msi" else "_amd64.deb")

    val currentVersion: String = System.getProperty("openlisten.version", "0")

    var isAutomatic by mutableStateOf(settings.isOn(AUTOMATIC, true))
        private set

    /** Null until a check has finished. */
    var result by mutableStateOf<UpdateCheck.Result?>(null)
        private set
    var isChecking by mutableStateOf(false)
        private set

    /** Whether the user has put this update off until the app is next opened. */
    var isPutOff by mutableStateOf(false)

    init {
        if (isAutomatic) checkNow()
    }

    fun checkNow() {
        if (isChecking) return
        isChecking = true
        result = null
        scope.launch {
            result = withContext(Dispatchers.IO) { check.run(currentVersion) }
            isChecking = false
        }
    }

    fun changeAutomatic(on: Boolean) {
        isAutomatic = on
        settings.set(AUTOMATIC, on.toString())
    }

    private companion object {
        const val AUTOMATIC = "automatic"
    }
}
