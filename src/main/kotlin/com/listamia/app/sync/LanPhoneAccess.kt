package com.listamia.app.sync

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.HexFormat
import java.util.concurrent.TimeUnit

internal class LanPhoneAccess(private val path: Path, private val now: () -> Long = System::nanoTime) {
    private data class Invitation(val token: String, val deadline: Long)

    private val random = SecureRandom()
    private var invitation: Invitation? = null
    private var paired = if (Files.exists(path)) Files.readString(path).takeIf { it.isNotEmpty() } else null

    @Synchronized fun issue(): String {
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
        invitation = Invitation(token, now() + TimeUnit.MINUTES.toNanos(3))
        return token
    }

    @Synchronized fun hasInvitation(): Boolean = invitation?.let { now() - it.deadline < 0 } == true

    @Synchronized fun cancelInvitation() { invitation = null }

    @Synchronized fun hasPhone(): Boolean = paired != null

    @Synchronized fun allows(token: String): Boolean = tokenPattern.matches(token) && matches(paired, digest(token))

    @Synchronized fun enroll(code: String, token: String): Boolean {
        if (!hasInvitation() || !tokenPattern.matches(token) || code == token || !matches(invitation?.token, code)) return false
        val next = digest(token)
        writeLanFile(path, next)
        paired = next
        invitation = null
        return true
    }

    @Synchronized fun removePhone() {
        writeLanFile(path, "")
        paired = null
        invitation = null
    }

    private fun matches(a: String?, b: String) = a != null && MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    private fun digest(token: String) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.toByteArray()))

    private companion object {
        val tokenPattern = Regex("[A-Za-z0-9_-]{43}")
    }
}
