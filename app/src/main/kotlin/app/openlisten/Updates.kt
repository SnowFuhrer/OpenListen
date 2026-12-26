package app.openlisten

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.openlisten.core.UpdateCheck
import app.openlisten.core.UpdateCheck.Result
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Finds newer releases. Android's own installer does the rest. Call it from the main thread. */
class Updates(context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val check = UpdateCheck(".apk")
    private var running: Job? = null

    val currentVersion: String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    private val _isAutomatic = MutableStateFlow(prefs.getBoolean(AUTOMATIC, true))
    val isAutomatic: StateFlow<Boolean> = _isAutomatic

    /** Null until a check has finished, and while one is running. */
    private val _result = MutableStateFlow<Result?>(null)
    val result: StateFlow<Result?> = _result

    private val _isChecking = MutableStateFlow(false)
    val isChecking: StateFlow<Boolean> = _isChecking

    /** Whether the user has put this update off until the app is next opened. */
    private val _isPutOff = MutableStateFlow(false)
    val isPutOff: StateFlow<Boolean> = _isPutOff

    fun onAppOpened() {
        _isPutOff.value = false
        if (_isAutomatic.value) checkNow()
    }

    fun checkNow() {
        if (running?.isActive == true) return
        _isChecking.value = true
        _result.value = null
        running = scope.launch {
            _result.value = withContext(Dispatchers.IO) { check.run(currentVersion) }
            _isChecking.value = false
        }
    }

    fun setAutomatic(on: Boolean) {
        _isAutomatic.value = on
        prefs.edit().putBoolean(AUTOMATIC, on).apply()
    }

    fun putOff() {
        _isPutOff.value = true
    }

    private companion object {
        const val AUTOMATIC = "automatic"
    }
}

/** Only shows up when there is something to install. A failed check stays quiet. */
@Composable
fun UpdateBanner(updates: Updates) {
    val context = LocalContext.current
    val result by updates.result.collectAsState()
    val isPutOff by updates.isPutOff.collectAsState()
    val update = result as? Result.Available ?: return
    if (isPutOff) return
    Surface(Modifier.fillMaxWidth(), tonalElevation = 3.dp) {
        Row(
            Modifier.padding(start = 20.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("OpenListen ${update.version} is out", Modifier.weight(1f))
            TextButton({ download(context, update) }) { Text("Download") }
            TextButton(updates::putOff) { Text("Later") }
        }
    }
}

/** The browser downloads it, so this app needs no permission to install other apps. */
fun download(context: Context, update: Result.Available) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(update.downloadUrl)))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "No web browser to download with", Toast.LENGTH_LONG).show()
    }
}
