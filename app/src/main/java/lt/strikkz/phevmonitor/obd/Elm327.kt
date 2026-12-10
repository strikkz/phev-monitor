package lt.strikkz.phevmonitor.obd

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Talks the ELM327 text protocol over a [Transport]. Every line goes through [SafetyGuard]. */
class Elm327(private val transport: Transport, private val log: (String) -> Unit = {}) {

    sealed class Reply {
        /** Complete messages keyed by responding CAN id. Payload starts with the response service byte. */
        data class Data(val messages: Map<String, List<Int>>, val raw: List<String>) : Reply()
        data class NoData(val raw: List<String>) : Reply()
        data class Error(val text: String, val raw: List<String>) : Reply()
    }

    private val mutex = Mutex()
    private var header: String? = null
    private var receiveFilter: String? = null
    var version: String = ""
        private set
    var supportsFlowControl = true
        private set
    var supportsCra = true
        private set
    private var noPrompt = 0

    /** Sends one line and returns the text lines up to the '>' prompt. */
    suspend fun command(line: String, timeoutMs: Long = 3000): List<String> = mutex.withLock { exchange(line, timeoutMs) }

    private suspend fun exchange(line: String, timeoutMs: Long): List<String> {
        val safe = SafetyGuard.check(line)
        // Drop anything left over from a previous answer.
        while (true) { transport.read(5) ?: break }
        log("> $safe")
        transport.write((safe + "\r").toByteArray(Charsets.US_ASCII))
        val sb = StringBuilder()
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) break
            val chunk = transport.read(left) ?: break
            sb.append(String(chunk, Charsets.US_ASCII))
            if (sb.contains('>')) break
        }
        if (sb.contains('>')) noPrompt = 0 else if (++noPrompt >= 4) {
            throw IllegalStateException("Адаптер перестал отвечать")
        }
        val text = sb.toString().substringBefore('>')
        val lines = text.split('\r', '\n').map { it.trim() }.filter { it.isNotEmpty() && it != safe }
        log("< " + lines.joinToString(" | "))
        return lines
    }

    suspend fun init(): String = mutex.withLock {
        exchange("ATZ", 4000)
        delay(500)
        exchange("ATE0", 2000)
        exchange("ATL0", 2000)
        exchange("ATS0", 2000)
        exchange("ATH1", 2000)
        exchange("ATCAF1", 2000)
        exchange("ATAT1", 2000)
        val sp = exchange("ATSP6", 2000)
        if (sp.none { it.contains("OK") }) throw IllegalStateException("Адаптер не принял протокол CAN 11 бит 500 кбит/с")
        version = exchange("ATI", 2000).joinToString(" ")
        supportsFlowControl = exchange("ATFCSM0", 2000).any { it.contains("OK") }
        supportsCra = exchange("ATCRA7E8", 2000).any { it.contains("OK") }
        header = null
        receiveFilter = null
        version
    }

    /** Battery voltage measured by the adapter (OBD pin 16), e.g. "12.6V". */
    suspend fun voltage(): String? = command("ATRV", 2000).firstOrNull { it.endsWith("V") }

    /**
     * Sends a diagnostic request to ECU [hdr] and waits for an answer from [rax].
     * [request] is hex without spaces, e.g. "2101".
     */
    suspend fun request(hdr: String, rax: String, request: String, timeoutMs: Long = 3000): Reply = mutex.withLock {
        SafetyGuard.check(request)
        if (header != hdr) {
            exchange("ATSH$hdr", 2000)
            if (supportsFlowControl) {
                exchange("ATFCSH$hdr", 2000)
                exchange("ATFCSD300000", 2000)
                exchange("ATFCSM1", 2000)
            }
            header = hdr
        }
        if (supportsCra && receiveFilter != rax) {
            exchange("ATCRA$rax", 2000)
            receiveFilter = rax
        }
        val lines = exchange(request, timeoutMs)
        parseReply(lines, rax)
    }

    companion object {
        private val errorWords = listOf("NO DATA", "CAN ERROR", "BUFFER FULL", "BUS ERROR", "BUS BUSY",
            "STOPPED", "UNABLE TO CONNECT", "FB ERROR", "DATA ERROR", "<RX ERROR", "ACT ALERT", "LV RESET", "?")

        fun parseReply(lines: List<String>, rax: String?): Reply {
            val clean = lines.filter { !it.startsWith("SEARCHING") }
            if (clean.isEmpty() || clean.any { it.contains("NO DATA") }) return Reply.NoData(lines)
            val messages = IsoTp.assemble(clean).let { all ->
                if (rax == null) all else all.filterKeys { it.equals(rax, ignoreCase = true) }
            }
            if (messages.isNotEmpty()) return Reply.Data(messages, lines)
            val err = clean.firstOrNull { l -> errorWords.any { l.contains(it) } }
            return if (err != null) Reply.Error(err, lines) else Reply.NoData(lines)
        }
    }
}
