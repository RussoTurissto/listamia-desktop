package com.listamia.app.sync

import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.platform.win32.WinCrypt
import java.math.BigInteger
import java.net.Inet4Address
import java.net.NetworkInterface
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.interfaces.RSAPrivateCrtKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.Date
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder

internal object LanIdentity {
    fun localAddress(): String = NetworkInterface.networkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .filter { it.isSiteLocalAddress }
        .sortedWith(compareBy<Inet4Address> { !it.hostAddress.startsWith("192.168.") }.thenBy { it.hostAddress })
        .firstOrNull()?.hostAddress ?: error("Подключите ПК к локальной сети.")

    fun keyStore(profile: Path, address: String, password: CharArray): KeyStore {
        val keyFile = profile.resolve("pc-identity.dpapi")
        val key = if (Files.exists(keyFile)) {
            val encrypted = Base64.getDecoder().decode(Files.readString(keyFile))
            val plain = Crypt32Util.cryptUnprotectData(encrypted, WinCrypt.CRYPTPROTECT_UI_FORBIDDEN)
            try { KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(plain)) }
            finally { plain.fill(0) }
        } else {
            val key = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private
            val encoded = key.encoded
            try {
                val encrypted = Crypt32Util.cryptProtectData(encoded, WinCrypt.CRYPTPROTECT_UI_FORBIDDEN)
                writeLanFile(keyFile, Base64.getEncoder().encodeToString(encrypted))
            } finally { encoded.fill(0) }
            key
        } as RSAPrivateCrtKey
        val publicKey = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(key.modulus, key.publicExponent))
        val name = X500Name("CN=Listamia local sync")
        val now = Instant.now()
        val sequence = BigInteger(128, SecureRandom()).setBit(127)
        val certificate = JcaX509v3CertificateBuilder(name, sequence, Date.from(now.minusSeconds(300)),
            Date.from(now.plus(366, ChronoUnit.DAYS)), name, publicKey)
            .addExtension(Extension.basicConstraints, true, BasicConstraints(false))
            .addExtension(Extension.subjectAlternativeName, false, GeneralNames(GeneralName(GeneralName.iPAddress, address)))
            .addExtension(Extension.extendedKeyUsage, false, ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth))
            .build(JcaContentSignerBuilder("SHA256withRSA").build(key))
        val leaf = JcaX509CertificateConverter().getCertificate(certificate)
        return KeyStore.getInstance("PKCS12").apply {
            load(null, password)
            setKeyEntry("listamia-pc", key, password, arrayOf(leaf))
        }
    }
}
