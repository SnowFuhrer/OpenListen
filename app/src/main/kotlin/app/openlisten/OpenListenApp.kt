package app.openlisten

import android.app.Application
import app.openlisten.core.ListenToChurchSource
import app.openlisten.core.StreamSource

class OpenListenApp : Application() {
    val source: StreamSource = ListenToChurchSource()

    lateinit var library: RecordingLibrary
        private set
    lateinit var recording: RecordingManager
        private set
    lateinit var captions: Captions
        private set
    lateinit var split: SplitTool
        private set
    lateinit var updates: Updates
        private set

    override fun onCreate() {
        super.onCreate()
        library = RecordingLibrary(contentResolver)
        recording = RecordingManager(this, source, library)
        captions = Captions(this)
        split = SplitTool(this, library)
        updates = Updates(this)
    }
}
