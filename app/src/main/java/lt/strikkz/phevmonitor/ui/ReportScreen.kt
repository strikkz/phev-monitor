package lt.strikkz.phevmonitor.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import lt.strikkz.phevmonitor.Prefs
import lt.strikkz.phevmonitor.data.Analysis
import lt.strikkz.phevmonitor.data.CarSession
import lt.strikkz.phevmonitor.data.Finding
import lt.strikkz.phevmonitor.data.Level
import lt.strikkz.phevmonitor.data.LinkState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun levelColor(l: Level): Color = when (l) {
    Level.OK -> Accent
    Level.INFO -> Cool
    Level.WARN -> Warn
    Level.BAD -> Bad
}

@Composable
fun ReportScreen(session: CarSession, prefs: Prefs) {
    PollGroups(session, "battery")
    val values by session.values.collectAsState()
    val codes by session.codes.collectAsState()
    val lastCheck by session.lastCheck.collectAsState()
    val state by session.state.collectAsState()
    var historyVersion by remember { mutableIntStateOf(0) }
    val nominal = prefs.nominalAh.toDouble()
    val report = remember(values, codes, lastCheck, state, historyVersion) { session.report(nominal) }
    val history = remember(lastCheck, historyVersion) { session.history.load() }
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val connected = state is LinkState.Connected

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(14.dp).background(levelColor(report.overall), CircleShape))
                    Spacer(Modifier.width(10.dp))
                    Text(report.summary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    lastCheck?.let { "Полная проверка: " + SimpleDateFormat("d MMM, HH:mm", Locale("ru")).format(Date(it)) }
                        ?: "Полная проверка ещё не проводилась. Выводы ниже — по тому, что уже прочитано.",
                    style = MaterialTheme.typography.bodySmall, color = Muted
                )
                Spacer(Modifier.height(10.dp))
                Button(enabled = connected && !running, onClick = {
                    running = true; error = null
                    scope.launch {
                        try {
                            session.fullCheck { progress = it }
                        } catch (e: Exception) {
                            error = e.message
                        }
                        running = false
                        historyVersion++
                    }
                }) { Text(if (running) "Проверяю…" else "Полная проверка") }
                if (!connected) Text("Сначала подключитесь к адаптеру.", style = MaterialTheme.typography.bodySmall, color = Muted)
                if (running) {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(progress, style = MaterialTheme.typography.bodySmall, color = Muted)
                }
                error?.let { Text(it, color = Bad) }
            }
        }

        val byArea = report.findings.groupBy { it.area }
        byArea.forEach { (area, list) ->
            item(key = "area-$area") {
                SectionCard(area) {
                    list.forEachIndexed { i, f ->
                        if (i > 0) Spacer(Modifier.height(12.dp))
                        FindingView(f)
                    }
                }
            }
        }

        item(key = "charts") {
            val cal = Analysis.calibrations(values.mapValues { it.value.value })
            if (cal.size >= 2) {
                SectionCard("Калибровки ёмкости BMU: А·ч по пробегу") {
                    LineChart(cal.map { it.first to it.second }, nominal * 0.7)
                    Text("Пунктир — 70 % номинала", style = MaterialTheme.typography.bodySmall, color = Muted)
                }
            }
            val caps = history.mapNotNull { s -> s.capAh?.let { s.time.toDouble() to it } }
            SectionCard("История проверок: ${history.size}") {
                if (caps.size >= 2) {
                    LineChart(caps, null)
                    Text("Ёмкость (А·ч) по датам проверок", style = MaterialTheme.typography.bodySmall, color = Muted)
                } else {
                    Text(
                        "Каждая полная проверка сохраняется. Делайте её, например, раз в неделю — " +
                            "через несколько недель здесь появятся тренды.",
                        style = MaterialTheme.typography.bodySmall, color = Muted
                    )
                }
                if (history.isNotEmpty()) {
                    TextButton(onClick = { session.history.clear(); historyVersion++ }) { Text("Очистить историю") }
                }
            }
            Hint("Выводы — подсказка, а не диагноз сервиса. У каждого указано, на каких данных он основан.")
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun FindingView(f: Finding) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).background(levelColor(f.level), CircleShape))
            Spacer(Modifier.width(8.dp))
            Text(f.title, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(f.level.label, style = MaterialTheme.typography.labelSmall, color = levelColor(f.level))
        }
        Spacer(Modifier.height(4.dp))
        Text(f.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(2.dp))
        Text("Основание: ${f.basis}", style = MaterialTheme.typography.bodySmall, color = Muted)
    }
}

/** Minimal line chart with min/max labels and an optional dashed reference line. */
@Composable
private fun LineChart(points: List<Pair<Double, Double>>, reference: Double?) {
    val pts = points.sortedBy { it.first }
    val yMin = (pts.minOf { it.second }.let { if (reference != null) minOf(it, reference) else it }) - 0.5
    val yMax = pts.maxOf { it.second } + 0.5
    val xMin = pts.first().first
    val xMax = pts.last().first.let { if (it == xMin) xMin + 1 else it }
    val line = Accent
    val grid = Color(0x33FFFFFF)
    Column {
        Text("%.1f".format(yMax), style = MaterialTheme.typography.labelSmall, color = Muted)
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(120.dp)
                .padding(vertical = 4.dp)
        ) {
            fun x(v: Double) = ((v - xMin) / (xMax - xMin) * size.width).toFloat()
            fun y(v: Double) = (size.height - (v - yMin) / (yMax - yMin) * size.height).toFloat()
            drawLine(grid, Offset(0f, size.height), Offset(size.width, size.height))
            if (reference != null) {
                val ry = y(reference)
                var sx = 0f
                while (sx < size.width) {
                    drawLine(Warn, Offset(sx, ry), Offset(minOf(sx + 10f, size.width), ry), strokeWidth = 2f)
                    sx += 20f
                }
            }
            for (i in 1 until pts.size) {
                drawLine(line, Offset(x(pts[i - 1].first), y(pts[i - 1].second)),
                    Offset(x(pts[i].first), y(pts[i].second)), strokeWidth = 4f)
            }
            pts.forEach { p ->
                drawCircle(line, radius = 6f, center = Offset(x(p.first), y(p.second)))
                drawCircle(Color.Black, radius = 6f, center = Offset(x(p.first), y(p.second)), style = Stroke(1.5f))
            }
        }
        Text("%.1f".format(yMin), style = MaterialTheme.typography.labelSmall, color = Muted)
    }
}
