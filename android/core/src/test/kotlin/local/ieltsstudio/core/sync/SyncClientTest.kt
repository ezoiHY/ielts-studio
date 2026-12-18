package local.ieltsstudio.core.sync

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URLDecoder

/** Against a stand-in for the Mac's PhoneSyncServer that answers like PhoneSyncService. */
class SyncClientTest {
    private lateinit var server: HttpServer
    private var port = 0
    private val received = mutableMapOf<String, String>()
    private var receivedBody = ByteArray(0)
    private val reply = ByteArray(300_000) { (it % 251).toByte() }

    @Before
    fun start() {
        // IPv4 loopback only, so [::1] on the same port refuses connections.
        server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        server.createContext("/") { exchange -> exchange.use { handle(it) } }
        server.start()
        port = server.address.port
    }

    @After
    fun stop() = server.stop(0)

    private fun handle(exchange: HttpExchange) {
        if (exchange.requestHeaders.getFirst("Authorization") != "Bearer 135790") {
            return send(exchange, 401, """{"error":"配对码不对，请核对 Mac 上显示的 6 位数字。"}""".toByteArray())
        }
        when (exchange.requestMethod to exchange.requestURI.path) {
            "GET" to "/v1/hello" -> send(exchange, 200, """{"app":"IELTS Studio","name":"测试 Mac","protocol":1}""".toByteArray())
            "POST" to "/v1/sync" -> {
                for (name in listOf("X-IELTS-Protocol", "X-Exam-Date", "X-IELTS-Device", "Content-Type")) {
                    received[name] = exchange.requestHeaders.getFirst(name).orEmpty()
                }
                receivedBody = exchange.requestBody.readBytes()
                exchange.responseHeaders.add("Content-Type", "application/vnd.sqlite3")
                exchange.responseHeaders.add("X-Merge", "reviews=3;steps=12;rounds=1;plans=1;sentences=2;replayed=2")
                exchange.responseHeaders.add("X-Exam-Date", "1767225600")
                exchange.responseHeaders.add("X-Mac-Name", "Alex%E7%9A%84%20MacBook")
                send(exchange, 200, reply)
            }
            else -> send(exchange, 404, """{"error":"不支持的请求"}""".toByteArray())
        }
    }

    private fun send(exchange: HttpExchange, status: Int, body: ByteArray) {
        exchange.sendResponseHeaders(status, body.size.toLong())
        exchange.responseBody.write(body)
    }

    private fun target(code: String = "135790", hosts: List<String> = listOf("127.0.0.1")) = SyncTarget(hosts, port, code)

    @Test
    fun helloFallsBackToTheNextAddress() {
        val hello = SyncClient(target(hosts = listOf("::1", "127.0.0.1")), "Pixel 9").hello()
        assertEquals(Hello("127.0.0.1", "测试 Mac", 1), hello)
    }

    @Test
    fun wrongCodeShowsTheMacsMessage() {
        val error = assertThrows(SyncException::class.java) { SyncClient(target(code = "000000"), "Pixel 9").hello() }
        assertEquals("配对码不对，请核对 Mac 上显示的 6 位数字。", error.message)
        assertFalse(error.retryable)
    }

    @Test
    fun nothingListening() {
        val closed = ServerSocket(0).use { it.localPort }
        val error = assertThrows(SyncException::class.java) {
            SyncClient(SyncTarget(listOf("127.0.0.1"), closed, "135790"), "Pixel 9", connectTimeout = 1000).hello()
        }
        assertEquals(SyncClient.CANNOT_CONNECT, error.message)
        assertTrue(error.retryable)
    }

    @Test
    fun uploadsAndSavesTheMergedCopy() {
        val folder = File(System.getProperty("java.io.tmpdir"), "sync-client-${System.nanoTime()}").apply { mkdirs() }
        try {
            val upload = File(folder, "phone.db").apply { writeBytes(ByteArray(200_000) { (it % 7).toByte() }) }
            val snapshot = File(folder, "snapshot.db")
            val steps = mutableListOf<Float>()
            val result = SyncClient(target(), "小米 14 Ultra").sync("127.0.0.1", upload, snapshot, 1767139200L) { steps += it }
            assertEquals(MergeReport(reviews = 3, steps = 12, rounds = 1, plans = 1, sentences = 2, replayed = 2), result.report)
            assertFalse(result.report.isEmpty)
            assertEquals(1767225600L, result.examDate)
            assertEquals("Alex的 MacBook", result.macName)
            assertArrayEquals(reply, snapshot.readBytes())
            assertArrayEquals(upload.readBytes(), receivedBody)
            assertEquals("1", received["X-IELTS-Protocol"])
            assertEquals("1767139200", received["X-Exam-Date"])
            assertEquals("application/vnd.sqlite3", received["Content-Type"])
            // PhoneSyncService decodes with removingPercentEncoding, so spaces must not become plus signs.
            assertEquals("%E5%B0%8F%E7%B1%B3%2014%20Ultra", received["X-IELTS-Device"])
            assertEquals("小米 14 Ultra", URLDecoder.decode(received["X-IELTS-Device"], "UTF-8"))
            assertEquals(0f, steps.first())
            assertEquals(1f, steps.last())
            assertTrue(steps.zipWithNext().all { it.first <= it.second })
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun mergeHeaderParsing() {
        assertEquals(MergeReport(), MergeReport.parse(null))
        assertTrue(MergeReport.parse("reviews=0;steps=0;rounds=0;plans=0;sentences=0;replayed=0").isEmpty)
        assertEquals(MergeReport(reviews = 5, replayed = 2), MergeReport.parse("reviews=5; replayed=2;unknown=9;bad"))
        assertNull(SyncReply(MergeReport(), null, null).examDate)
    }
}
