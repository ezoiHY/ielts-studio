package local.ieltsstudio.app

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import local.ieltsstudio.app.ui.IeltsTheme
import local.ieltsstudio.app.ui.SettingsScreen
import local.ieltsstudio.app.ui.SyncScreen
import local.ieltsstudio.app.ui.SyncViewModel
import local.ieltsstudio.app.ui.TodayScreen
import local.ieltsstudio.app.ui.TodayViewModel
import local.ieltsstudio.app.ui.WordBankScreen
import local.ieltsstudio.app.ui.WordSessionScreen
import local.ieltsstudio.app.ui.WordSessionViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val graph = (application as IeltsApp).graph
        setContent {
            IeltsTheme {
                Surface(Modifier.fillMaxSize()) { AppRoot(graph) }
            }
        }
    }
}

private enum class Tab(val label: String, val icon: ImageVector) {
    Today("今日", Icons.Filled.WbSunny),
    Bank("词库", Icons.AutoMirrored.Filled.LibraryBooks),
    Settings("设置", Icons.Filled.Settings),
}

/** Full-screen pages over the tabs: a word round (all words or weak words only) or the Mac sync. */
private enum class Overlay { Round, Focus, Sync }

@Composable
private fun AppRoot(graph: AppGraph) {
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { graph.store }
        ready = true
    }
    if (!ready) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val today: TodayViewModel = viewModel { TodayViewModel(graph) }
    val words: WordSessionViewModel = viewModel { WordSessionViewModel(graph) }
    val sync: SyncViewModel = viewModel { SyncViewModel(graph) }
    var tab by rememberSaveable { mutableIntStateOf(Tab.Today.ordinal) }
    var overlay by rememberSaveable { mutableStateOf<Overlay?>(null) }

    AnimatedContent(targetState = overlay, label = "overlay") { open ->
        if (open == Overlay.Round || open == Overlay.Focus) {
            LaunchedEffect(Unit) { if (words.round == null && words.issue == null) words.begin(open == Overlay.Focus) }
            WordSessionScreen(words, graph) {
                overlay = null
                words.reset()
                today.refresh()
            }
        } else if (open == Overlay.Sync) {
            SyncScreen(sync, graph) {
                overlay = null
                sync.reset()
                // The records were replaced: nothing loaded before the sync is current.
                words.reset()
                today.refresh()
            }
        } else {
            Scaffold(
                bottomBar = {
                    NavigationBar {
                        Tab.entries.forEach {
                            NavigationBarItem(
                                selected = tab == it.ordinal, onClick = { tab = it.ordinal },
                                icon = { Icon(it.icon, null) }, label = { Text(it.label) },
                            )
                        }
                    }
                },
            ) { padding ->
                Box(Modifier.padding(padding)) {
                    when (Tab.entries[tab]) {
                        Tab.Today -> TodayScreen(today, graph, onStart = { focus ->
                            words.reset()
                            overlay = if (focus) Overlay.Focus else Overlay.Round
                        }, onSettings = { tab = Tab.Settings.ordinal })
                        Tab.Bank -> WordBankScreen(graph)
                        Tab.Settings -> SettingsScreen(graph, onSync = {
                            sync.reset()
                            overlay = Overlay.Sync
                        })
                    }
                }
            }
        }
    }
}

object BuildInfo {
    fun versionName(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: ""
}
