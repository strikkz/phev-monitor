package lt.strikkz.phevmonitor.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import lt.strikkz.phevmonitor.Prefs
import lt.strikkz.phevmonitor.data.CarSession
import lt.strikkz.phevmonitor.data.PackMap
import lt.strikkz.phevmonitor.data.Value

@Composable
fun PollGroups(session: CarSession, vararg groups: String) {
    DisposableEffect(groups.toList()) {
        session.activeGroups = groups.toSet()
        onDispose { }
    }
}

@Composable
fun BatteryScreen(session: CarSession, prefs: Prefs) {
    PollGroups(session, "battery")
    val v by session.values.collectAsState()
    val db = session.db
    fun d(id: String): Double? = v[id]?.value

    val soc = d("X_BMU_SOC")
    val cap = d("OPHEV_BMU_CAP")
    val nominal = prefs.nominalAh.toDouble()
    val soh = cap?.let { it / nominal * 100 }
    val packV = d("X_BMU_PACK_V")
    val current = d("X_BMU_I")
    val power = if (packV != null && current != null) packV * current / 1000 else null

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
    ) {
        SectionCard {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                BigNumber(fmt(soc, 1, "%") ?: "—", "заряд (BMU)", Accent)
                BigNumber(
                    fmt(soh, 1, "%") ?: "—", "здоровье (SoH)",
                    when {
                        soh == null -> MaterialTheme.colorScheme.onSurface
                        soh >= 80 -> Accent
                        soh >= 65 -> Warn
                        else -> Bad
                    }
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "SoH = ёмкость ÷ %.0f А·ч (номинал, меняется в настройках)".format(nominal),
                style = MaterialTheme.typography.bodySmall, color = Muted
            )
        }

        SectionCard("Ёмкость и заряд") {
            SignalRow(db, v, "OPHEV_BMU_CAP", "Ёмкость (оценка BMU)")
            SignalRow(db, v, "OPHEV_BMU_REM_CAP", "Остаток заряда")
            // 80 cells in series, 3.7 V nominal each
            ValueRow("Энергия при полной зарядке (≈)", cap?.let { "%.1f кВт·ч".format(it * 3.7 * 80 / 1000) })
            SignalRow(db, v, "X_BMU_SOC_DISP", "Заряд для дисплея")
            SignalRow(db, v, "X_BMU_PACK_V")
            SignalRow(db, v, "X_BMU_I", "Ток (+ заряд / − разряд)")
            ValueRow("Мощность (+ заряд / − разряд)", fmt(power, 1, " кВт"))
        }

        SectionCard("Ячейки (номера 1–80, как на вкладке «Ячейки»)") {
            ValueRow("Макс.", cellText(v, "OPHEV_BMU_CELL_MAX_V", "OPHEV_BMU_CELL_MAX_ID"))
            ValueRow("Мин.", cellText(v, "OPHEV_BMU_CELL_MIN_V", "OPHEV_BMU_CELL_MIN_ID"))
            val diff = d("OPHEV_BMU_CELL_DIFF_V")
            ValueRow(
                "Разброс", diff?.let { "%.0f мВ".format(it * 1000) },
                color = diff?.let { if (it < 0.03) Accent else if (it < 0.08) Warn else Bad }
            )
            SignalRow(db, v, "OPHEV_BMU_CELL_AVG_V")
            SignalRow(db, v, "OPHEV_BMU_RES_MAX")
            SignalRow(db, v, "OPHEV_BMU_RES_MIN")
        }

        SectionCard("Температура") {
            ValueRow("Макс. температура", sensorText(v, "X_BMU_T_MAX", "X_BMU_T_MAX_ID"), beta = true)
            ValueRow("Мин. температура", sensorText(v, "X_BMU_T_MIN", "X_BMU_T_MIN_ID"), beta = true)
        }

        SectionCard("Пределы мощности") {
            SignalRow(db, v, "OPHEV_BMU_MAX_IN_P")
            SignalRow(db, v, "OPHEV_BMU_MAX_OUT_P")
        }

        SectionCard("Питание 12 В") {
            SignalRow(db, v, "OPHEV_BMU_OR_SUPPLY_V")
            SignalRow(db, v, "OPHEV_BMU_IGCT_SUPPLY_V")
        }
        Hint("β — формула найдена энтузиастами, но не подтверждена вторым источником. Сверьте с приборкой, прежде чем доверять.")
        Spacer(Modifier.height(16.dp))
    }
}

private fun cellText(v: Map<String, Value>, voltId: String, numId: String): String? {
    val volts = v[voltId]?.value ?: return null
    val n = v[numId]?.value?.toInt()?.let { PackMap.cellFromBmuId(it) }
    return "%.3f В".format(volts) + (n?.let { " (№$it, модуль ${PackMap.moduleOfCell(it)})" } ?: "")
}

private fun sensorText(v: Map<String, Value>, tId: String, numId: String): String? {
    val t = v[tId]?.value ?: return null
    val n = v[numId]?.value?.toInt()?.let { PackMap.sensorFromBmuId(it) }
    return "%.0f °C".format(t) + (n?.let { " (модуль ${PackMap.moduleOfSensor(it)})" } ?: "")
}

@Composable
fun CellsScreen(session: CarSession) {
    PollGroups(session, "cells", "battery")
    val v by session.values.collectAsState()
    val cells = (1..80).map { v["OPHEV_BMU_CELL_%02d_V".format(it)]?.value }
    val known = cells.filterNotNull().filter { it > 1.0 }
    val min = known.minOrNull()
    val max = known.maxOrNull()

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
    ) {
        SectionCard("Напряжения 80 ячеек") {
            if (known.isEmpty()) {
                Text("Нет данных. Подключитесь и включите зажигание.", color = Muted)
            } else {
                Text(
                    "мин %.3f В · макс %.3f В · разброс %.0f мВ".format(min, max, (max!! - min!!) * 1000),
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(10.dp))
                CellBars(cells, min, max)
            }
        }
        SectionCard("По модулям (8 ячеек в модуле)") {
            for (m in 0 until 10) {
                val row = cells.subList(m * 8, m * 8 + 8)
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Text("М%-2d".format(m + 1), fontFamily = FontFamily.Monospace, color = Muted,
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(end = 6.dp))
                    row.forEach { c ->
                        val color = when {
                            c == null -> Muted
                            c == min -> Cool
                            c == max -> Bad
                            else -> MaterialTheme.colorScheme.onSurface
                        }
                        Text(
                            c?.let { "%.3f".format(it) } ?: "—",
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                            color = color,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
        SectionCard("Температуры модулей (5 датчиков в модуле)  β") {
            val temps = (1..50).map { v["X_BMU_TEMP_%02d".format(it)]?.value?.takeIf { t -> t > -40 && t < 100 } }
            if (temps.all { it == null }) {
                Text("Нет данных", color = Muted)
            } else for (m in 0 until 10) {
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Text("М%-2d".format(m + 1), fontFamily = FontFamily.Monospace, color = Muted,
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(end = 6.dp))
                    temps.subList(m * 5, m * 5 + 5).forEach { t ->
                        Text(t?.let { "%.0f°".format(it) } ?: "—", fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
        SectionCard("Напряжения модулей (CMU)") {
            ((1..5) + (7..11)).forEachIndexed { m, i -> SignalRow(session.db, v, "OPHEV_CMU_${i}_V", "Модуль ${m + 1} (CMU $i)") }
        }
        Hint("Синим — самая слабая ячейка, красным — самая сильная. Модули М1–М10 соответствуют блокам CMU 1–5 и 7–11 (CMU 6 в этой батарее нет).")
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun CellBars(cells: List<Double?>, min: Double?, max: Double?) {
    val lo = (min ?: 3.5) - 0.01
    val hi = (max ?: 4.2) + 0.005
    val normal = MaterialTheme.colorScheme.primary.copy(alpha = 0.75f)
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(160.dp)
    ) {
        val w = size.width / cells.size
        cells.forEachIndexed { i, c ->
            if (c == null || c < 1.0) return@forEachIndexed
            val frac = ((c - lo) / (hi - lo)).coerceIn(0.02, 1.0).toFloat()
            val h = size.height * frac
            val color = when (c) {
                min -> Cool
                max -> Bad
                else -> normal
            }
            drawRect(color, Offset(i * w + w * 0.1f, size.height - h), Size(w * 0.8f, h))
        }
        // module separators every 8 cells
        for (m in 1 until 10) {
            val x = m * 8 * w
            drawLine(Color(0x33FFFFFF), Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
        }
    }
}
