package lt.strikkz.phevmonitor.data

import java.io.File
import java.util.Locale

/** One saved state of the car, written after each full check. Missing values are null. */
data class Snapshot(
    val time: Long,
    val odoKm: Double?,
    val socPct: Double?,
    val capAh: Double?,
    val cellMinV: Double?,
    val cellMaxV: Double?,
    val cellDiffV: Double?,
    val cellMinId: Int?,
    val cellMaxId: Int?,
    val resMax: Double?,
    val resMin: Double?,
    val tMax: Double?,
    val tMin: Double?,
    val v12: Double?,
    val codes: Int?,
)

/** Snapshots in a small CSV file (one line per check). Readable in Excel too. */
class HistoryStore(private val file: File) {

    fun load(): List<Snapshot> {
        if (!file.exists()) return emptyList()
        return file.readLines().drop(1).mapNotNull { parse(it) }.sortedBy { it.time }
    }

    fun add(s: Snapshot) {
        if (!file.exists()) {
            file.parentFile?.mkdirs()
            file.writeText(HEADER + "\n")
        }
        file.appendText(format(s) + "\n")
    }

    fun clear() {
        file.delete()
    }

    companion object {
        const val HEADER = "time;odo_km;soc_pct;cap_ah;cell_min_v;cell_max_v;cell_diff_v;cell_min_id;cell_max_id;" +
            "res_max;res_min;t_max;t_min;v12;codes"

        fun format(s: Snapshot): String {
            fun d(v: Double?) = v?.let { String.format(Locale.US, "%.4f", it) } ?: ""
            fun i(v: Int?) = v?.toString() ?: ""
            return listOf(
                s.time.toString(), d(s.odoKm), d(s.socPct), d(s.capAh), d(s.cellMinV), d(s.cellMaxV), d(s.cellDiffV),
                i(s.cellMinId), i(s.cellMaxId), d(s.resMax), d(s.resMin), d(s.tMax), d(s.tMin), d(s.v12), i(s.codes)
            ).joinToString(";")
        }

        fun parse(line: String): Snapshot? {
            val p = line.split(";")
            if (p.size < 15) return null
            fun d(i: Int) = p[i].toDoubleOrNull()
            fun n(i: Int) = p[i].toIntOrNull()
            val t = p[0].toLongOrNull() ?: return null
            return Snapshot(t, d(1), d(2), d(3), d(4), d(5), d(6), n(7), n(8), d(9), d(10), d(11), d(12), d(13), n(14))
        }
    }
}
