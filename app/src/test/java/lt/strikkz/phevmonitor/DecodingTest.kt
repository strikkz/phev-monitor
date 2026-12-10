package lt.strikkz.phevmonitor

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
