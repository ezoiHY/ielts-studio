package local.ieltsstudio.core.sync

import java.io.ByteArrayOutputStream
import java.net.URI

/**
 * A failure the learner can act on. The message is shown as is. [retryable] is false when trying
 * again unchanged cannot help, such as a wrong or expired code.
 */
class SyncException(message: String, cause: Throwable? = null, val retryable: Boolean = true) : Exception(message, cause)

/**
 * Where the Mac is listening and the code it shows. Comes from the QR code drawn by
 * PhoneSyncView.swift (`ieltsstudio://sync?v=1&h=<ip,ip>&p=<port>&c=<code>&n=<name>`) or is typed
 * by hand from the same page.
 */
data class SyncTarget(val hosts: List<String>, val port: Int, val code: String, val name: String? = null) {

    /** The address as the Mac shows it, for the manual entry field. */
    fun address(host: String = hosts.first()): String = "${hostForUrl(host)}:$port"

    companion object {
        /** Version of the request format. The Mac accepts this version and older ones. */
        const val PROTOCOL = 1
        const val DEFAULT_PORT = 52580
        private val CODE = Regex("\\d{6}")

        /**
         * Reads a scanned code. Returns null when it is not a pairing code at all, so the scanner
         * keeps looking; throws when it is one but cannot be used.
         */
        fun parse(text: String): SyncTarget? {
            val uri = runCatching { URI(text.trim()) }.getOrNull() ?: return null
            if (!uri.scheme.equals("ieltsstudio", ignoreCase = true) || !uri.host.equals("sync", ignoreCase = true)) return null
            val query = uri.rawQuery.orEmpty().split('&').mapNotNull { part ->
                val i = part.indexOf('=')
                if (i <= 0) null else part.substring(0, i) to percentDecode(part.substring(i + 1))
            }.toMap()
            val version = query["v"]?.toIntOrNull() ?: 1
            if (version > PROTOCOL) throw SyncException("这个二维码来自更新的 Mac 版，请先更新安卓版。", retryable = false)
            val hosts = query["h"].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
            val port = query["p"]?.toIntOrNull()
            val code = query["c"].orEmpty()
            if (hosts.isEmpty() || port == null || port !in 1..65535 || !CODE.matches(code)) {
                throw SyncException("二维码内容不完整，请在 Mac 上重新开始配对。", retryable = false)
            }
            return SyncTarget(hosts, port, code, query["n"]?.takeIf { it.isNotBlank() })
        }

        /** The address shown on the Mac, such as `192.168.1.23:52580` (the port may be left out), and the code. */
        fun manual(address: String, code: String): SyncTarget {
            val digits = code.filterNot { it.isWhitespace() }
            if (!CODE.matches(digits)) throw SyncException("配对码是 Mac 上显示的 6 位数字。")
            // Chinese keyboards often type full-width punctuation.
            val text = address.trim().replace('：', ':').replace('。', '.')
                .substringAfter("://").substringBefore('/')
            if (text.isEmpty()) throw SyncException("请填写 Mac 上显示的地址，例如 192.168.1.23:52580。")
            val colon = text.lastIndexOf(':')
            val host: String
            val port: Int
            if (colon >= 0 && text.count { it == ':' } == 1) {
                host = text.substring(0, colon)
                port = text.substring(colon + 1).toIntOrNull()?.takeIf { it in 1..65535 }
                    ?: throw SyncException("端口不对。地址的格式是 192.168.1.23:52580。")
            } else {
                host = text.removePrefix("[").removeSuffix("]")
                port = DEFAULT_PORT
            }
            if (host.isEmpty() || host.any { it.isWhitespace() }) {
                throw SyncException("地址不对。请填写 Mac 上显示的地址，例如 192.168.1.23:52580。")
            }
            return SyncTarget(listOf(host), port, digits)
        }

        internal fun hostForUrl(host: String) = if (':' in host) "[$host]" else host
    }
}

/** Decodes %XX escapes as UTF-8. Unlike URLDecoder, a plus sign stays a plus sign. */
internal fun percentDecode(text: String): String {
    if ('%' !in text) return text
    val bytes = ByteArrayOutputStream()
    var i = 0
    while (i < text.length) {
        if (text[i] == '%' && i + 2 <= text.lastIndex &&
            Character.digit(text[i + 1], 16) >= 0 && Character.digit(text[i + 2], 16) >= 0
        ) {
            bytes.write(text.substring(i + 1, i + 3).toInt(16))
            i += 3
        } else {
            var end = i + 1
            while (end < text.length && text[end] != '%') end++
            bytes.write(text.substring(i, end).toByteArray(Charsets.UTF_8))
            i = end
        }
    }
    return String(bytes.toByteArray(), Charsets.UTF_8)
}
