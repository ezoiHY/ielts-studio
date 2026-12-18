package local.ieltsstudio.core.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import javax.imageio.ImageIO

class SyncTargetTest {
    /** Drawn by the Mac app's QRCode.image (PhoneSyncTests.testRenderPairingCard). */
    private val fixture = javaClass.getResource("/sync-qr.txt")!!.readText().trim()

    @Test
    fun readsTheMacPayload() {
        val target = SyncTarget.parse(fixture)!!
        assertEquals(listOf("192.168.1.23", "100.64.0.8"), target.hosts)
        assertEquals(52580, target.port)
        assertEquals("135790", target.code)
        assertEquals("测试 Mac", target.name)
        assertEquals("192.168.1.23:52580", target.address())
    }

    @Test
    fun ignoresOtherCodesAndRejectsBrokenOnes() {
        assertNull(SyncTarget.parse("https://example.com/sync?h=1.2.3.4"))
        assertNull(SyncTarget.parse("hello world"))
        assertNull(SyncTarget.parse(""))
        assertThrows(SyncException::class.java) { SyncTarget.parse("ieltsstudio://sync?v=1&h=&p=52580&c=135790") }
        assertThrows(SyncException::class.java) { SyncTarget.parse("ieltsstudio://sync?v=1&h=1.2.3.4&p=52580&c=12345") }
        val newer = assertThrows(SyncException::class.java) { SyncTarget.parse("ieltsstudio://sync?v=2&h=1.2.3.4&p=1&c=135790") }
        assertEquals("这个二维码来自更新的 Mac 版，请先更新安卓版。", newer.message)
    }

    @Test
    fun keepsPlusSignsAndDecodesEscapes() {
        // URLComponents on the Mac escapes & and = in values but leaves + alone.
        val target = SyncTarget.parse("ieltsstudio://sync?v=1&h=10.0.0.2&p=52580&c=000123&n=A%26B%3DC+D%20%E6%9D%8E")!!
        assertEquals("A&B=C+D 李", target.name)
        assertEquals("000123", target.code)
        assertEquals("100%", percentDecode("100%"))
        assertEquals("%zz", percentDecode("%zz"))
    }

    @Test
    fun manualEntry() {
        assertEquals(SyncTarget(listOf("192.168.31.213"), 52580, "414982"), SyncTarget.manual(" 192.168.31.213:52580 ", "414 982"))
        assertEquals(SyncTarget(listOf("192.168.31.213"), SyncTarget.DEFAULT_PORT, "414982"), SyncTarget.manual("192.168.31.213", "414982"))
        assertEquals(SyncTarget(listOf("192.168.31.213"), 52581, "414982"), SyncTarget.manual("192。168。31。213：52581", "414982"))
        assertEquals(SyncTarget(listOf("10.0.2.2"), 52580, "135790"), SyncTarget.manual("http://10.0.2.2:52580/", "135790"))
        assertEquals("配对码是 Mac 上显示的 6 位数字。", assertThrows(SyncException::class.java) { SyncTarget.manual("10.0.2.2", "12345") }.message)
        assertThrows(SyncException::class.java) { SyncTarget.manual("10.0.2.2:99999", "123456") }
        assertThrows(SyncException::class.java) { SyncTarget.manual("10.0.2.2:", "123456") }
        assertThrows(SyncException::class.java) { SyncTarget.manual("  ", "123456") }
        assertThrows(SyncException::class.java) { SyncTarget.manual("my mac", "123456") }
    }

    @Test
    fun decodesTheQrImageTheMacDraws() {
        val image = ImageIO.read(javaClass.getResource("/sync-qr.png")!!)
        val width = image.width
        val height = image.height
        // Camera frames pad each row, so test a stride wider than the image.
        val stride = width + 37
        val luminance = ByteArray(stride * height)
        for (y in 0 until height) for (x in 0 until width) {
            val rgb = image.getRGB(x, y)
            val alpha = rgb ushr 24 and 0xff
            val gray = ((rgb shr 16 and 0xff) * 299 + (rgb shr 8 and 0xff) * 587 + (rgb and 0xff) * 114) / 1000
            // Transparent pixels read as white, like the white card behind the code on the Mac.
            luminance[y * stride + x] = (if (alpha < 128) 255 else gray).toByte()
        }
        val text = QrDecoder().decode(luminance, stride, width, height)
        assertEquals(fixture, text)
        assertEquals("135790", SyncTarget.parse(text!!)!!.code)
        assertNull(QrDecoder().decode(ByteArray(64 * 64) { 127 }, 64, 64, 64))
    }
}
