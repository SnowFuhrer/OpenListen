package app.openlisten

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
    val pager = rememberPagerState { 2 }

    Column(Modifier.safeDrawingPadding()) {
        PrimaryTabRow(pager.currentPage) {
            listOf("Listen", "Recordings").forEachIndexed { page, title ->
                Tab(
                    selected = pager.currentPage == page,
                    onClick = { scope.launch { pager.animateScrollToPage(page) } },
                    text = { Text(title) },
                )
            }
        }
        // Both pages stay loaded, so switching doesn't lose a search.
        HorizontalPager(pager, Modifier.weight(1f), beyondViewportPageCount = 1) { page ->
            if (page == 0) ListenScreen(app, streams) else RecordingsScreen(app, player)
        }
        if (player.ui != null) CaptionPanel(app.captions)
        PlayerBar(player, app.captions)
    }
}
