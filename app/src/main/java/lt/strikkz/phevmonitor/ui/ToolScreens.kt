package lt.strikkz.phevmonitor.ui

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.launch
import lt.strikkz.phevmonitor.BuildConfig
import lt.strikkz.phevmonitor.Prefs
import lt.strikkz.phevmonitor.data.CarSession
import lt.strikkz.phevmonitor.obd.SafetyGuard
import java.io.File

@Composable
fun MoreScreen(open: (Page) -> Unit) {
    val entries = listOf(
        Page.Connect to "Адаптер OBD2: Bluetooth, BLE или Wi‑Fi",
        Page.Codes to "Чтение кодов неисправностей из всех блоков",
        Page.Diagnostics to "Одна кнопка: собрать данные в файл и отправить разработчику",
        Page.AllParams to "Все ~300 параметров по группам",
        Page.Log to "Запись выбранных параметров в CSV",
        Page.Explorer to "Опрос блока по всем адресам чтения — для поиска новых данных",
        Page.Console to "Ручные запросы (только чтение) и журнал обмена",
        Page.Settings to (if (lt.strikkz.phevmonitor.Updater.available != null) "Доступна новая версия!" else "Обновление приложения, номинальная ёмкость, экран"),
        Page.About to "Источники данных и безопасность",
    )
    LazyColumn(Modifier.fillMaxSize()) {
        items(entries) { (page, sub) ->
            SectionCard(modifier = Modifier.clickable { open(page) }) {
                Text(page.title, style = MaterialTheme.typography.titleMedium)
                Text(sub, style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }
    }
}

@Composable
fun AllParamsScreen(session: CarSession) {
    var group by remember { mutableStateOf("battery") }
    val titles = linkedMapOf("battery" to "Батарея", "cells" to "Ячейки") + GROUP_TITLES
    Column(Modifier.fillMaxSize()) {
        LazyRow(Modifier.padding(horizontal = 8.dp)) {
            items(titles.keys.toList()) { g ->
                FilterChip(selected = g == group, onClick = { group = g }, label = { Text(titles[g] ?: g) },
                    modifier = Modifier.padding(horizontal = 4.dp))
            }
        }
        GroupList(session, group)
    }
}

private class LogPreset(
    val signals: List<String>,
    val raw: List<String> = emptyList(),
    /** Buttons to mark what the driver is doing; the mark goes into every row. */
    val marks: List<String> = emptyList(),
    val howTo: String? = null,
)

private val LOG_PRESETS = linkedMapOf(
    "Проверка" to LogPreset(
        listOf("X_VSS", "X_ENG_RPM", "X_BMU_SOC", "X_BMU_SOC_DISP", "OPHEV_BMU_REM_CAP", "X_BMU_PACK_V", "X_BMU_I",
            "X_BMU_T_MAX", "X_BMU_T_MIN", "OPHEV_BMU_CELL_MAX_V", "OPHEV_BMU_CELL_MIN_V", "OPHEV_AC_AAT"),
        raw = listOf("761/2101")
    ),
    "Тест селектора" to LogPreset(
        listOf("X_VSS"),
        raw = listOf("7E2/2124", "7E2/2103"),
        marks = listOf("P", "R", "N", "D", "B0", "B1", "B2", "B3", "B4", "B5"),
        howTo = "На стоянке, нога на тормозе, машина в READY. Нажмите «Начать», затем по очереди: включите P и нажмите отметку «P», " +
            "подождите 5 секунд; так же R, N, D. Потом в D лепестками выставьте B0…B5, каждый раз нажимая отметку и ждя 5 секунд. " +
            "Остановите запись и пришлите файл."
    ),
    "Тест двигателя" to LogPreset(
        listOf("X_VSS", "X_ENG_RPM", "X_ENG_LOAD", "OPHEV_MPI_CALCULATED_LOAD", "OPHEV_MPI_ABSOLUTE_LOAD", "X_BMU_I"),
        raw = listOf("7E0/2103", "7E0/211A"),
        marks = listOf("EV", "Двигатель заряжает", "Двигатель тянет", "Стоянка"),
        howTo = "Поездка 5–10 минут, во время которой работает двигатель: кнопка CHARGE или SAVE либо сильный разгон. " +
            "Нажимайте отметку, когда меняется режим."
    ),
    "Тест печки" to LogPreset(
        listOf("X_VSS", "X_BMU_SOC", "X_BMU_PACK_V", "X_BMU_I", "OPHEV_AC_INTERIOR_T", "OPHEV_AC_AAT",
            "OPHEV_AC_HEATER_STEP", "OPHEV_AC_HEATER_P", "OPHEV_AC_HV_I", "OPHEV_AC_HV_V", "OPHEV_AC_DRIVER_T"),
        raw = listOf("688/2115", "688/2125"),
        marks = listOf("Печка выкл", "Печка вкл", "Печка макс"),
        howTo = "Можно на стоянке в READY, двигатель не должен работать. По 1–2 минуты: печка выключена, включена, на максимуме. " +
            "Нажимайте отметку при каждом переключении."
    ),
    "Батарея" to LogPreset(listOf("X_BMU_SOC", "X_BMU_SOC_DISP", "X_BMU_PACK_V", "X_BMU_I", "OPHEV_BMU_CAP", "OPHEV_BMU_REM_CAP",
        "OPHEV_BMU_CELL_MAX_V", "OPHEV_BMU_CELL_MIN_V", "OPHEV_BMU_CELL_DIFF_V", "X_BMU_T_MAX", "X_BMU_T_MIN",
        "OPHEV_BMU_MAX_IN_P", "OPHEV_BMU_MAX_OUT_P")),
    "Привод" to LogPreset(listOf("X_VSS", "X_ENG_RPM", "X_BMU_SOC", "X_BMU_PACK_V", "X_BMU_I", "OPHEV_FMOT_COIL_MAX_T",
        "OPHEV_FMOT_IGBT_MAX_T", "OPHEV_FMOT_COOLANT_T", "OPHEV_RMOT_COOLANT_T", "X_ENG_ECT")),
    "Климат" to LogPreset(listOf("X_BMU_SOC", "OPHEV_AC_INTERIOR_T", "OPHEV_AC_AAT", "OPHEV_AC_HEATER_STEP",
        "OPHEV_AC_HEATER_P", "OPHEV_AC_HV_I", "OPHEV_AC_HV_V", "X_ENG_ECT", "X_ENG_RPM")),
)

@Composable
fun LogScreen(session: CarSession) {
    val ctx = LocalContext.current
    val file by session.logging.collectAsState()
    val linkState by session.state.collectAsState()
    val mark by session.logMark.collectAsState()
    var preset by remember { mutableStateOf(LOG_PRESETS.keys.first()) }
    var refresh by remember { mutableIntStateOf(0) }
    val files = remember(file, refresh) { session.logFiles() }
    val notifLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { }

    fun share(f: File) {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(Intent.createChooser(send, f.name))
    }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            SectionCard("Новая запись") {
                Text("Значения пишутся раз в секунду в файл CSV (открывается в Excel). " +
                    "Во время записи экран можно выключить и убрать телефон — запись продолжится.")
                Spacer(Modifier.height(8.dp))
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    LOG_PRESETS.keys.forEach { k ->
                        FilterChip(selected = preset == k, onClick = { preset = k }, label = { Text(k) },
                            enabled = file == null, modifier = Modifier.padding(end = 6.dp))
                    }
                }
                Spacer(Modifier.height(8.dp))
                if (file == null) {
                    Button(enabled = linkState is lt.strikkz.phevmonitor.data.LinkState.Connected, onClick = {
                        if (android.os.Build.VERSION.SDK_INT >= 33) notifLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        val p = LOG_PRESETS.getValue(preset)
                        session.startLog(p.signals, p.raw)
                        lt.strikkz.phevmonitor.LogService.start(ctx)
                    }) { Text("Начать запись") }
                } else {
                    Text("Идёт запись: ${file?.name}", color = Accent)
                    Spacer(Modifier.height(6.dp))
                    Button(onClick = { session.stopLog(); refresh++ }) { Text("Остановить") }
                }
                Spacer(Modifier.height(6.dp))
                val chosen = LOG_PRESETS.getValue(preset)
                Text(
                    chosen.howTo ?: if (preset == "Проверка") "«Проверка» — для уточнения формул: начните запись на стоянке, проедьте 5–10 минут " +
                        "на электричестве (с разгонами и торможением), остановите запись и пришлите файл в чат."
                    else "Подключитесь к адаптеру перед началом записи.",
                    style = MaterialTheme.typography.bodySmall, color = Muted)
                if (file != null && chosen.marks.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text("Отметка: что происходит сейчас", style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.height(4.dp))
                    chosen.marks.chunked(4).forEach { row ->
                        Row {
                            row.forEach { m ->
                                FilterChip(selected = mark == m, onClick = { session.setLogMark(m) }, label = { Text(m) },
                                    modifier = Modifier.padding(end = 6.dp))
                            }
                        }
                    }
                }
            }
        }
        items(files) { f ->
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(f.name)
                        Text("%.1f КБ".format(f.length() / 1024.0), style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                    OutlinedButton(onClick = { share(f) }) { Text("Отправить") }
                    Spacer(Modifier.width(6.dp))
                    OutlinedButton(enabled = f != file, onClick = { f.delete(); refresh++ }) { Text("Удалить") }
                }
            }
        }
    }
}

@Composable
fun ExplorerScreen(session: CarSession) {
    PollGroups(session)
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val ecus = session.db.ecus
    var selected by remember { mutableStateOf(ecus.firstOrNull { it.hdr == "761" } ?: ecus.first()) }
    var running by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    var hits by remember { mutableStateOf<List<CarSession.ScanHit>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            SectionCard("Блок") {
                LazyRow {
                    items(ecus) { e ->
                        FilterChip(selected = e == selected, enabled = !running, onClick = { selected = e },
                            label = { Text("${e.hdr} ${e.name}") }, modifier = Modifier.padding(end = 6.dp))
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "Приложение отправит блоку 255 запросов чтения (21 01 … 21 FF) и покажет, на какие он ответил. " +
                        "Это занимает 1–5 минут. Опрос автомобиля в это время на паузе.",
                    style = MaterialTheme.typography.bodySmall, color = Muted
                )
                Spacer(Modifier.height(8.dp))
                Row {
                    Button(enabled = !running, onClick = {
                        running = true; error = null; hits = emptyList()
                        scope.launch {
                            try {
                                hits = session.scanEcu(selected.hdr, selected.rax) { progress = it }
                            } catch (e: Exception) {
                                error = e.message
                            }
                            running = false
                        }
                    }) { Text("Сканировать") }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(enabled = hits.isNotEmpty(), onClick = {
                        val text = "Outlander PHEV, блок ${selected.hdr}/${selected.rax} (${selected.name})\n" +
                            hits.joinToString("\n") { "${it.request}: ${it.hex}" }
                        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text)
                        }, "Результаты"))
                    }) { Text("Отправить") }
                }
                if (running) {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(progress = { progress / 255f }, modifier = Modifier.fillMaxWidth())
                    Text("21 %02X".format(progress), style = MaterialTheme.typography.bodySmall, color = Muted)
                }
                error?.let { Text(it, color = Bad) }
            }
        }
        items(hits) { h ->
            SectionCard(h.request) {
                SelectionContainer {
                    Text(h.hex, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
fun ConsoleScreen(session: CarSession) {
    val scope = rememberCoroutineScope()
    val log by session.console.collectAsState()
    var hdr by remember { mutableStateOf("761") }
    var rax by remember { mutableStateOf("762") }
    var req by remember { mutableStateOf("2101") }
    var answer by remember { mutableStateOf("") }
    val allowed = SafetyGuard.isAllowed(req)

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
    ) {
        SectionCard("Запрос") {
            Row {
                OutlinedTextField(hdr, { hdr = it.uppercase().take(3) }, label = { Text("Блок") },
                    singleLine = true, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(6.dp))
                OutlinedTextField(rax, { rax = it.uppercase().take(3) }, label = { Text("Ответ") },
                    singleLine = true, modifier = Modifier.weight(1f))
            }
            OutlinedTextField(req, { req = it.uppercase().replace(" ", "").take(8) }, label = { Text("Запрос (HEX)") },
                singleLine = true, modifier = Modifier.fillMaxWidth(), isError = !allowed)
            if (!allowed) Text("Разрешены только запросы чтения: 01, 02, 03, 07, 09, 0A, 18, 1A, 21, 22.", color = Bad,
                style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            Button(enabled = allowed && hdr.length == 3 && rax.length == 3, onClick = {
                scope.launch {
                    answer = try { session.manualRequest(hdr, rax, req) } catch (e: Exception) { "Ошибка: ${e.message}" }
                }
            }) { Text("Отправить") }
            if (answer.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                SelectionContainer { Text(answer, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
            }
        }
        SectionCard("Журнал обмена") {
            SelectionContainer {
                Text(log.takeLast(60).joinToString("\n"), fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }
    }
}

@Composable
fun SettingsScreen(prefs: Prefs, onKeepScreenOn: (Boolean) -> Unit) {
    var nominal by remember { mutableStateOf(prefs.nominalAh) }
    var keepOn by remember { mutableStateOf(prefs.keepScreenOn) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        UpdateCard()
        SectionCard("Номинальная ёмкость для SoH") {
            Row {
                listOf(40f to "40 А·ч", 38f to "38 А·ч", 46f to "46 А·ч").forEach { (ah, label) ->
                    FilterChip(selected = nominal == ah, onClick = { nominal = ah; prefs.nominalAh = ah },
                        label = { Text(label) }, modifier = Modifier.padding(end = 6.dp))
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "40 А·ч — номинал Mitsubishi для батареи 12 кВт·ч (2014–2018). 38 А·ч использует PHEV Watchdog, " +
                    "поэтому его SoH выше. 46 А·ч — для батареи 13,8 кВт·ч (2019+).",
                style = MaterialTheme.typography.bodySmall, color = Muted
            )
        }
        SectionCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Не гасить экран", modifier = Modifier.weight(1f))
                Switch(checked = keepOn, onCheckedChange = { keepOn = it; prefs.keepScreenOn = it; onKeepScreenOn(it) })
            }
        }
    }
}

@Composable
fun AboutScreen() {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SectionCard("PHEV Monitor ${BuildConfig.VERSION_NAME}") {
            Text("Диагностика Mitsubishi Outlander PHEV первого поколения (2014–2021) через адаптер ELM327.")
        }
        SectionCard("Безопасность") {
            Text(
                "Каждая команда проходит через фильтр: в машину уходят только запросы чтения. Запись, кодирование, " +
                    "сброс блоков, смена сессий, тесты исполнительных механизмов и стирание ошибок заблокированы в коде."
            )
        }
        SectionCard("Источники данных") {
            Text(
                "• OBDb — Mitsubishi Outlander PHEV signal set, лицензия CC BY-SA 4.0 (github.com/OBDb/Mitsubishi-Outlander-PHEV).\n" +
                    "• Исследования участников форума myoutlanderphev.com (anko и др.): SoC, напряжение батареи, температуры, DBCAM.\n" +
                    "• ScanGauge X-Gauge: адреса и позиции байтов для BMU."
            )
        }
    }
}

@Composable
fun DiagnosticsScreen(session: CarSession, prefs: Prefs) {
    PollGroups(session)
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by session.state.collectAsState()
    var running by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<File?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val connected = state is lt.strikkz.phevmonitor.data.LinkState.Connected

    fun share(f: File) {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(Intent.createChooser(send, f.name))
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SectionCard("Что произойдёт") {
            Text(
                "Приложение само соберёт всё, что нужно для проверки и улучшения расшифровки:\n" +
                    "• все известные параметры — и расшифрованные значения, и «сырые» ответы блоков;\n" +
                    "• коды неисправностей всех блоков;\n" +
                    "• ответы блока батареи на все адреса чтения (21 01…21 FF);\n" +
                    "• заключение, историю проверок и журнал обмена с адаптером.\n\n" +
                    "Только чтение, как и везде в приложении. Занимает 3–6 минут."
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "Перед началом: зажигание ON или READY, заряд батареи лучше выше 30 %. Не выключайте машину и не закрывайте приложение до конца.",
                style = MaterialTheme.typography.bodySmall, color = Muted
            )
        }
        SectionCard {
            Button(enabled = connected && !running, onClick = {
                running = true; error = null; result = null
                scope.launch {
                    try {
                        val f = session.collectDiagnostics(prefs.nominalAh.toDouble()) { progress = it }
                        result = f
                        share(f)
                    } catch (e: Exception) {
                        error = e.message ?: e.javaClass.simpleName
                    }
                    running = false
                }
            }) { Text(if (running) "Собираю…" else "Собрать данные") }
            if (!connected) Text("Сначала подключитесь к адаптеру.", style = MaterialTheme.typography.bodySmall, color = Muted)
            if (running) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(progress, style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            error?.let { Text(it, color = Bad) }
            result?.let { f ->
                Spacer(Modifier.height(8.dp))
                Text("Готово: ${f.name}", color = Accent)
                Spacer(Modifier.height(6.dp))
                OutlinedButton(onClick = { share(f) }) { Text("Отправить ещё раз") }
            }
        }
        Hint("Откроется окно «Поделиться»: сохраните файл или отправьте его себе, а потом прикрепите в чат с Claude. " +
            "В файле нет VIN и личных данных — только показания машины, пробег и модель телефона.")
    }
}

@Composable
fun UpdateCard() {
    val ctx = LocalContext.current
    val u = lt.strikkz.phevmonitor.Updater
    androidx.compose.runtime.LaunchedEffect(Unit) { u.check(ctx) }
    SectionCard("Обновление приложения") {
        Text("Установлена версия ${u.installedName(ctx)}", style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(8.dp))
        val update = u.available
        val p = u.progress
        when {
            p != null -> {
                Text("Скачиваю…")
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
            }
            update != null -> {
                Text("Доступна версия ${update.name}", color = Accent)
                update.changes.forEach { c ->
                    Spacer(Modifier.height(6.dp))
                    Text(c.name, style = MaterialTheme.typography.labelLarge, color = Muted)
                    Text(c.notes, style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(10.dp))
                Button(onClick = { u.downloadAndInstall(ctx) }) { Text("Обновить") }
                if (u.needsPermission) {
                    Text(
                        "Разрешите PHEV Monitor устанавливать приложения (откроется окно Android), затем вернитесь и нажмите «Обновить» ещё раз.",
                        style = MaterialTheme.typography.bodySmall, color = Muted
                    )
                }
            }
            u.checking -> Text("Проверяю…", color = Muted)
            u.checked -> Text("У вас последняя версия.", color = Muted)
        }
        if (u.failed) Text("Не удалось связаться с GitHub. Проверьте интернет.", color = Bad, style = MaterialTheme.typography.bodySmall)
        if (update == null && p == null) {
            Spacer(Modifier.height(6.dp))
            OutlinedButton(enabled = !u.checking, onClick = { u.check(ctx) }) { Text("Проверить обновления") }
        }
    }
}
