package app.openlisten

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Not when Android only rebuilds the screen, such as after turning the phone.
        if (savedInstanceState == null) (application as OpenListenApp).updates.onAppOpened()
        // Light bar icons, because the app is dark whatever the system setting is.
        val bars = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) { MainScreen(application as OpenListenApp) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreen(app: OpenListenApp) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val player = rememberPlayerConnection()
    val streams = remember { StreamActions(app, player, scope, Favourites(context)) }
    val pager = rememberPagerState { 3 }
    val screens = rememberSaveableStateHolder()
    var showSettings by rememberSaveable { mutableStateOf(false) }
    BackHandler(showSettings) { showSettings = false }

    Column(Modifier.safeDrawingPadding()) {
        UpdateBanner(app.updates)
        if (showSettings) {
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ showSettings = false }) { Text("Back") }
                Text("Settings", style = MaterialTheme.typography.titleLarge)
            }
            Box(Modifier.weight(1f)) { SettingsScreen(app) }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PrimaryTabRow(pager.currentPage, Modifier.weight(1f)) {
                    listOf("Listen", "Recordings", "Tools").forEachIndexed { page, title ->
                        Tab(
                            selected = pager.currentPage == page,
                            onClick = { scope.launch { pager.animateScrollToPage(page) } },
                            text = { Text(title) },
                        )
                    }
                }
                IconButton({ showSettings = true }) {
                    Icon(painterResource(R.drawable.ic_settings), "Settings")
                }
            }
            Box(Modifier.weight(1f)) {
                // Keeps what was typed while the settings are open.
                screens.SaveableStateProvider("tabs") {
                    // All pages stay loaded, so switching doesn't lose a search.
                    HorizontalPager(pager, beyondViewportPageCount = 2) { page ->
                        when (page) {
                            0 -> ListenScreen(app, streams)
                            1 -> RecordingsScreen(app, player)
                            else -> ToolsScreen(app, player, isVisible = pager.currentPage == page)
                        }
                    }
                }
            }
        }
        if (player.ui != null) CaptionPanel(app.captions)
        PlayerBar(player, app.captions)
    }
}
