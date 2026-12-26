package app.openlisten

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.openlisten.core.UpdateCheck.Result

@Composable
fun SettingsScreen(app: OpenListenApp) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        Arrangement.spacedBy(12.dp),
    ) {
        UpdateSettings(app.updates)
        if (app.captions.isSupported) {
            Text(
                "Captions", Modifier.padding(top = 12.dp),
                style = MaterialTheme.typography.titleMedium,
            )
            CaptionStorage(app.captions)
        }
    }
}

@Composable
private fun UpdateSettings(updates: Updates) {
    val context = LocalContext.current
    val isAutomatic by updates.isAutomatic.collectAsState()
    val isChecking by updates.isChecking.collectAsState()
    val result by updates.result.collectAsState()

    Text("Updates", style = MaterialTheme.typography.titleMedium)
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(isAutomatic, role = Role.Switch, onValueChange = updates::setAutomatic),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Check when the app opens")
            Text("Asks GitHub for the newest version", style = MaterialTheme.typography.bodySmall)
        }
        Switch(isAutomatic, onCheckedChange = null)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Version ${updates.currentVersion}")
            val status = when (val latest = result) {
                null -> if (isChecking) "Checking…" else null
                Result.UpToDate -> "Up to date"
                is Result.Available -> "${latest.version} is available"
                is Result.Failed -> "Couldn't check: ${latest.reason}"
            }
            status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
        when (val latest = result) {
            is Result.Available ->
                OutlinedButton({ download(context, latest) }) { Text("Download") }
            else ->
                OutlinedButton(updates::checkNow, enabled = !isChecking) { Text("Check now") }
        }
    }
}
