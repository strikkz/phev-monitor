package lt.strikkz.phevmonitor.obd

data class TroubleCode(val code: String, val ecu: String, val status: String, val description: String?)

object Dtc {

    /** Two bytes -> "P1A30" (SAE J2012 format, also used by Mitsubishi). */
    fun format(hi: Int, lo: Int): String {
        val letter = "PCBU"[(hi shr 6) and 0x03]
        val d1 = (hi shr 4) and 0x03
        return "%c%d%X%02X".format(letter, d1, hi and 0x0F, lo)
    }

    /** OBD mode 03/07/0A answer: 43 [count] hi lo hi lo ... (CAN). */
    fun parseObd(payload: List<Int>): List<String> {
        if (payload.size < 2) return emptyList()
        val body = payload.drop(2)
        return body.chunked(2).filter { it.size == 2 && (it[0] != 0 || it[1] != 0) }.map { format(it[0], it[1]) }
    }

    /** KWP2000 readDTCByStatus answer: 58 [count] (hi lo status)*count. */
    fun parseKwp(payload: List<Int>): List<Pair<String, Int>> {
        if (payload.size < 2 || payload[0] != 0x58) return emptyList()
        val count = payload[1]
        return payload.drop(2).chunked(3).take(count).filter { it.size == 3 }.map { format(it[0], it[1]) to it[2] }
    }

    fun describe(code: String): String? = KNOWN[code]

    /** Short Russian descriptions for common Outlander PHEV codes (service manual group 54). */
    private val KNOWN = mapOf(
        "P0A80" to "Неисправность ячейки батареи (BMU)",
        "P1A2D" to "Вентилятор охлаждения батареи (BMU)",
        "P1A30" to "Низкое напряжение ячейки (BMU)",
        "P1A31" to "Высокое напряжение ячейки (BMU)",
        "P1A32" to "Температура батареи (BMU)",
        "P1A33" to "Датчик напряжения ячеек (BMU)",
        "P1A34" to "Датчик температуры батареи (BMU)",
        "P1A38" to "Ошибка числа ячеек (BMU)",
        "P1A39" to "Ошибка сигнала степени заряда (BMU)",
        "P1A3D" to "Опорное напряжение АЦП переднего мотора (FMCU)",
        "P0AA6" to "Утечка изоляции высоковольтной системы",
        "P0AA8" to "Цепь датчика утечки — обрыв",
        "P0AA9" to "Цепь датчика утечки — замыкание",
    )
}
