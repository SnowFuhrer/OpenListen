package app.openlisten

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Keeps the phone awake and the app alive while [RecordingManager] has work to do. */
class RecordingService : Service() {
    private val scope = MainScope()
    private val recording get() = (application as OpenListenApp).recording
    private var watcher: Job? = null
    private var lastStartId = 0

    private lateinit var wakeLock: PowerManager.WakeLock
    private lateinit var wifiLock: WifiManager.WifiLock

    @SuppressLint("WakelockTimeout") // A recording has no set length. onDestroy releases it.
    override fun onCreate() {
        super.onCreate()
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenListen:recording")
        wakeLock.acquire()
        @Suppress("DEPRECATION") // The replacement only works while the screen is on.
        wifiLock = applicationContext.getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "OpenListen:recording")
        wifiLock.setReferenceCounted(false)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        // Android requires this after every start, even if there is nothing left to do.
        show(recording.active.value)
        if (intent?.action == STOP_ALL) recording.stopAll()
        if (recording.active.value.isEmpty()) stopSelfResult(startId)
        if (watcher == null) {
            watcher = scope.launch {
                recording.active.collect {
                    // Does nothing if another start is already on its way.
                    if (it.isEmpty()) stopSelfResult(lastStartId) else show(it)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun show(active: List<ActiveRecording>) {
        startForeground(NOTIFICATION_ID, Notifications.ongoing(this, active))
        // Waiting can take hours and needs no fast Wi-Fi, so save the battery until then.
        if (active.any { !it.isWaiting }) wifiLock.acquire() else wifiLock.release()
    }

    override fun onDestroy() {
        scope.cancel()
        wifiLock.release()
        wakeLock.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val NOTIFICATION_ID = 1
        private const val STOP_ALL = "app.openlisten.STOP_ALL"

        fun start(context: Context) =
            ContextCompat.startForegroundService(context, Intent(context, RecordingService::class.java))

        fun stopAllIntent(context: Context): Intent =
            Intent(context, RecordingService::class.java).setAction(STOP_ALL)
    }
}
