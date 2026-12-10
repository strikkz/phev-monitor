package lt.strikkz.phevmonitor.obd

/**
 * The only gate between the app and the car. Every line sent to the adapter passes through [check].
 *
 * Diagnostic requests: only READ services are allowed. Anything that could write, reset, change a
 * session, unlock security, run a routine, control an actuator or clear codes is refused before it
 * reaches the adapter. Adapter (AT) commands: only a fixed list that changes how the adapter talks;
 * commands that write the adapter's own memory or change its baud rate are refused too.
 */
object SafetyGuard {

    class Blocked(message: String) : IllegalArgumentException(message)

    /** Read-only diagnostic services and the exact request lengths (bytes, incl. service byte) allowed. */
    private val readServices: Map<Int, IntRange> = mapOf(
        0x01 to 2..7,  // OBD: current data
        0x02 to 3..3,  // OBD: freeze frame (pid + frame)
        0x03 to 1..1,  // OBD: stored DTCs
        0x07 to 1..1,  // OBD: pending DTCs
        0x09 to 2..2,  // OBD: vehicle info (VIN, calibration ids)
        0x0A to 1..1,  // OBD: permanent DTCs
        0x18 to 4..4,  // KWP2000: readDiagnosticTroubleCodesByStatus
        0x1A to 2..2,  // KWP2000: readEcuIdentification
        0x21 to 2..2,  // KWP2000: readDataByLocalIdentifier
        0x22 to 3..3,  // readDataByIdentifier (single identifier)
    )

    /** AT commands allowed (upper case, without the "AT" prefix, before any argument). */
    private val atExact = setOf(
        "Z", "WS", "D", "I", "@1", "RV", "DP", "DPN",
        "E0", "E1", "L0", "L1", "S0", "S1", "H0", "H1",
        "CAF0", "CAF1", "AT0", "AT1", "AT2", "FCSM0", "FCSM1", "AR",
    )

    /** AT commands with an argument: prefix -> regex for the argument. */
    private val atWithArg = linkedMapOf(
        "FCSH" to Regex("[0-9A-F]{3}"),
        "FCSD" to Regex("[0-9A-F]{2,10}"),
        "CRA" to Regex("[0-9A-F]{3}"),
        "SH" to Regex("[0-9A-F]{3}"),
        "SP" to Regex("A?[0-9A-C]"),
        "ST" to Regex("[0-9A-F]{2}"),
    )

    fun check(line: String): String {
        val cmd = line.trim().uppercase().replace(" ", "")
        if (cmd.isEmpty()) throw Blocked("Пустая команда")
        return if (cmd.startsWith("AT")) checkAt(cmd) else checkRequest(cmd)
    }

    fun isAllowed(line: String): Boolean = try {
        check(line); true
    } catch (e: Blocked) {
        false
    }

    private fun checkAt(cmd: String): String {
        val body = cmd.removePrefix("AT")
        if (body in atExact) return cmd
        for ((prefix, arg) in atWithArg) {
            if (body.startsWith(prefix) && arg.matches(body.removePrefix(prefix))) return cmd
        }
        throw Blocked("Команда адаптера $cmd не в списке разрешённых")
    }

    private fun checkRequest(cmd: String): String {
        if (!cmd.matches(Regex("([0-9A-F]{2})+"))) throw Blocked("Запрос должен быть в HEX: $cmd")
        val bytes = cmd.chunked(2).map { it.toInt(16) }
        val svc = bytes[0]
        val lengths = readServices[svc]
            ?: throw Blocked("Сервис %02X не является чтением — запрещён".format(svc))
        if (bytes.size !in lengths) throw Blocked("Неверная длина запроса для сервиса %02X".format(svc))
        return cmd
    }
}
