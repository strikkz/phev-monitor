package lt.strikkz.phevmonitor.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import lt.strikkz.phevmonitor.Prefs
import lt.strikkz.phevmonitor.R
import lt.strikkz.phevmonitor.data.CarSession
import lt.strikkz.phevmonitor.data.LinkState

enum class MainTab(val title: String, val icon: Int) {
    Report("Отчёт", R.drawable.ic_report),
    Battery("Батарея", R.drawable.ic_battery),
    Cells("Ячейки", R.drawable.ic_cells),
    Systems("Системы", R.drawable.ic_car),
    More("Ещё", R.drawable.ic_more),
}

/** Screens reachable from "Ещё" and the connection chip. */
enum class Page(val title: String) {
    None(""), Connect("Подключение"), Codes("Коды ошибок"), Diagnostics("Данные для улучшения"), AllParams("Все параметры"), Log("Запись поездки"),
    Explorer("Исследование блоков"), Console("Консоль"), Settings("Настройки"), About("О приложении"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRoot(session: CarSession, prefs: Prefs, onKeepScreenOn: (Boolean) -> Unit) {
    var tab by rememberSaveable { mutableStateOf(MainTab.Report) }
    var page by rememberSaveable { mutableStateOf(Page.None) }
    val state by session.state.collectAsState()

    // First start, or not connected: open the connection page once.
    LaunchedEffect(Unit) {
        if (session.state.value is LinkState.Disconnected) page = Page.Connect
    }
    BackHandler(enabled = page != Page.None) { page = Page.None }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                title = {
                    Text(if (page != Page.None) page.title else tab.title)
                },
                navigationIcon = {
                    if (page != Page.None) {
                        Icon(
                            painterResource(R.drawable.ic_back), contentDescription = "Назад",
                            modifier = Modifier
                                .padding(start = 12.dp, end = 4.dp)
                                .clickable { page = Page.None }
                        )
                    }
                },
                actions = { LinkChip(state) { page = Page.Connect } }
            )
        },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                MainTab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = page == Page.None && tab == t,
                        onClick = { tab = t; page = Page.None },
                        icon = {
                            Box {
                                Icon(painterResource(t.icon), contentDescription = t.title)
                                if (t == MainTab.More && lt.strikkz.phevmonitor.Updater.available != null) {
                                    Box(
                                        Modifier
                                            .align(Alignment.TopEnd)
                                            .size(8.dp)
                                            .background(Warn, CircleShape)
                                    )
                                }
                            }
                        },
                        label = { Text(t.title) }
                    )
                }
            }
        }
    ) { inner ->
        Box(
            Modifier
                .padding(inner)
                .fillMaxSize()
        ) {
            when (page) {
                Page.Connect -> ConnectScreen(session, prefs, onConnected = { page = Page.None })
                Page.Codes -> CodesScreen(session)
                Page.Diagnostics -> DiagnosticsScreen(session, prefs)
                Page.AllParams -> AllParamsScreen(session)
                Page.Log -> LogScreen(session)
                Page.Explorer -> ExplorerScreen(session)
                Page.Console -> ConsoleScreen(session)
                Page.Settings -> SettingsScreen(prefs, onKeepScreenOn)
                Page.About -> AboutScreen()
                Page.None -> when (tab) {
                    MainTab.Report -> ReportScreen(session, prefs)
                    MainTab.Battery -> BatteryScreen(session, prefs)
                    MainTab.Cells -> CellsScreen(session)
                    MainTab.Systems -> SystemsScreen(session)
                    MainTab.More -> MoreScreen { page = it }
                }
            }
        }
    }
}

@Composable
private fun LinkChip(state: LinkState, onClick: () -> Unit) {
    val (color, text) = when (state) {
        is LinkState.Connected -> Accent to (state.voltage ?: "OBD")
        is LinkState.Connecting -> Warn to "…"
        is LinkState.Failed -> Bad to "Ошибка"
        LinkState.Disconnected -> Muted to "Нет связи"
    }
    Row(
        Modifier
            .padding(end = 12.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(8.dp)
                .background(color, CircleShape)
        )
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = Color.White)
    }
}
