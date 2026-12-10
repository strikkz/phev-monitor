package lt.strikkz.phevmonitor.data

import lt.strikkz.phevmonitor.obd.TroubleCode
import kotlin.math.abs
import kotlin.math.sqrt

enum class Level(val rank: Int, val label: String) {
    OK(0, "Норма"), INFO(1, "К сведению"), WARN(2, "Внимание"), BAD(3, "Проблема")
}

/** One conclusion. [basis] says which data it rests on, so it can be checked. */
data class Finding(val area: String, val level: Level, val title: String, val text: String, val basis: String)

data class Report(val overall: Level, val summary: String, val findings: List<Finding>)

data class AnalysisInput(
    val values: Map<String, Double>,
    val nominalAh: Double,
    /** Battery voltage measured by the adapter (OBD pin 16). */
    val adapterVolts: Double?,
    /** Null if codes were not read in this check. */
    val codes: List<TroubleCode>?,
    val history: List<Snapshot>,
    /** ECU name -> "ответил" / other status, from the same code read. */
    val codeCoverage: Map<String, String>? = null,
    val now: Long = System.currentTimeMillis(),
)

/**
 * Turns raw values into conclusions. Pure Kotlin (no Android), covered by unit tests.
 * Thresholds: common Li-ion and lead-acid practice, checked against real data from a 2017 car. Every finding names its basis.
 */
object Analysis {

    private const val AREA_BATT = "Высоковольтная батарея"
    private const val AREA_12V = "Аккумулятор 12 В"
    private const val AREA_CODES = "Коды неисправностей"
    private const val AREA_USE = "Эксплуатация"

    fun run(input: AnalysisInput): Report {
        val v = input.values
        val f = ArrayList<Finding>()
        capacity(v, input.nominalAh)?.let { f += it }
        f += calibrationTrend(v, input.nominalAh)
        balance(v)?.let { f += it }
        f += weakCells(v, input.history)
        resistance(v)?.let { f += it }
        f += temperature(v)
        lowVoltage(v, input.adapterVolts)?.let { f += it }
        f += codes(input.codes, input.codeCoverage)
        f += historyTrends(input.history, input.now)
        usage(v)?.let { f += it }

        if (f.none { it.area == AREA_BATT }) {
            f.add(0, Finding(AREA_BATT, Level.INFO, "Нет данных батареи",
                "Блок батареи (BMU) не ответил. Включите зажигание (ON или READY) и повторите проверку.", "BMU 761/762"))
        }
        val overall = f.maxByOrNull { it.level.rank }?.level?.let { if (it == Level.INFO) Level.OK else it } ?: Level.OK
        val summary = when (overall) {
            Level.BAD -> "Есть проблемы, которые стоит показать сервису"
            Level.WARN -> "В целом в порядке, но есть замечания"
            else -> "Всё в норме"
        }
        return Report(overall, summary, f.sortedByDescending { it.level.rank })
    }

    // ---------- High-voltage battery ----------

    fun capacity(v: Map<String, Double>, nominal: Double): Finding? {
        val cap = v["OPHEV_BMU_CAP"]?.takeIf { it in 5.0..80.0 } ?: return null
        val soh = cap / nominal * 100
        val loss = (100 - soh).coerceAtLeast(0.0)
        val (level, title) = when {
            soh >= 95 -> Level.OK to "Батарея почти как новая"
            soh >= 85 -> Level.OK to "Ёмкость батареи хорошая"
            soh >= 75 -> Level.INFO to "Умеренный износ батареи"
            soh >= 65 -> Level.WARN to "Заметный износ батареи"
            else -> Level.BAD to "Сильный износ батареи"
        }
        val range = if (loss >= 3) " Запас хода на электричестве примерно на %.0f %% меньше, чем с новой батареей.".format(loss) else ""
        return Finding(
            AREA_BATT, level, title,
            "Ёмкость %.1f А·ч из %.0f А·ч номинала — SoH %.0f %%.".format(cap, nominal, soh) + range,
            "BMU: оценка ёмкости; номинал %.0f А·ч из настроек".format(nominal)
        )
    }

    /** (km, Ah) pairs of the BMU's last capacity measurements (DBCAM), sorted by km. */
    fun calibrations(v: Map<String, Double>): List<Pair<Double, Double>> =
        (1..10).mapNotNull { n ->
            val km = v["X_DBCAM${n}_KM"]
            val ah = v["X_DBCAM${n}_AH"]
            if (km != null && ah != null && km > 0 && ah in 10.0..60.0) km to ah else null
        }.distinctBy { it.first }.sortedBy { it.first }

    fun calibrationTrend(v: Map<String, Double>, nominal: Double): List<Finding> {
        val pts = calibrations(v)
        val out = ArrayList<Finding>()
        val slotsRead = (1..10).count { v["X_DBCAM${it}_KM"] != null }
        if (slotsRead > 0 && pts.isEmpty()) {
            out += Finding(AREA_BATT, Level.INFO, "Блок ещё не сохранил калибровок ёмкости",
                "Все 10 записей истории калибровок (DBCAM) пустые. Поэтому темп износа по ним посчитать нельзя — " +
                    "его покажет история полных проверок в приложении через несколько недель.",
                "BMU: история калибровок DBCAM")
        }
        if (pts.size >= 3 && pts.last().first - pts.first().first >= 3000) {
            val slope = slope(pts) // Ah per km
            val per10k = slope * 10_000
            val basis = "BMU: %d калибровок ёмкости (DBCAM) на пробеге %.0f–%.0f км".format(
                pts.size, pts.first().first, pts.last().first)
            if (per10k > -0.05) {
                out += Finding(AREA_BATT, Level.OK, "Ёмкость стабильна",
                    "По последним калибровкам ёмкость почти не меняется с пробегом.", basis)
            } else {
                val (lastKm, lastAh) = pts.last()
                val target = 0.7 * nominal
                val forecast = if (lastAh > target) {
                    val km = lastKm + (target - lastAh) / slope
                    " При таком темпе 70 %% номинала (%.1f А·ч) будет примерно на %s км пробега.".format(target, roundKm(km))
                } else ""
                out += Finding(AREA_BATT, Level.INFO, "Темп износа",
                    "Батарея теряет около %.1f А·ч на каждые 10 000 км.".format(-per10k) + forecast +
                        " Прогноз грубый: износ зависит от климата, частоты зарядок и стиля езды.", basis)
            }
        }
        val odo = v["OPHEV_ODO"]
        if (pts.isNotEmpty() && odo != null && odo - pts.last().first > 8000) {
            out += Finding(AREA_BATT, Level.INFO, "Ёмкость давно не пересчитывалась",
                "Последняя калибровка была %s км назад, поэтому показанная ёмкость может быть устаревшей. "
                    .format(roundKm(odo - pts.last().first)) +
                    "BMU пересчитывает её не при каждой зарядке, а после глубокого разряда и последующей полной зарядки.",
                "Пробег с панели приборов и пробег последней калибровки DBCAM")
        }
        return out
    }

    fun balance(v: Map<String, Double>): Finding? {
        val diff = v["OPHEV_BMU_CELL_DIFF_V"]
            ?: v["OPHEV_BMU_CELL_MAX_V"]?.let { mx -> v["OPHEV_BMU_CELL_MIN_V"]?.let { mn -> mx - mn } }
            ?: return null
        if (diff < 0 || diff > 1.5) return null
        val mv = diff * 1000
        val soc = v["X_BMU_SOC"]
        val (level, title) = when {
            mv <= 20 -> Level.OK to "Ячейки хорошо сбалансированы"
            mv <= 50 -> Level.INFO to "Небольшой разброс ячеек"
            mv <= 100 -> Level.WARN to "Большой разброс ячеек"
            else -> Level.BAD to "Очень большой разброс ячеек"
        }
        var text = "Разница между самой сильной и самой слабой ячейкой %.0f мВ.".format(mv)
        text += when (level) {
            Level.OK -> " Для исправной батареи обычно до 20 мВ."
            Level.INFO -> " Пока не страшно, но стоит следить."
            else -> " BMU выравнивает ячейки сам, но если разброс держится или растёт — одна из ячеек слабеет."
        }
        if (level != Level.OK && soc != null && soc < 25) {
            text += " При низком заряде разброс всегда больше — повторите проверку при заряде выше 50 %."
        }
        val pos = listOfNotNull(
            v["OPHEV_BMU_CELL_MAX_ID"]?.toInt()?.let { PackMap.cellFromBmuId(it) }?.let { "сильнейшая №$it" },
            v["OPHEV_BMU_CELL_MIN_ID"]?.toInt()?.let { PackMap.cellFromBmuId(it) }?.let { "слабейшая №$it" },
        )
        if (pos.isNotEmpty()) text += " Сейчас " + pos.joinToString(", ") + "."
        return Finding(AREA_BATT, level, title, text, "BMU: мин./макс. напряжение ячеек")
    }

    fun cells(v: Map<String, Double>): List<Double?> =
        (1..80).map { v["OPHEV_BMU_CELL_%02d_V".format(it)]?.takeIf { c -> c in 2.0..4.5 } }

    fun weakCells(v: Map<String, Double>, history: List<Snapshot>): List<Finding> {
        val out = ArrayList<Finding>()
        val cells = cells(v)
        val known = cells.filterNotNull()
        if (known.size >= 60) {
            val mean = known.average()
            val sd = sqrt(known.sumOf { (it - mean) * (it - mean) } / known.size)
            val gap = maxOf(3 * sd, 0.015)
            val low = cells.withIndex().filter { (_, c) -> c != null && c < mean - gap }
            if (low.isNotEmpty()) {
                val list = low.joinToString(", ") { (i, c) -> "№%d (−%.0f мВ)".format(i + 1, (mean - c!!) * 1000) }
                out += Finding(AREA_BATT, Level.WARN, "Ячейки ниже остальных",
                    "Заметно ниже среднего: $list. Если это повторяется в разных проверках, ячейка (или её модуль) слабеет.",
                    "Напряжения всех 80 ячеек (BMU 2102)")
            }
        }
        val recent = history.takeLast(6).mapNotNull { it.cellMinId }
        if (recent.size >= 3) {
            val (id, count) = recent.groupingBy { it }.eachCount().maxByOrNull { it.value }!!
            if (count >= 3 && count * 10 >= recent.size * 6) {
                val spreadNow = v["OPHEV_BMU_CELL_DIFF_V"]?.times(1000)
                val level = if (spreadNow != null && spreadNow > 20) Level.WARN else Level.INFO
                out += Finding(AREA_BATT, level, "Постоянно слабейшая ячейка №$id",
                    "Ячейка №$id была самой слабой в $count из ${recent.size} последних проверок. " +
                        if (level == Level.WARN) "Вместе с заметным разбросом это признак того, что она стареет быстрее других."
                        else "Пока разброс небольшой, это просто стоит иметь в виду.",
                    "История проверок: номер ячейки с мин. напряжением")
            }
        }
        return out
    }

    fun resistance(v: Map<String, Double>): Finding? {
        val mx = v["OPHEV_BMU_RES_MAX"] ?: return null
        val mn = v["OPHEV_BMU_RES_MIN"] ?: return null
        if (mn <= 0 || mx < mn) return null
        val ratio = mx / mn
        val (level, title) = when {
            ratio >= 2.0 -> Level.WARN to "Есть ячейка с высоким сопротивлением"
            ratio >= 1.5 -> Level.INFO to "Сопротивление ячеек различается"
            else -> Level.OK to "Сопротивление ячеек равномерное"
        }
        val head = if (ratio < 1.15) "Внутреннее сопротивление всех ячеек почти одинаковое (%.1f–%.1f мОм). ".format(mn, mx)
        else "Худшая ячейка имеет внутреннее сопротивление в %.1f раза выше лучшей. ".format(ratio)
        return Finding(AREA_BATT, level, title,
            head +
                "Высокое сопротивление — признак старения: ячейка сильнее греется и сильнее «проседает» под нагрузкой. " +
                "Сравнивайте проверки при похожей температуре.",
            "BMU: макс./мин. внутреннее сопротивление ячеек (β: единицы не подтверждены; по просадке напряжения в поездке выходит ≈2,5 мОм на ячейку — тот же порядок)")
    }

    fun temperature(v: Map<String, Double>): List<Finding> {
        val tMax = v["X_BMU_T_MAX"]?.takeIf { it in -40.0..90.0 } ?: return emptyList()
        val tMin = v["X_BMU_T_MIN"]?.takeIf { it in -40.0..90.0 } ?: tMax
        val out = ArrayList<Finding>()
        val basis = "BMU: 50 датчиков температуры модулей (β — смещение −40 °C не подтверждено вторым источником)"
        when {
            tMax >= 50 -> out += Finding(AREA_BATT, Level.WARN, "Батарея горячая",
                "Температура батареи до %.0f °C. При такой температуре BMU ограничивает мощность, а батарея быстрее стареет. ".format(tMax) +
                    "Избегайте быстрой зарядки и активной езды до остывания.", basis)
            tMax <= 0 -> out += Finding(AREA_BATT, Level.INFO, "Батарея холодная",
                "Температура батареи %.0f °C. Мощность, рекуперация и запас хода зимой снижены — это нормально.".format(tMax), basis)
        }
        val spread = tMax - tMin
        if (spread >= 6) {
            out += Finding(AREA_BATT, if (spread >= 10) Level.WARN else Level.INFO, "Неравномерная температура батареи",
                "Разница между самым тёплым и самым холодным датчиком %.0f °C. ".format(spread) +
                    "Сразу после зарядки или поездки это бывает; если держится в покое — проверьте охлаждение батареи.", basis)
        }
        return out
    }

    // ---------- 12 V battery ----------

    fun lowVoltage(v: Map<String, Double>, adapterVolts: Double?): Finding? {
        val volts = adapterVolts?.takeIf { it in 6.0..16.0 }
            ?: v["OPHEV_BMU_OR_SUPPLY_V"]?.takeIf { it in 6.0..16.0 } ?: return null
        val (level, title, text) = when {
            volts >= 13.2 -> Triple(Level.OK, "12 В заряжается",
                "%.1f В — преобразователь DC/DC подзаряжает аккумулятор 12 В. Норма для режима READY.".format(volts))
            volts >= 12.4 -> Triple(Level.OK, "Аккумулятор 12 В в норме",
                "%.1f В. Если машина выключена — аккумулятор заряжен. В режиме READY должно быть 13,5–14,5 В.".format(volts))
            volts >= 12.0 -> Triple(Level.WARN, "Аккумулятор 12 В подразряжен",
                "%.1f В. Подзарядите: поставьте машину в READY минут на 30. ".format(volts) +
                    "Слабый 12-вольтовый аккумулятор — частая причина странных ошибок и отказа включаться у PHEV.")
            else -> Triple(Level.BAD, "Аккумулятор 12 В разряжен",
                "%.1f В — мало. Машина может не перейти в READY. Подзарядите аккумулятор и проверьте его под нагрузкой.".format(volts))
        }
        val basis = if (adapterVolts != null) "Напряжение на разъёме OBD (измеряет адаптер)" else "Питание блока BMU"
        return Finding(AREA_12V, level, title, text, basis)
    }

    // ---------- Codes ----------

    private val seriousPrefixes = listOf("P0A80", "P0AA6", "P0AA8", "P0AA9", "P1A3")

    fun codes(codes: List<TroubleCode>?, coverage: Map<String, String>? = null): List<Finding> {
        if (codes == null) return listOf(Finding(AREA_CODES, Level.INFO, "Коды не читались",
            "Нажмите «Полная проверка», чтобы прочитать коды из всех блоков.", "—"))
        val answered = coverage?.filterValues { it == "ответил" }?.keys.orEmpty()
        val silent = coverage?.filterValues { it != "ответил" }?.keys.orEmpty()
        val basis = if (coverage == null) "Чтение кодов из всех известных блоков"
        else "Ответили на запрос кодов: ${answered.size} из ${coverage.size} блоков"
        if (codes.isEmpty() && coverage != null && answered.isEmpty()) return listOf(Finding(AREA_CODES, Level.INFO,
            "Коды прочитать не удалось", "Ни один блок не ответил на запрос кодов неисправностей. " +
                "Это не значит, что ошибок нет: проверьте их сканером сервиса.", basis))
        if (codes.isEmpty()) {
            var text = if (coverage == null) "Ни один блок не сообщил о сохранённых ошибках."
            else "Ни один из ${answered.size} ответивших блоков не сообщил об ошибках."
            if (silent.isNotEmpty()) text += " Не удалось проверить: ${silent.joinToString(", ")} — для них отсутствие кодов не гарантировано."
            return listOf(Finding(AREA_CODES, if (silent.isEmpty()) Level.OK else Level.INFO,
                if (silent.isEmpty()) "Кодов неисправностей нет" else "В проверенных блоках кодов нет", text, basis))
        }
        val serious = codes.filter { c -> seriousPrefixes.any { c.code.startsWith(it) } }
        val level = if (serious.isNotEmpty()) Level.BAD else Level.WARN
        val list = codes.joinToString("\n") { c -> "• ${c.code} — ${c.description ?: "без описания"} (${c.ecu})" }
        val text = (if (serious.isNotEmpty()) "Есть коды, связанные с высоковольтной батареей или изоляцией — их стоит показать сервису.\n"
        else "Коды могли остаться после давнего события. Если они появляются снова после стирания на сервисе — ищите причину.\n") + list
        return listOf(Finding(AREA_CODES, level, "Найдено кодов: ${codes.size}", text, basis))
    }

    // ---------- History ----------

    fun historyTrends(history: List<Snapshot>, now: Long): List<Finding> {
        val out = ArrayList<Finding>()
        val caps = history.filter { it.capAh != null }
        if (caps.size >= 3) {
            val days = (caps.last().time - caps.first().time) / 86_400_000.0
            if (days >= 30) {
                val delta = caps.last().capAh!! - caps.first().capAh!!
                out += Finding(AREA_BATT, if (delta < -2) Level.WARN else Level.INFO, "Ёмкость за %.0f дн.".format(days),
                    "С первой сохранённой проверки ёмкость изменилась на %+.1f А·ч.".format(delta) +
                        if (delta < -2) " Это быстро — следите за тенденцией." else "",
                    "История проверок (${caps.size} шт.)")
            }
        }
        val diffs = history.mapNotNull { it.cellDiffV }
        if (diffs.size >= 6) {
            val first = diffs.take(3).average() * 1000
            val last = diffs.takeLast(3).average() * 1000
            if (last - first >= 10) {
                out += Finding(AREA_BATT, Level.INFO, "Разброс ячеек растёт",
                    "В начале истории в среднем %.0f мВ, в последних проверках %.0f мВ.".format(first, last),
                    "История проверок (${diffs.size} шт.)")
            }
        }
        return out
    }

    fun usage(v: Map<String, Double>): Finding? {
        val c100 = v["OPHEV_OBC_CHG_CNT_100V"] ?: return null
        val c200 = v["OPHEV_OBC_CHG_CNT_200V"] ?: 0.0
        val total = c100 + c200
        if (total <= 0) return null
        val odo = v["OPHEV_ODO"]
        val per = if (odo != null && odo > 0) " В среднем одна зарядка на %.0f км пробега.".format(odo / total) else ""
        return Finding(AREA_USE, Level.INFO, "Зарядок от розетки: %.0f".format(total),
            "Из них от 100–120 В: %.0f, от 200–240 В: %.0f.".format(c100, c200) + per,
            "Бортовое зарядное устройство (OBC)")
    }

    // ---------- helpers ----------

    /** Least-squares slope y/x. */
    fun slope(pts: List<Pair<Double, Double>>): Double {
        val mx = pts.sumOf { it.first } / pts.size
        val my = pts.sumOf { it.second } / pts.size
        val num = pts.sumOf { (it.first - mx) * (it.second - my) }
        val den = pts.sumOf { (it.first - mx) * (it.first - mx) }
        return if (abs(den) < 1e-9) 0.0 else num / den
    }

    private fun roundKm(km: Double): String = "%,d".format(((km / 1000).toLong() * 1000)).replace(',', ' ')
}
