package lt.strikkz.phevmonitor

import lt.strikkz.phevmonitor.data.Analysis
import lt.strikkz.phevmonitor.data.AnalysisInput
import lt.strikkz.phevmonitor.data.HistoryStore
import lt.strikkz.phevmonitor.data.Level
import lt.strikkz.phevmonitor.data.Snapshot
import lt.strikkz.phevmonitor.obd.TroubleCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnalysisTest {

    private fun cells(base: Double, overrides: Map<Int, Double> = emptyMap()): Map<String, Double> =
        (1..80).associate { "OPHEV_BMU_CELL_%02d_V".format(it) to (overrides[it] ?: (base + (it % 3) * 0.001)) }

    private fun snap(day: Int, cap: Double?, diff: Double?, minId: Int?) = Snapshot(
        time = day * 86_400_000L, odoKm = null, socPct = null, capAh = cap, cellMinV = null, cellMaxV = null,
        cellDiffV = diff, cellMinId = minId, cellMaxId = null, resMax = null, resMin = null, tMax = null, tMin = null,
        v12 = null, codes = null)

    @Test
    fun healthyCar() {
        val v = mapOf(
            "OPHEV_BMU_CAP" to 38.5, "OPHEV_BMU_CELL_DIFF_V" to 0.008,
            "X_BMU_SOC" to 70.0, "OPHEV_BMU_RES_MAX" to 1.4, "OPHEV_BMU_RES_MIN" to 1.1,
        ) + cells(3.9)
        val r = Analysis.run(AnalysisInput(v, 40.0, 12.6, emptyList(), emptyList()))
        assertEquals(Level.OK, r.overall)
        assertTrue(r.findings.any { it.title.contains("почти как новая") })
    }

    @Test
    fun sohLevels() {
        assertEquals(Level.OK, Analysis.capacity(mapOf("OPHEV_BMU_CAP" to 35.0), 40.0)!!.level)   // 87.5 %
        assertEquals(Level.INFO, Analysis.capacity(mapOf("OPHEV_BMU_CAP" to 31.0), 40.0)!!.level) // 77.5 %
        assertEquals(Level.WARN, Analysis.capacity(mapOf("OPHEV_BMU_CAP" to 28.0), 40.0)!!.level) // 70 %
        assertEquals(Level.BAD, Analysis.capacity(mapOf("OPHEV_BMU_CAP" to 24.0), 40.0)!!.level)  // 60 %
    }

    @Test
    fun spreadLevels() {
        assertEquals(Level.OK, Analysis.balance(mapOf("OPHEV_BMU_CELL_DIFF_V" to 0.011))!!.level)
        val info = Analysis.balance(mapOf("OPHEV_BMU_CELL_DIFF_V" to 0.035, "X_BMU_SOC" to 15.0))!!
        assertEquals(Level.INFO, info.level)
        assertTrue(info.text.contains("низком заряде"))
        assertEquals(Level.WARN, Analysis.balance(mapOf("OPHEV_BMU_CELL_DIFF_V" to 0.08))!!.level)
        assertEquals(Level.BAD, Analysis.balance(mapOf("OPHEV_BMU_CELL_DIFF_V" to 0.15))!!.level)
    }

    @Test
    fun emptyCalibrationHistory() {
        val v = (1..10).flatMap { listOf("X_DBCAM${it}_KM" to 0.0, "X_DBCAM${it}_AH" to 40.0) }.toMap()
        val f = Analysis.calibrationTrend(v, 40.0)
        assertEquals(1, f.size)
        assertTrue(f[0].title.contains("не сохранил"))
    }

    @Test
    fun findsWeakCell() {
        val f = Analysis.weakCells(cells(3.9, mapOf(36 to 3.86)), emptyList())
        assertEquals(1, f.size)
        assertTrue(f[0].text.contains("№36"))
        assertTrue(Analysis.weakCells(cells(3.9), emptyList()).isEmpty())
    }

    @Test
    fun persistentWeakCellFromHistory() {
        val h = listOf(snap(1, 36.0, 0.025, 12), snap(5, 36.0, 0.026, 12), snap(9, 36.0, 0.03, 40), snap(12, 36.0, 0.03, 12))
        val f = Analysis.weakCells(mapOf("OPHEV_BMU_CELL_DIFF_V" to 0.03), h)
        assertTrue(f.any { it.title.contains("№12") && it.level == Level.WARN })
    }

    @Test
    fun calibrationTrendAndForecast() {
        val v = mapOf(
            "X_DBCAM1_KM" to 20000.0, "X_DBCAM1_AH" to 38.0,
            "X_DBCAM2_KM" to 40000.0, "X_DBCAM2_AH" to 36.0,
            "X_DBCAM3_KM" to 60000.0, "X_DBCAM3_AH" to 34.0,
            "X_DBCAM4_KM" to 0.0, "X_DBCAM4_AH" to 40.0, // empty slot
            "OPHEV_ODO" to 75000.0,
        )
        assertEquals(-0.0001, Analysis.slope(Analysis.calibrations(v)), 1e-9) // -1 Ah / 10 000 km
        val f = Analysis.calibrationTrend(v, 40.0)
        val trend = f.first { it.title == "Темп износа" }
        assertTrue(trend.text.contains("1,0") || trend.text.contains("1.0"))
        // 34 Ah -> 28 Ah at 1 Ah / 10 000 km = +60 000 km -> 120 000 km
        assertTrue(trend.text, trend.text.contains("120"))
        assertTrue(f.any { it.title.contains("давно не пересчитывалась") })
    }

    @Test
    fun twelveVolt() {
        assertEquals(Level.OK, Analysis.lowVoltage(emptyMap(), 14.1)!!.level)
        assertEquals(Level.OK, Analysis.lowVoltage(emptyMap(), 12.6)!!.level)
        assertEquals(Level.WARN, Analysis.lowVoltage(emptyMap(), 12.2)!!.level)
        assertEquals(Level.BAD, Analysis.lowVoltage(emptyMap(), 11.6)!!.level)
        assertEquals(null, Analysis.lowVoltage(emptyMap(), null))
    }

    @Test
    fun seriousCodesAreProblems() {
        val r = Analysis.codes(listOf(TroubleCode("P0AA6", "PHEV-ECU", "", null)))
        assertEquals(Level.BAD, r[0].level)
        assertEquals(Level.WARN, Analysis.codes(listOf(TroubleCode("U0100", "ABS", "", null)))[0].level)
        assertEquals(Level.INFO, Analysis.codes(null)[0].level)
    }

    @Test
    fun codesOnlyClaimWhatWasChecked() {
        val all = Analysis.codes(emptyList(), mapOf("BMU" to "ответил", "ABS" to "ответил"))[0]
        assertEquals(Level.OK, all.level)
        val part = Analysis.codes(emptyList(), mapOf("BMU" to "ответил", "AWC" to "нет ответа"))[0]
        assertEquals(Level.INFO, part.level)
        assertTrue(part.text.contains("AWC"))
        val none = Analysis.codes(emptyList(), mapOf("BMU" to "нет ответа"))[0]
        assertEquals("Коды прочитать не удалось", none.title)
    }

    @Test
    fun noBatteryData() {
        val r = Analysis.run(AnalysisInput(emptyMap(), 40.0, null, null, emptyList()))
        assertTrue(r.findings.any { it.title == "Нет данных батареи" })
    }

    @Test
    fun historyCsvRoundTrip() {
        val s = Snapshot(123L, 75000.5, 60.0, 34.1, 3.9, 3.95, 0.05, 36, 3, 1.4, 1.1, 22.0, 20.0, 12.6, 0)
        assertEquals(s, HistoryStore.parse(HistoryStore.format(s)))
        val empty = snap(1, null, null, null)
        assertEquals(empty, HistoryStore.parse(HistoryStore.format(empty)))
    }

    @Test
    fun capacityHistoryTrend() {
        val h = listOf(snap(0, 36.0, null, null), snap(20, 35.5, null, null), snap(60, 33.5, null, null))
        val f = Analysis.historyTrends(h, 60 * 86_400_000L)
        assertEquals(Level.WARN, f[0].level)
    }
}
