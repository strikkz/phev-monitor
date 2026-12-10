package lt.strikkz.phevmonitor.obd

/**
 * Rebuilds ISO 15765-2 messages from ELM327 output with headers on (ATH1), e.g.
 *   762 10 37 61 01 82 83 0F 8B
 *   762 21 24 0F 88 03 0C 6E 52
 * Spaces may be on or off. Returns the payload (service response byte first) per CAN id.
 */
object IsoTp {

    data class Frame(val canId: String, val bytes: List<Int>)

    fun parseLine(line: String): Frame? {
        val s = line.trim().uppercase().replace(" ", "")
        if (s.length < 5 || !s.matches(Regex("[0-9A-F]+"))) return null
        val id = s.substring(0, 3)
        val rest = s.substring(3)
        if (rest.length % 2 != 0) return null
        return Frame(id, rest.chunked(2).map { it.toInt(16) })
    }

    /** All complete messages in [lines], keyed by CAN id (first message per id wins). */
    fun assemble(lines: List<String>): Map<String, List<Int>> {
        val result = LinkedHashMap<String, List<Int>>()
        val pending = HashMap<String, Pending>()
        for (line in lines) {
            val f = parseLine(line) ?: continue
            if (f.bytes.isEmpty() || result.containsKey(f.canId)) continue
            val pci = f.bytes[0]
            when (pci shr 4) {
                0 -> { // single frame
                    val len = pci and 0x0F
                    if (len in 1..(f.bytes.size - 1)) result[f.canId] = f.bytes.subList(1, 1 + len)
                }
                1 -> { // first frame
                    if (f.bytes.size < 2) continue
                    val len = ((pci and 0x0F) shl 8) or f.bytes[1]
                    val p = Pending(len, 1)
                    p.data.addAll(f.bytes.drop(2))
                    pending[f.canId] = p
                    if (p.data.size >= len) result[f.canId] = p.data.take(len)
                }
                2 -> { // consecutive frame
                    val p = pending[f.canId] ?: continue
                    val seq = pci and 0x0F
                    if (seq != p.nextSeq) { pending.remove(f.canId); continue } // lost a frame
                    p.nextSeq = (seq + 1) and 0x0F
                    p.data.addAll(f.bytes.drop(1))
                    if (p.data.size >= p.length) {
                        result[f.canId] = p.data.take(p.length)
                        pending.remove(f.canId)
                    }
                }
            }
        }
        return result
    }

    private class Pending(val length: Int, var nextSeq: Int) {
        val data = ArrayList<Int>()
    }
}
