package lt.strikkz.phevmonitor.data

import org.json.JSONObject

data class Signal(
    val id: String,
    val name: String,
    val group: String,
    val bix: Int,
    val len: Int,
    val mul: Double,
    val div: Double,
    val add: Double,
    val littleEndian: Boolean,
    val unit: String,
    val beta: Boolean,
    val signed: Boolean = false,
) {
    /** Decodes this signal from the data bytes that follow the response echo. Null if too short. */
    fun decode(data: List<Int>): Double? {
        var raw = extractBits(data, bix, len, littleEndian) ?: return null
        if (signed && len in 2..62 && raw >= (1L shl (len - 1))) raw -= (1L shl len)
        return raw.toDouble() * mul / div + add
    }

    companion object {
        /** Bits are numbered from the most significant bit of the first byte (OBDb convention). */
        fun extractBits(data: List<Int>, bix: Int, len: Int, littleEndian: Boolean = false): Long? {
            if (len <= 0 || bix < 0 || (bix + len + 7) / 8 > data.size) return null
            if (littleEndian && bix % 8 == 0 && len % 8 == 0) {
                var v = 0L
                val start = bix / 8
                for (i in (len / 8 - 1) downTo 0) v = (v shl 8) or (data[start + i].toLong() and 0xFF)
                return v
            }
            var v = 0L
            for (i in 0 until len) {
                val bit = bix + i
                val b = (data[bit / 8] shr (7 - bit % 8)) and 1
                v = (v shl 1) or b.toLong()
            }
            return v
        }
    }
}

data class Command(
    val hdr: String,
    val rax: String,
    val service: String,
    val pid: String,
    val freqSeconds: Double,
    val signals: List<Signal>,
) {
    val request: String get() = service + pid
    val key: String get() = "$hdr/$request"
    /** Number of echo bytes in a positive response before the data (service byte + pid bytes). */
    val echoLength: Int get() = 1 + pid.length / 2

    /** Data bytes after the echo, or null if [payload] is not a positive answer to this command. */
    fun dataOf(payload: List<Int>): List<Int>? {
        if (payload.size < echoLength) return null
        if (payload[0] != service.toInt(16) + 0x40) return null
        val pidBytes = pid.chunked(2).map { it.toInt(16) }
        for (i in pidBytes.indices) if (payload[1 + i] != pidBytes[i]) return null
        return payload.drop(echoLength)
    }
}

data class Ecu(val hdr: String, val rax: String, val name: String)

class SignalDb(val ecus: List<Ecu>, val commands: List<Command>) {
    val signalsById: Map<String, Signal> = commands.flatMap { it.signals }.associateBy { it.id }
    val commandBySignal: Map<String, Command> =
        commands.flatMap { c -> c.signals.map { it.id to c } }.toMap()

    fun commandsForGroups(groups: Set<String>): List<Command> =
        commands.filter { c -> c.signals.any { it.group in groups } }

    fun ecuName(hdr: String): String = ecus.firstOrNull { it.hdr == hdr }?.name ?: hdr

    companion object {
        fun parse(json: String): SignalDb {
            val root = JSONObject(json)
            val ecus = root.getJSONArray("ecus").let { a ->
                (0 until a.length()).map { i ->
                    val o = a.getJSONObject(i)
                    Ecu(o.getString("hdr"), o.getString("rax"), o.getString("name"))
                }
            }
            val cmds = root.getJSONArray("commands").let { a ->
                (0 until a.length()).map { i ->
                    val o = a.getJSONObject(i)
                    val sigs = o.getJSONArray("signals").let { sa ->
                        (0 until sa.length()).map { j ->
                            val s = sa.getJSONObject(j)
                            Signal(
                                id = s.getString("id"),
                                name = s.getString("name"),
                                group = s.optString("group", "other"),
                                bix = s.optInt("bix", 0),
                                len = s.getInt("len"),
                                mul = s.optDouble("mul", 1.0),
                                div = s.optDouble("div", 1.0),
                                add = s.optDouble("add", 0.0),
                                littleEndian = s.optBoolean("le", false),
                                unit = s.optString("unit", "scalar"),
                                beta = s.optBoolean("beta", false),
                                signed = s.optBoolean("signed", false),
                            )
                        }
                    }
                    Command(
                        hdr = o.getString("hdr"),
                        rax = o.getString("rax"),
                        service = o.getString("svc"),
                        pid = o.getString("pid"),
                        freqSeconds = o.optDouble("freq", 1.0),
                        signals = sigs,
                    )
                }
            }
            return SignalDb(ecus, cmds)
        }
    }
}

object Units {
    fun format(value: Double, unit: String): String {
        fun n(d: Int) = "%.${d}f".format(value)
        return when (unit) {
            "volts" -> if (value < 10) n(3) + " В" else n(1) + " В"
            "celsius" -> n(0) + " °C"
            "percent" -> n(1) + " %"
            "ampereHours" -> n(1) + " А·ч"
            "kilowatts" -> n(2) + " кВт"
            "watts" -> n(0) + " Вт"
            "amps" -> n(1) + " А"
            "megaohms" -> n(1) + " мОм"
            "rpm" -> n(0) + " об/мин"
            "kilometersPerHour" -> n(0) + " км/ч"
            "kilometers" -> n(0) + " км"
            "psi" -> "%.2f бар".format(value * 0.0689476)
            "bars" -> n(0) + " бар"
            "kilopascal" -> n(1) + " кПа"
            "milliseconds" -> n(2) + " мс"
            "minutes" -> n(0) + " мин"
            "seconds" -> n(0) + " с"
            "degrees" -> n(1) + "°"
            "liters" -> n(0) + " л"
            "metersPerSecondSquared" -> n(2) + " м/с²"
            "offon" -> if (value >= 0.5) "вкл" else "выкл"
            else -> if (value == Math.floor(value) && Math.abs(value) < 1e9) "%.0f".format(value) else n(2)
        }
    }
}

/**
 * Battery layout of the first-generation Outlander PHEV, checked on real data from a 2017 car:
 * 10 modules (CMU 1–5 and 7–11; there is no CMU 6), 8 cells and 5 temperature sensors each.
 * The BMU reports min/max cell and sensor as 0-based slot numbers: 12 slots per module for cells,
 * 6 slots per module for temperature sensors.
 */
object PackMap {
    private val modules = listOf(0, 1, 2, 3, 4, 6, 7, 8, 9, 10)

    /** BMU cell id (slot) -> cell number 1..80 as shown in the app, or null. */
    fun cellFromBmuId(id: Int): Int? {
        val r = modules.indexOf(id / 12)
        val p = id % 12
        return if (r < 0 || p > 7) null else r * 8 + p + 1
    }

    /** BMU temperature sensor id (slot) -> sensor number 1..50, or null. */
    fun sensorFromBmuId(id: Int): Int? {
        val r = modules.indexOf(id / 6)
        val p = id % 6
        return if (r < 0 || p > 4) null else r * 5 + p + 1
    }

    /** Module 1..10 of cell 1..80. */
    fun moduleOfCell(n: Int): Int = (n - 1) / 8 + 1

    /** Module 1..10 of temperature sensor 1..50. */
    fun moduleOfSensor(n: Int): Int = (n - 1) / 5 + 1
}
