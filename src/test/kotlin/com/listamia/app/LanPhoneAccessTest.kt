package com.listamia.app

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.listamia.app.sync.LanPhoneAccess
import com.listamia.app.ui.pairingQrMatrix
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.Base64
import java.util.Random
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LanPhoneAccessTest {
    @get:Rule val folder = TemporaryFolder()
    private val phone = "a".repeat(43)
    private val otherPhone = "b".repeat(43)

    @Test fun invitationCanBeUsedOnlyOnceAndPhoneCanReconnectAfterRestart() {
        val profile = folder.root.toPath().resolve("paired-phone.sha256")
        val access = LanPhoneAccess(profile)
        val invitation = access.issue()
        assertTrue(access.enroll(invitation, phone))
        assertFalse(access.enroll(invitation, otherPhone))
        assertFalse(access.allows(invitation))
        assertNotEquals(phone, Files.readString(profile))
        val reopened = LanPhoneAccess(profile)
        assertTrue(reopened.allows(phone))
        reopened.removePhone()
        assertFalse(LanPhoneAccess(profile).allows(phone))
    }

    @Test fun expiredReplacedAndCancelledInvitationsAreRejected() {
        var now = 0L
        val access = LanPhoneAccess(folder.root.toPath().resolve("phone"), now = { now })
        val expired = access.issue()
        now += TimeUnit.MINUTES.toNanos(3)
        assertFalse(access.enroll(expired, phone))
        val replaced = access.issue()
        val cancelled = access.issue()
        assertFalse(access.enroll(replaced, phone))
        access.cancelInvitation()
        assertFalse(access.enroll(cancelled, phone))
        assertFalse(access.hasPhone())
    }

    @Test fun compactCodesDecodeAtCommonDisplayScales() {
        val random = Random(14)
        repeat(256) {
            val payload = ByteArray(70).also(random::nextBytes)
            ByteBuffer.wrap(payload).put(byteArrayOf(-64, -88, 1, 33)).putShort(38443.toShort())
            val code = "L2." + Base64.getUrlEncoder().withoutPadding().encodeToString(payload)
            val matrix = pairingQrMatrix(code)
            for (size in listOf(224, 280, 336, 448)) {
                val cell = size / matrix.width
                val inset = (size - cell * matrix.width) / 2
                val pixels = IntArray(size * size) { 0xffffffff.toInt() }
                for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
                    if (matrix.get(x, y)) for (row in 0 until cell) {
                        val start = (inset + y * cell + row) * size + inset + x * cell
                        pixels.fill(0xff000000.toInt(), start, start + cell)
                    }
                }
                val input = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(size, size, pixels)))
                assertEquals(code, QRCodeReader().decode(input).text)
            }
        }
    }
}
