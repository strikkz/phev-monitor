package lt.strikkz.phevmonitor.data

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import lt.strikkz.phevmonitor.obd.Dtc
import lt.strikkz.phevmonitor.obd.Elm327
import lt.strikkz.phevmonitor.obd.Transport
import lt.strikkz.phevmonitor.obd.TroubleCode
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Value(val value: Double, val text: String, val time: Long)

sealed class LinkState {
    data object Disconnected : LinkState()
    data class Connecting(val label: String, val step: String) : LinkState()
    data class Connected(val label: String, val adapter: String, val voltage: String?) : LinkState()
    data class Failed(val label: String, val message: String) : LinkState()
}

/** Holds the connection, polls the car and keeps the latest values. One per app. */
class CarSession(private val context: Context, val db: SignalDb) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow<LinkState>(LinkState.Disconnected)
    val state: StateFlow<LinkState> = _state.asStateFlow()

    private val _values = MutableStateFlow<Map<String, Value>>(emptyMap())
    val values: StateFlow<Map<String, Value>> = _values.asStateFlow()

    /** Commands the car refused or never answered: key -> retry time. */
    private val silent = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val lastPolled = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private val _console = MutableStateFlow<List<String>>(emptyList())
    val console: StateFlow<List<String>> = _console.asStateFlow()

    private val _logging = MutableStateFlow<File?>(null)
    val logging: StateFlow<File?> = _logging.asStateFlow()

    @Volatile var activeGroups: Set<String> = setOf("battery")

    // v2: cell numbers are 1..80 (the first file stored raw BMU slot ids)
    val history = HistoryStore(File(context.filesDir, "history_v2.csv"))

    /** Codes from the last read in this app session; null = not read yet. */
    private val _codes = MutableStateFlow<List<TroubleCode>?>(null)
    val codes: StateFlow<List<TroubleCode>?> = _codes.asStateFlow()

    private val _lastCheck = MutableStateFlow<Long?>(null)
    val lastCheck: StateFlow<Long?> = _lastCheck.asStateFlow()

    private fun describe(r: Elm327.Reply?): String = when (r) {
        is Elm327.Reply.Data -> r.messages.values.first().joinToString(" ") { "%02X".format(it) }
        is Elm327.Reply.Error -> "ошибка: " + r.text
        else -> "нет ответа"
    }

    /** Battery voltage measured by the adapter, in volts. */
    fun adapterVolts(): Double? =
        (_state.value as? LinkState.Connected)?.voltage?.filter { it.isDigit() || it == '.' }?.toDoubleOrNull()

    fun report(nominalAh: Double): Report = Analysis.run(
        AnalysisInput(
            values = _values.value.mapValues { it.value.value },
            nominalAh = nominalAh,
            adapterVolts = adapterVolts(),
            codes = _codes.value,
            codeCoverage = _codeCoverage.value,
            history = history.load(),
        )
    )

    /**
     * Full check: reads every battery, cell, charging and body value at least once, reads the trouble codes,
     * then saves a snapshot to the history. Read-only like everything else.
     */
    suspend fun fullCheck(progress: (String) -> Unit) {
        if (elm == null) throw IllegalStateException("Сначала подключитесь к адаптеру")
        pollGroupsOnce(setOf("battery", "cells", "charging", "body"), 60_000) { done, total ->
            progress("Чтение данных: $done из $total запросов")
        }
        progress("Чтение кодов неисправностей…")
        _codes.value = readTroubleCodes { progress("Коды: $it") }
        saveSnapshot()
        _lastCheck.value = System.currentTimeMillis()
    }

    /** Lets the poll loop query every command of [groups] at least once (or until [timeoutMs]). */
    private suspend fun pollGroupsOnce(groups: Set<String>, timeoutMs: Long, progress: (Int, Int) -> Unit) {
        val previous = activeGroups
        activeGroups = groups
        try {
            val keys = db.commandsForGroups(groups).map { it.key }.toSet()
            val start = System.currentTimeMillis()
            while (true) {
                val done = keys.count { (lastPolled[it] ?: 0L) >= start || silent.containsKey(it) }
                progress(done, keys.size)
                if (done >= keys.size || System.currentTimeMillis() - start > timeoutMs) break
                delay(500)
            }
            delay(1500) // let the last answers arrive
        } finally {
            activeGroups = previous
        }
    }

    // ---------------- Data for improving the app ----------------

    /** Last raw answer per command key (hex payload, or the adapter's text when there was no data). */
    private val raw = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * Collects everything needed to check and improve the decoding: one pass over all known requests,
     * raw answers, trouble codes, a scan of the battery unit (21 01…21 FF) and the adapter log.
     * Read-only like everything else. Returns a text file ready to share.
     */
    suspend fun collectDiagnostics(nominalAh: Double, progress: (String) -> Unit): File {
        val e = elm ?: throw IllegalStateException("Сначала подключитесь к адаптеру")
        val started = System.currentTimeMillis()
        val allGroups = db.commands.flatMap { c -> c.signals.map { it.group } }.toSet()
        pollGroupsOnce(allGroups, 150_000) { done, total -> progress("1/3 · Все параметры: $done из $total запросов") }
        progress("2/3 · Коды неисправностей…")
        _codes.value = readTroubleCodes { progress("2/3 · Коды: $it") }
        saveSnapshot()
        _lastCheck.value = System.currentTimeMillis()
        val scan = scanEcu("761", "762") { id -> progress("3/3 · Блок батареи: 21 %02X из FF".format(id)) }

        val fmtTime = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val sb = StringBuilder()
        sb.appendLine("PHEV Monitor — данные для улучшения приложения")
        sb.appendLine("Версия приложения: ${lt.strikkz.phevmonitor.BuildConfig.VERSION_NAME}")
        sb.appendLine("Время: ${fmtTime.format(Date())}, сбор занял ${(System.currentTimeMillis() - started) / 1000} с")
        sb.appendLine("Android: ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}), ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
        val st = _state.value
        if (st is LinkState.Connected) sb.appendLine("Соединение: ${st.label}; адаптер: ${st.adapter}; 12 В: ${st.voltage}")
        sb.appendLine("Адаптер: ATFCSH ${if (e.supportsFlowControl) "да" else "нет"}, ATCRA ${if (e.supportsCra) "да" else "нет"}")
        sb.appendLine("Номинал для SoH: $nominalAh А·ч")

        sb.appendLine().appendLine("== ЗАКЛЮЧЕНИЕ ==")
        val rep = report(nominalAh)
        sb.appendLine(rep.summary)
        rep.findings.forEach { f -> sb.appendLine("[${f.level}] ${f.area}: ${f.title} — ${f.text.replace('\n', ' ')} (основание: ${f.basis})") }

        sb.appendLine().appendLine("== РАСШИФРОВАННЫЕ ЗНАЧЕНИЯ ==")
        val vals = _values.value
        for (c in db.commands) {
            for (sig in c.signals) {
                val v = vals[sig.id] ?: continue
                sb.appendLine("${c.hdr} ${c.request}\t${sig.id}\t${sig.name}\t${String.format(Locale.US, "%.4f", v.value)}\t${v.text}${if (sig.beta) "\tβ" else ""}")
            }
        }

        sb.appendLine().appendLine("== СЫРЫЕ ОТВЕТЫ ==")
        for (c in db.commands) {
            sb.appendLine("${c.hdr}/${c.rax} ${c.request}: ${raw[c.key] ?: "не опрашивался"}")
        }

        sb.appendLine().appendLine("== КОДЫ НЕИСПРАВНОСТЕЙ ==")
        val codes = _codes.value
        if (codes.isNullOrEmpty()) sb.appendLine("нет") else codes.forEach { sb.appendLine("${it.code}\t${it.ecu}\t${it.status}\t${it.description ?: ""}") }
        _codeCoverage.value?.forEach { (ecu, st) -> sb.appendLine("  $ecu: $st") }
        raw.filterKeys { it.endsWith("/03") || it.endsWith("/07") || it.endsWith("/1802FF00") }.forEach { (k, v) -> sb.appendLine("  $k: $v") }

        sb.appendLine().appendLine("== СКАН БЛОКА БАТАРЕИ 761/762 (21 01…21 FF) ==")
        if (scan.isEmpty()) sb.appendLine("нет ответов") else scan.forEach { sb.appendLine("${it.request}: ${it.hex}") }

        sb.appendLine().appendLine("== ИСТОРИЯ ПРОВЕРОК ==")
        sb.appendLine(HistoryStore.HEADER)
        history.load().forEach { sb.appendLine(HistoryStore.format(it)) }

        sb.appendLine().appendLine("== ЖУРНАЛ ОБМЕНА С АДАПТЕРОМ (последние строки) ==")
        _console.value.takeLast(300).forEach { sb.appendLine(it) }

        val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "logs").apply { mkdirs() }
        val name = SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(Date())
        val file = File(dir, "phev-diagnostics_$name.txt")
        file.writeText(sb.toString())
        return file
    }

    private fun saveSnapshot() {
        val v = _values.value
        fun d(id: String) = v[id]?.value
        if (d("OPHEV_BMU_CAP") == null && d("OPHEV_BMU_CELL_DIFF_V") == null) return
        history.add(
            Snapshot(
                time = System.currentTimeMillis(),
                odoKm = d("OPHEV_ODO"),
                socPct = d("X_BMU_SOC"),
                capAh = d("OPHEV_BMU_CAP"),
                cellMinV = d("OPHEV_BMU_CELL_MIN_V"),
                cellMaxV = d("OPHEV_BMU_CELL_MAX_V"),
                cellDiffV = d("OPHEV_BMU_CELL_DIFF_V"),
                cellMinId = d("OPHEV_BMU_CELL_MIN_ID")?.toInt()?.let { PackMap.cellFromBmuId(it) },
                cellMaxId = d("OPHEV_BMU_CELL_MAX_ID")?.toInt()?.let { PackMap.cellFromBmuId(it) },
                resMax = d("OPHEV_BMU_RES_MAX"),
                resMin = d("OPHEV_BMU_RES_MIN"),
                tMax = d("X_BMU_T_MAX"),
                tMin = d("X_BMU_T_MIN"),
                v12 = adapterVolts(),
                codes = _codes.value?.size,
            )
        )
    }
    private var elm: Elm327? = null
    private var transport: Transport? = null
    private var pollJob: Job? = null
    @Volatile private var busy = false

    private fun addConsole(line: String) {
        _console.update { (it + line).takeLast(400) }
    }

    fun connect(t: Transport) {
        disconnect()
        transport = t
        pollJob = scope.launch {
            try {
                _state.value = LinkState.Connecting(t.label, "Подключаюсь к адаптеру…")
                t.open()
                _state.value = LinkState.Connecting(t.label, "Настраиваю адаптер…")
                val e = Elm327(t) { addConsole(it) }
                val ver = e.init()
                elm = e
                val v = try { e.voltage() } catch (_: Exception) { null }
                _state.value = LinkState.Connected(t.label, ver.ifBlank { "ELM327" }, v)
                if (!e.supportsFlowControl) {
                    addConsole("! Адаптер не поддерживает ATFCSH: длинные ответы блоков могут не читаться")
                }
                pollLoop(e)
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                _state.value = LinkState.Failed(t.label, ex.message ?: ex.javaClass.simpleName)
                try { t.close() } catch (_: Exception) {}
            }
        }
    }

    fun disconnect() {
        pollJob?.cancel()
        pollJob = null
        transport?.close()
        transport = null
        elm = null
        stopLog()
        _state.value = LinkState.Disconnected
    }

    private suspend fun pollLoop(e: Elm327) {
        var lastVoltage = 0L
        while (currentCoroutineContext().isActive) {
            if (busy) { delay(200); continue }
            val now = System.currentTimeMillis()
            val due = (db.commandsForGroups(activeGroups) + logCommands()).distinctBy { it.key }.filter { c ->
                val retry = silent[c.key]
                (retry == null || retry <= now) && now - (lastPolled[c.key] ?: 0L) >= (c.freqSeconds * 1000).toLong()
            }.sortedBy { it.hdr }
            if (due.isEmpty()) { delay(150) } else {
                for (c in due) {
                    if (busy) break
                    pollOne(e, c)
                }
            }
            if (now - lastVoltage > 10_000) {
                lastVoltage = now
                val st = _state.value
                if (st is LinkState.Connected) {
                    val v = try { e.voltage() } catch (_: Exception) { null }
                    _state.value = st.copy(voltage = v)
                }
            }
            writeLogRow()
        }
    }

    private suspend fun pollOne(e: Elm327, c: Command) {
        lastPolled[c.key] = System.currentTimeMillis()
        val reply = try {
            e.request(c.hdr, c.rax, c.request)
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            addConsole("! ${c.key}: ${ex.message}")
            if (ex is IllegalStateException) throw ex
            return
        }
        when (reply) {
            is Elm327.Reply.Data -> {
                val payload = reply.messages.values.first()
                raw[c.key] = payload.joinToString(" ") { "%02X".format(it) }
                val data = c.dataOf(payload)
                if (data == null) {
                    // 7F xx 12/11 = not supported; try again much later
                    silent[c.key] = System.currentTimeMillis() + 120_000
                    return
                }
                val now = System.currentTimeMillis()
                val decoded = c.signals.mapNotNull { s ->
                    s.decode(data)?.let { v -> s.id to Value(v, Units.format(v, s.unit), now) }
                }.toMap()
                _values.update { it + decoded }
                silent.remove(c.key)
            }
            is Elm327.Reply.NoData, is Elm327.Reply.Error -> {
                raw[c.key] = when (reply) {
                    is Elm327.Reply.Error -> "ошибка: " + reply.text
                    else -> "нет ответа"
                }
                silent[c.key] = System.currentTimeMillis() + 30_000
            }
        }
    }

    /** Runs a one-off job while polling pauses. */
    private suspend fun <T> exclusive(block: suspend (Elm327) -> T): T {
        val e = elm ?: throw IllegalStateException("Сначала подключитесь к адаптеру")
        busy = true
        try {
            delay(250)
            return block(e)
        } finally {
            busy = false
        }
    }

    // ---------------- Trouble codes (read only) ----------------

    /** For each ECU asked for codes: did it really answer? Name -> "ответил" / "не поддерживает" / "нет ответа". */
    private val _codeCoverage = MutableStateFlow<Map<String, String>?>(null)
    val codeCoverage: StateFlow<Map<String, String>?> = _codeCoverage.asStateFlow()

    suspend fun readTroubleCodes(progress: (String) -> Unit): List<TroubleCode> = exclusive { e ->
        val out = ArrayList<TroubleCode>()
        val coverage = LinkedHashMap<String, String>()
        fun note(name: String, status: String) {
            // keep the best result per ECU: "ответил" wins over the others
            if (coverage[name] != "ответил") coverage[name] = status
        }
        fun statusOf(r: Elm327.Reply?, positive: Int): String = when {
            r is Elm327.Reply.Data && r.messages.values.any { it.firstOrNull() == positive } -> "ответил"
            r is Elm327.Reply.Data -> "не поддерживает этот запрос"
            else -> "нет ответа"
        }
        for ((hdr, rax) in listOf("7E0" to "7E8", "7E2" to "7EA")) {
            for ((mode, label) in listOf("03" to "сохранённая", "07" to "ожидающая")) {
                progress(db.ecuName(hdr) + ": OBD режим " + mode)
                val r = try { e.request(hdr, rax, mode, 3000) } catch (_: IllegalArgumentException) { null }
                note(db.ecuName(hdr), statusOf(r, mode.toInt(16) + 0x40))
                raw["$hdr/$mode"] = describe(r)
                if (r is Elm327.Reply.Data) {
                    for (payload in r.messages.values) {
                        if (payload.firstOrNull() != mode.toInt(16) + 0x40) continue
                        Dtc.parseObd(payload).forEach { code ->
                            out += TroubleCode(code, db.ecuName(hdr), label, Dtc.describe(code))
                        }
                    }
                }
            }
        }
        for (ecu in db.ecus.filter { it.hdr != "7E0" }.distinctBy { it.hdr }) {
            progress(ecu.name)
            val r = try { e.request(ecu.hdr, ecu.rax, "1802FF00", 2500) } catch (_: IllegalArgumentException) { null }
            note(ecu.name, statusOf(r, 0x58))
            raw["${ecu.hdr}/1802FF00"] = describe(r)
            if (r is Elm327.Reply.Data) {
                val payload = r.messages.values.first()
                Dtc.parseKwp(payload).forEach { (code, status) ->
                    out += TroubleCode(code, ecu.name, "статус %02X".format(status), Dtc.describe(code))
                }
            }
        }
        _codeCoverage.value = coverage
        out.distinctBy { it.code + it.ecu }.also { _codes.value = it }
    }

    // ---------------- Explorer (read only) ----------------

    data class ScanHit(val request: String, val hex: String)

    /** Reads local identifiers 21 01..21 FF from one ECU. Only read requests are sent. */
    suspend fun scanEcu(hdr: String, rax: String, progress: (Int) -> Unit): List<ScanHit> = exclusive { e ->
        val hits = ArrayList<ScanHit>()
        for (id in 0x01..0xFF) {
            progress(id)
            val req = "21%02X".format(id)
            val r = try { e.request(hdr, rax, req, 1500) } catch (_: IllegalArgumentException) { null }
            if (r is Elm327.Reply.Data) {
                val p = r.messages.values.first()
                if (p.firstOrNull() == 0x61) hits += ScanHit(req, p.joinToString(" ") { "%02X".format(it) })
            }
        }
        hits
    }

    /** Free request for the console. Goes through the same safety check. */
    suspend fun manualRequest(hdr: String, rax: String, request: String): String = exclusive { e ->
        when (val r = e.request(hdr, rax, request)) {
            is Elm327.Reply.Data -> r.messages.entries.joinToString("\n") { (id, p) ->
                id + ": " + p.joinToString(" ") { "%02X".format(it) }
            }
            is Elm327.Reply.NoData -> "Нет ответа"
            is Elm327.Reply.Error -> "Ошибка: ${r.text}"
        }
    }

    // ---------------- CSV log ----------------

    private var logSignals: List<String> = emptyList()
    private var logRaw: List<String> = emptyList()
    private var lastLogRow = 0L

    /** Only the requests the logged values need, so a row is written about once a second. */
    private fun logCommands(): List<Command> {
        if (_logging.value == null) return emptyList()
        val bySignal = logSignals.mapNotNull { db.commandBySignal[it] }
        val byRaw = db.commands.filter { it.key in logRaw }
        return (bySignal + byRaw).distinctBy { it.key }
    }

    /**
     * Starts a CSV log of [signalIds] (one row per second) plus the raw hex answers of the
     * requests in [rawKeys] (e.g. "761/2101"), useful to check formulas later.
     */
    fun startLog(signalIds: List<String>, rawKeys: List<String> = emptyList()) {
        val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "logs").apply { mkdirs() }
        val name = SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(Date())
        val f = File(dir, "phev_$name.csv")
        logSignals = signalIds
        logRaw = rawKeys
        val head = listOf("time", "t_s") +
            signalIds.map { id -> db.signalsById[id]?.let { "${it.name} [${it.unit}]" } ?: id } +
            rawKeys.map { "raw $it" } + listOf("отметка")
        f.writeText(head.joinToString(";") + "\n")
        logStart = System.currentTimeMillis()
        _logMark.value = ""
        _logging.value = f
    }

    private var logStart = 0L

    /** What the driver is doing right now (tapped in the log screen); written into every row. */
    private val _logMark = MutableStateFlow("")
    val logMark: StateFlow<String> = _logMark.asStateFlow()
    fun setLogMark(mark: String) { _logMark.value = mark }

    fun stopLog(): File? {
        val f = _logging.value
        _logging.value = null
        return f
    }

    private fun writeLogRow() {
        val f = _logging.value ?: return
        val now = System.currentTimeMillis()
        if (now - lastLogRow < 1000) return
        lastLogRow = now
        val v = _values.value
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(now))
        val cells = listOf(time, ((now - logStart) / 1000).toString()) +
            logSignals.map { id -> v[id]?.let { String.format(Locale.US, "%.3f", it.value) } ?: "" } +
            logRaw.map { raw[it] ?: "" } + listOf(_logMark.value)
        try { f.appendText(cells.joinToString(";") + "\n") } catch (_: Exception) {}
    }

    fun logFiles(): List<File> =
        File(context.getExternalFilesDir(null) ?: context.filesDir, "logs").listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList()
}
