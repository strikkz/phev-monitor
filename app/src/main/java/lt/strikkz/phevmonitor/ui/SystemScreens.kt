package lt.strikkz.phevmonitor.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import lt.strikkz.phevmonitor.data.CarSession
import lt.strikkz.phevmonitor.obd.TroubleCode

val GROUP_TITLES = linkedMapOf(
    "drive" to "Привод",
    "engine" to "Двигатель",
    "charging" to "Зарядка",
    "climate" to "Климат",
    "tires" to "Шины",
    "body" to "Кузов",
    "other" to "Прочее",
)

@Composable
fun SystemsScreen(session: CarSession) {
    var group by rememberSaveable { mutableStateOf("drive") }
    val groups = GROUP_TITLES.keys.toList()
    Column(Modifier.fillMaxSize()) {
        ScrollableTabRow(
            selectedTabIndex = groups.indexOf(group).coerceAtLeast(0),
            containerColor = MaterialTheme.colorScheme.background,
            edgePadding = 8.dp
        ) {
            groups.forEach { g ->
                Tab(selected = g == group, onClick = { group = g }, text = { Text(GROUP_TITLES[g] ?: g) })
            }
        }
        if (group == "charging") ChargingPanel(session) else GroupList(session, group)
    }
}

/** All signals of a group, grouped by control unit. */
@Composable
fun GroupList(session: CarSession, group: String, header: (@Composable () -> Unit)? = null) {
    PollGroups(session, group)
    val v by session.values.collectAsState()
    val db = session.db
    val byEcu = db.commands
        .flatMap { c -> c.signals.filter { it.group == group }.map { c.hdr to it } }
        .groupBy({ it.first }, { it.second })
    LazyColumn(Modifier.fillMaxSize()) {
        if (header != null) item { header() }
        byEcu.forEach { (hdr, signals) ->
            item(key = "ecu-$group-$hdr") {
                SectionCard(db.ecuName(hdr)) {
                    signals.forEach { s -> ValueRow(s.name, v[s.id]?.text, s.beta) }
                }
            }
        }
        item {
            Hint("Блоки опрашиваются по очереди: первые значения появятся через несколько секунд. «—» — блок не ответил.")
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ChargingPanel(session: CarSession) {
    PollGroups(session, "charging", "battery")
    val v by session.values.collectAsState()
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            SectionCard("Счётчики зарядок (бортовое ЗУ)") {
                SignalRow(session.db, v, "OPHEV_OBC_CHG_CNT_100V")
                SignalRow(session.db, v, "OPHEV_OBC_CHG_CNT_200V")
            }
        }
        item {
            SectionCard("История калибровок ёмкости (DBCAM)") {
                val rows = (1..10).mapNotNull { n ->
                    val ah = v["X_DBCAM${n}_AH"]?.value
                    val km = v["X_DBCAM${n}_KM"]?.value
                    if (ah == null || km == null || km <= 0.0) null else Triple(n, ah, km)
                }
                val read = (1..10).any { v["X_DBCAM${it}_KM"] != null }
                if (rows.isEmpty()) {
                    Text(if (read) "Блок не сохранил ни одной калибровки — все 10 записей пустые." else "Нет данных", color = Muted)
                } else {
                    rows.forEach { (n, ah, km) ->
                        ValueRow(
                            "№$n · пробег " + (km?.let { "%.0f км".format(it) } ?: "—"),
                            ah?.let { "%.1f А·ч".format(it) }
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "BMU сохраняет 10 последних автоматических измерений ёмкости. По ним видно, как батарея менялась с пробегом. " +
                        "Порядок записей задаёт сам блок.",
                    style = MaterialTheme.typography.bodySmall, color = Muted
                )
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
fun CodesScreen(session: CarSession) {
    PollGroups(session)
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf("") }
    var codes by remember { mutableStateOf<List<TroubleCode>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            SectionCard {
                Text("Чтение кодов неисправностей из всех известных блоков. Приложение только читает коды — стереть их отсюда нельзя.")
                Spacer(Modifier.height(10.dp))
                Button(enabled = !running, onClick = {
                    running = true; error = null
                    scope.launch {
                        try {
                            codes = session.readTroubleCodes { progress = it }
                        } catch (e: Exception) {
                            error = e.message
                        }
                        running = false
                    }
                }) { Text(if (running) "Читаю…" else "Прочитать ошибки") }
                if (running) {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(progress, style = MaterialTheme.typography.bodySmall, color = Muted)
                }
                error?.let { Text(it, color = Bad) }
            }
        }
        val list = codes
        if (list != null) {
            val coverage = session.codeCoverage.value
            if (list.isEmpty()) item {
                SectionCard {
                    val f = lt.strikkz.phevmonitor.data.Analysis.codes(list, coverage).first()
                    Text(f.title, color = levelColor(f.level), fontWeight = FontWeight.SemiBold)
                    Text(f.text, style = MaterialTheme.typography.bodySmall, color = Muted)
                }
            }
            if (coverage != null) item {
                SectionCard("Какие блоки ответили") {
                    coverage.forEach { (ecu, st) ->
                        ValueRow(ecu, st, color = if (st == "ответил") Accent else Muted)
                    }
                }
            }
            items(list) { c ->
                SectionCard {
                    Text(c.code, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                    Text(c.description ?: "Описание неизвестно — поищите код в сервисной документации", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("${c.ecu} · ${c.status}", style = MaterialTheme.typography.bodySmall, color = Muted)
                }
            }
        }
    }
}
