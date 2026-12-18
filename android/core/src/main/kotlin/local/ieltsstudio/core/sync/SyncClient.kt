package local.ieltsstudio.core.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.IOException
import java.net.HttpRetryException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder

/** What the Mac merged from the phone's upload, from the X-Merge header. */
data class MergeReport(
    val reviews: Int = 0, val steps: Int = 0, val rounds: Int = 0,
    val plans: Int = 0, val sentences: Int = 0, val replayed: Int = 0,
) {
    val isEmpty: Boolean get() = reviews == 0 && steps == 0 && rounds == 0 && plans == 0 && sentences == 0

    companion object {
        /** `reviews=3;steps=12;rounds=1;plans=1;sentences=2;replayed=3`, as PhoneSync.Report.header writes it. */
        fun parse(header: String?): MergeReport {
            val values = header.orEmpty().split(';').mapNotNull { part ->
                val pair = part.split('=', limit = 2)
                if (pair.size == 2) pair[0].trim() to (pair[1].trim().toIntOrNull() ?: 0) else null
            }.toMap()
            return MergeReport(
                values["reviews"] ?: 0, values["steps"] ?: 0, values["rounds"] ?: 0,
                values["plans"] ?: 0, values["sentences"] ?: 0, values["replayed"] ?: 0,
            )
        }
    }
}

/** The Mac answered on [host]. */
data class Hello(val host: String, val name: String, val protocol: Int)

data class SyncReply(
    val report: MergeReport,
    /** The Mac's exam date after the merge, in seconds since 1970; null when it has none. */
    val examDate: Long?,
    val macName: String?,
)

/**
 * Talks to the Mac's PhoneSyncServer over plain HTTP on the local network. Each pairing on the
 * Mac shows a fresh six-digit code, sent as a bearer token.
 */
class SyncClient(
    private val target: SyncTarget,
    /** Shown in the Mac's sync history. */
    private val device: String,
    private val connectTimeout: Int = 3_000,
    private val readTimeout: Int = 120_000,
) {
    /** Tries each address the Mac listed and checks the code with the first one that answers. */
    fun hello(): Hello {
        var lastError: IOException? = null
        for (host in target.hosts) {
            val connection = open(host, "/v1/hello", HELLO_TIMEOUT)
            try {
                val status = connection.responseCode
                if (status != 200) throw failure(connection, status)
                val json = parseObject(connection.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8))
                if (json?.get("app")?.jsonPrimitive?.contentOrNull != "IELTS Studio") throw SyncException(NOT_MAC)
                return Hello(
                    host = host,
                    name = json["name"]?.jsonPrimitive?.contentOrNull ?: target.name ?: "Mac",
                    protocol = json["protocol"]?.jsonPrimitive?.intOrNull ?: 1,
                )
            } catch (e: IOException) {
                lastError = e
            } finally {
                connection.disconnect()
            }
        }
        throw SyncException(CANNOT_CONNECT, lastError)
    }

    /**
     * Uploads [upload] and saves the Mac's merged copy to [snapshot].
     * [progress] goes from 0 to 1 while the file is sent; the Mac then merges before answering.
     */
    fun sync(host: String, upload: File, snapshot: File, examDate: Long?, progress: (Float) -> Unit = {}): SyncReply {
        val connection = open(host, "/v1/sync", readTimeout)
        try {
            val total = upload.length()
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(total)
            connection.setRequestProperty("Content-Type", "application/vnd.sqlite3")
            connection.setRequestProperty("X-IELTS-Protocol", SyncTarget.PROTOCOL.toString())
            connection.setRequestProperty("X-Exam-Date", (examDate ?: 0L).toString())
            connection.setRequestProperty("X-IELTS-Device", URLEncoder.encode(device, "UTF-8").replace("+", "%20"))
            progress(0f)
            connection.outputStream.use { out ->
                upload.inputStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var sent = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        sent += n
                        progress(if (total > 0) sent.toFloat() / total else 1f)
                    }
                }
            }
            val status = connection.responseCode
            if (status != 200) throw failure(connection, status)
            snapshot.parentFile?.mkdirs()
            connection.inputStream.use { input -> snapshot.outputStream().use { input.copyTo(it) } }
            val length = connection.getHeaderField("Content-Length")?.toLongOrNull()
            if (length != null && snapshot.length() != length) throw SyncException(INTERRUPTED)
            return SyncReply(
                report = MergeReport.parse(connection.getHeaderField("X-Merge")),
                examDate = connection.getHeaderField("X-Exam-Date")?.toDoubleOrNull()?.toLong()?.takeIf { it > 0 },
                macName = connection.getHeaderField("X-Mac-Name")?.let(::percentDecode)?.takeIf { it.isNotBlank() },
            )
        } catch (e: HttpRetryException) {
            // The JVM's client reports a 401 to a streamed upload this way.
            throw if (e.responseCode() == 401) SyncException(EXPIRED, e, retryable = false) else SyncException(INTERRUPTED, e)
        } catch (e: SocketTimeoutException) {
            throw SyncException("Mac 太久没有回应。请确认 Mac 没有休眠，再同步一次。", e)
        } catch (e: IOException) {
            throw SyncException(INTERRUPTED, e)
        } finally {
            connection.disconnect()
        }
    }

    private fun open(host: String, path: String, timeout: Int): HttpURLConnection {
        val url = URI("http://${SyncTarget.hostForUrl(host)}:${target.port}$path").toURL()
        return (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = this@SyncClient.connectTimeout
            readTimeout = timeout
            useCaches = false
            instanceFollowRedirects = false
            setRequestProperty("Authorization", "Bearer ${target.code}")
            setRequestProperty("Accept", "application/json, application/vnd.sqlite3")
        }
    }

    /** The Mac explains its refusals in a JSON body (PhoneSyncResponse.error). */
    private fun failure(connection: HttpURLConnection, status: Int): SyncException {
        val body = runCatching { connection.errorStream?.use { it.readBytes() }?.toString(Charsets.UTF_8) }.getOrNull()
        val message = body?.let(::parseObject)?.get("error")?.jsonPrimitive?.contentOrNull
            ?: if (status == 404) NOT_MAC else "Mac 返回了错误（HTTP $status），请再试一次。"
        // Wrong code, locked out, or a protocol the Mac does not know: the same request fails again.
        return SyncException(message, retryable = status !in setOf(401, 404, 409, 429))
    }

    private fun parseObject(text: String): JsonObject? = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()

    companion object {
        const val CANNOT_CONNECT = "连不上 Mac。请确认 Mac 上的「手机同步」页已经点了「开始配对」，两台设备连着同一个 Wi-Fi。"
        const val INTERRUPTED = "同步中断了，手机上的记录没有改动。请保持两台设备在同一个 Wi-Fi，再试一次。"
        private const val EXPIRED = "配对码已失效，请在 Mac 上重新开始配对后再扫一次。"
        private const val HELLO_TIMEOUT = 10_000
        private const val NOT_MAC = "这个地址上不是 IELTS Studio 的 Mac 版。请核对 Mac 上显示的地址。"
    }
}
