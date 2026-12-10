package lt.strikkz.phevmonitor

import lt.strikkz.phevmonitor.data.PackMap
import lt.strikkz.phevmonitor.data.Signal
import lt.strikkz.phevmonitor.data.SignalDb
import lt.strikkz.phevmonitor.obd.Dtc
import lt.strikkz.phevmonitor.obd.Elm327
import lt.strikkz.phevmonitor.obd.IsoTp
import lt.strikkz.phevmonitor.obd.SafetyGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DecodingTest {

    /** Real BMU answer to 2101 published by "anko" on myoutlanderphev.com (headers on). */
    private val bmuLines = listOf(
        "762 10 37 61 01 82 83 0F 8B",
        "762 21 24 0F 88 03 0C 6E 52",
        "762 22 03 4D 1C 01 99 00 00",
        "762 23 00 00 00 01 00 01 30",
        "762 24 0F 0F 01 54 00 CC 9C",
        "762 25 FE 00 03 0F 88 86 8B",
        "762 26 64 00 00 00 00 00 00",
        "762 27 00 00 0F 8A 00 02 00",
    )

    private val db: SignalDb by lazy {
        val f = listOf("src/main/assets/signals.json", "app/src/main/assets/signals.json").map(::File).first { it.exists() }
        SignalDb.parse(f.readText())
    }

    private fun value(id: String, data: List<Int>): Double = db.signalsById.getValue(id).decode(data)!!

    @Test
    fun isoTpRebuildsMultiFrameAnswer() {
        val msg = IsoTp.assemble(bmuLines)["762"]
        assertNotNull(msg)
        assertEquals(0x37, msg!!.size)
        assertEquals(listOf(0x61, 0x01, 0x82), msg.take(3))
    }

    @Test
    fun isoTpWorksWithoutSpaces() {
        val msg = IsoTp.assemble(bmuLines.map { it.replace(" ", "") })["762"]
        assertEquals(0x37, msg!!.size)
    }

    @Test
    fun isoTpSingleFrameIgnoresPadding() {
        val msg = IsoTp.assemble(listOf("7E8 04 41 0C 1A F8 AA AA AA"))["7E8"]
        assertEquals(listOf(0x41, 0x0C, 0x1A, 0xF8), msg)
    }

    @Test
    fun bmuSignalsMatchForumValues() {
        val cmd = db.commands.first { it.hdr == "761" && it.request == "2101" }
        val payload = IsoTp.assemble(bmuLines)["762"]!!
        val data = cmd.dataOf(payload)!!
        assertEquals(60.0, value("X_BMU_SOC", data), 0.01)          // 0x82 / 2 - 5
        assertEquals(34.0, value("OPHEV_BMU_CAP", data), 0.01)      // 01 54 -> 34.0 Ah (forum example)
        assertEquals(20.4, value("OPHEV_BMU_REM_CAP", data), 0.01)  // 00 CC -> 20.4 Ah
        assertEquals(318.2, value("X_BMU_PACK_V", data), 0.01)      // 0C 6E -> 318.2 V
        assertEquals(3.979, value("OPHEV_BMU_CELL_MAX_V", data), 0.0001)
        assertEquals(3.976, value("OPHEV_BMU_CELL_MIN_V", data), 0.0001)
        assertEquals(36.0, value("OPHEV_BMU_CELL_MAX_ID", data), 0.0)
        assertEquals(3.0, value("OPHEV_BMU_CELL_MIN_ID", data), 0.0)
    }

    // Real answers from the user's 2017 Outlander PHEV (diagnostics file, 10 Dec 2026)
    private fun hex(s: String) = s.split(" ").map { it.toInt(16) }
    private val real2101 = hex("61 01 5F 69 0F 81 48 0F 75 12 0C 61 34 08 32 24 01 A4 00 00 00 00 00 01 00 01 30 28 28 01 6E 00 9C 5A E4 00 0C 0F 78 8B 90 64 00 00 00 00 00 00 00 00 0F 79 00 07 00")
    private val real2102 = hex("61 02 0F 7C 0F 7C 0F 7C 0F 7C 0F 81 0F 7E 0F 81 0F 7F FF FE FF FE FF FE FF FE 0F 7B 0F 81 0F 7E 0F 7E 0F 7B 0F 7B 0F 78 0F 7B FF FE FF FE FF FE FF FE 0F 79 0F 79 0F 79 0F 7B 0F 7C 0F 7B 0F 79 0F 7C FF FE FF FE FF FE FF FE 0F 79 0F 7C 0F 7E 0F 78 0F 79 0F 7C 0F 78 0F 79 FF FE FF FE FF FE FF FE 0F 7E 0F 7B 0F 7B 0F 7C 0F 7F 0F 7E 0F 7F 0F 81 FF FE FF FE FF FE FF FE FF FE FF FE FF FE FF FE FF FE FF FE FF FE FF FE FF FE FF FE FF FE FF FE 0F 81 0F 81 0F 7F 0F 82 0F 7E 0F 7F 0F 7E 0F 7C FF FE FF FE FF FE FF FE 0F 7B 0F 79 0F 7B 0F 7B 0F 7C 0F 7F 0F 7F 0F 7F FF FE FF FE FF FE FF FE 0F 82 0F 7E 0F 7C 0F 7C 0F 7B 0F 7B 0F 78 0F 78 FF FE FF FE FF FE FF FE 0F 76 0F 78 0F 78 0F 7C 0F 7E 0F 7C 0F 7F 0F 7E FF FE FF FE FF FE FF FE 0F 82 0F 7F 0F 7F 0F 82 0F 7B 0F 7F 0F 7E 0F 7F FF FE FF FE FF FE FF FE FF FE FF FE FF FE FF FE FF FE FF FE FF FE FF FE FF FE FF FE FF FE FF FE")
    private val real2103 = hex("61 03 33 33 33 33 33 FE 33 33 34 34 34 FE 34 34 34 34 33 FE 33 34 33 33 33 FE 33 33 33 33 33 FE FE FE FE FE FE FE 32 33 33 33 33 FE 33 33 33 33 33 FE 33 33 34 34 34 FE 33 33 33 33 33 FE 32 33 33 33 33 FE FE FE FE FE FE FE")

    private fun decodeAll(request: String, payload: List<Int>): Map<String, Double> {
        val cmd = db.commands.first { it.hdr == "761" && it.request == request }
        val data = cmd.dataOf(payload)!!
        return cmd.signals.associate { it.id to it.decode(data)!! }
    }

    @Test
    fun realCellsSkipEmptySlots() {
        val v = decodeAll("2102", real2102)
        val cells = (1..80).map { v.getValue("OPHEV_BMU_CELL_%02d_V".format(it)) }
        assertTrue(cells.all { it in 3.9..4.0 })
        // the pack voltage is the sum of the 80 cells
        assertEquals(316.9, cells.sum(), 0.5) // BMU pack voltage 316.9 V; cells read a moment later while charging
        assertEquals(3.958, cells[64], 0.0001) // the weakest cell in this sample
    }

    @Test
    fun realMinMaxIdsMapToCellNumbers() {
        val v21 = decodeAll("2101", real2101)
        val v22 = decodeAll("2102", real2102)
        val maxCell = PackMap.cellFromBmuId(v21.getValue("OPHEV_BMU_CELL_MAX_ID").toInt())!!
        // BMU says max 3.969 V; the 2102 answer a moment later has this cell at 3.969 V
        assertEquals(41, maxCell)
        assertEquals(3.969, v22.getValue("OPHEV_BMU_CELL_%02d_V".format(maxCell)), 0.0001)
        assertEquals(null, PackMap.cellFromBmuId(8))   // empty slot
        assertEquals(null, PackMap.cellFromBmuId(60))  // CMU 6 does not exist
    }

    @Test
    fun realTemperaturesAndCurrent() {
        val v21 = decodeAll("2101", real2101)
        val v23 = decodeAll("2103", real2103)
        val temps = (1..50).map { v23.getValue("X_BMU_TEMP_%02d".format(it)) }
        assertEquals(v21.getValue("X_BMU_T_MAX"), temps.max(), 0.0)
        assertEquals(v21.getValue("X_BMU_T_MIN"), temps.min(), 0.0)
        val maxSensor = PackMap.sensorFromBmuId(v21.getValue("X_BMU_T_MAX_ID").toInt())!!
        assertEquals(v21.getValue("X_BMU_T_MAX"), temps[maxSensor - 1], 0.0)
        // 01 A4 = 420 -> +20 A: the engine was charging the battery (forum: amps = raw - 400)
        assertEquals(20.0, v21.getValue("X_BMU_I"), 0.001)
        assertEquals(36.6, v21.getValue("OPHEV_BMU_CAP"), 0.001)
        assertEquals(316.9, v21.getValue("X_BMU_PACK_V"), 0.001)
    }

    @Test
    fun currentSignFromRealTrip() {
        // Trip log 10 Dec 2026, EV mode: hard acceleration 0x0148 at 303.3 V, regeneration 0x01D0 at 320 V
        val s = db.signalsById.getValue("X_BMU_I")
        val data = MutableList(20) { 0 }
        data[14] = 0x01; data[15] = 0x48
        assertEquals(-72.0, s.decode(data)!!, 0.0001)   // discharge is negative
        data[15] = 0xD0
        assertEquals(64.0, s.decode(data)!!, 0.0001)    // regeneration is positive
    }

    @Test
    fun negativeAnswerIsNotData() {
        val cmd = db.commands.first { it.hdr == "761" && it.request == "2101" }
        val reply = Elm327.parseReply(listOf("762037F2112"), "762")
        val payload = (reply as Elm327.Reply.Data).messages.values.first()
        assertEquals(null, cmd.dataOf(payload))
    }

    @Test
    fun noDataReply() {
        assertTrue(Elm327.parseReply(listOf("NO DATA"), "762") is Elm327.Reply.NoData)
        assertTrue(Elm327.parseReply(listOf("CAN ERROR"), "762") is Elm327.Reply.Error)
    }

    @Test
    fun bitExtraction() {
        assertEquals(0x0F8BL, Signal.extractBits(listOf(0x82, 0x83, 0x0F, 0x8B), 16, 16))
        assertEquals(1L, Signal.extractBits(listOf(0b0000_0010), 6, 1))
        assertEquals(0x563412L, Signal.extractBits(listOf(0x12, 0x34, 0x56), 0, 24, littleEndian = true))
        assertEquals(null, Signal.extractBits(listOf(0x01), 0, 16))
    }

    @Test
    fun allCommandsAreReadOnly() {
        assertTrue(db.commands.isNotEmpty())
        for (c in db.commands) assertTrue(c.key, SafetyGuard.isAllowed(c.request))
        assertTrue(SafetyGuard.isAllowed("1802FF00"))
        for (e in db.ecus) assertTrue(SafetyGuard.isAllowed("ATSH" + e.hdr) && SafetyGuard.isAllowed("ATCRA" + e.rax))
    }

    @Test
    fun safetyGuardBlocksWritesAndResets() {
        val forbidden = listOf(
            "04",           // clear OBD codes
            "14FF00",       // clear diagnostic information
            "1001", "1003", "1092", // diagnostic session
            "1101",         // ECU reset
            "2701",         // security access
            "2E010203",     // write data by identifier
            "3B0101",       // KWP write data by local id
            "2F010203",     // input/output control
            "300101",       // KWP input/output control by local id
            "3101FF00",     // routine control
            "3400", "3600", // download / transfer data
            "2101FF",       // read with extra bytes
            "XYZ",
            "ATPP0CSV00",   // adapter memory write
            "ATBRD23",      // baud change
            "ATMA",         // monitor all
            "ATSH7DF;",
        )
        for (f in forbidden) assertFalse(f, SafetyGuard.isAllowed(f))
        val allowed = listOf("2101", "21FF", "0100", "03", "07", "0902", "ATZ", "ATSP6", "ATSH761", "ATFCSD300000", "ATRV")
        for (a in allowed) assertTrue(a, SafetyGuard.isAllowed(a))
    }

    @Test
    fun dtcFormatting() {
        assertEquals("P1A30", Dtc.format(0x1A, 0x30))
        assertEquals("U0100", Dtc.format(0xC1, 0x00))
        assertEquals("C0035", Dtc.format(0x40, 0x35))
        assertEquals(listOf("P0A80"), Dtc.parseObd(listOf(0x43, 0x01, 0x0A, 0x80)))
        assertEquals(listOf("P1A30" to 0x60), Dtc.parseKwp(listOf(0x58, 0x01, 0x1A, 0x30, 0x60)))
    }
}
