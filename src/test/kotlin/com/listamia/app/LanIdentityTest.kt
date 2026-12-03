package com.listamia.app

import com.listamia.app.sync.LanIdentity
import java.nio.file.Files
import java.security.KeyStore
import java.security.cert.X509Certificate
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LanIdentityTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun changingAddressRenewsCertificateButPreservesPinnedKey() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val profile = folder.newFolder().toPath()
        val password = "test".toCharArray()
        val first = LanIdentity.keyStore(profile, "192.168.10.1", password).leaf()
        val encryptedKey = Files.readAllBytes(profile.resolve("pc-identity.dpapi"))
        val second = LanIdentity.keyStore(profile, "192.168.10.2", password).leaf()
        val unrelated = LanIdentity.keyStore(folder.newFolder().toPath(), "192.168.10.2", password).leaf()

        assertContentEquals(first.publicKey.encoded, second.publicKey.encoded)
        assertContentEquals(encryptedKey, Files.readAllBytes(profile.resolve("pc-identity.dpapi")))
        assertFalse(second.publicKey.encoded.contentEquals(unrelated.publicKey.encoded))
        assertEquals(listOf(7, "192.168.10.1"), first.subjectAlternativeNames.single())
        assertEquals(listOf(7, "192.168.10.2"), second.subjectAlternativeNames.single())
        second.checkValidity()
        second.verify(first.publicKey)
    }

    private fun KeyStore.leaf(): X509Certificate = getCertificate("listamia-pc") as X509Certificate
}
