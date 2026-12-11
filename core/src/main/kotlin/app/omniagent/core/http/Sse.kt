package app.omniagent.core.http

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader

class SseEvent(val event: String?, val data: String, val id: String? = null)

/**
 * Minimal Server-Sent Events reader (WHATWG rules): lines end with LF, CRLF or CR, a blank line
 * dispatches the event, lines starting with ':' are comments, multiple data lines are joined with LF.
 * [next] blocks; call it from an IO dispatcher.
 */
class SseReader(input: InputStream) {
    private val reader = BufferedReader(InputStreamReader(input, Charsets.UTF_8), 16 * 1024)

    fun next(): SseEvent? {
        var event: String? = null
        var id: String? = null
        val data = StringBuilder()
        var hasData = false
        while (true) {
            val line = reader.readLine() ?: return if (hasData) SseEvent(event, data.toString(), id) else null
            if (line.isEmpty()) {
                if (hasData) return SseEvent(event, data.toString(), id)
                event = null
                continue
            }
            if (line.startsWith(":")) continue
            val colon = line.indexOf(':')
            val field = if (colon < 0) line else line.substring(0, colon)
            var value = if (colon < 0) "" else line.substring(colon + 1)
            if (value.startsWith(" ")) value = value.substring(1)
            when (field) {
                "event" -> event = value
                "data" -> { if (hasData) data.append('\n'); data.append(value); hasData = true }
                "id" -> id = value
                else -> Unit
            }
        }
    }
}
