package com.rootbeergroup.rootbeer.adb

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.interfaces.RSAPrivateCrtKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec
import java.util.Date

data class AdbIdentity(val privateKey: PrivateKey, val certificate: Certificate)

/**
 * Persists the ADB identity (RSA private key + self-signed certificate) in the
 * app sandbox. The same key is used for plain `adb tcpip` auth and for TLS
 * wireless-debugging pairing.
 */
class AdbKeyStore(private val dir: File) {
    private val keyFile = File(dir, "adbkey.pk8")
    private val certFile = File(dir, "adbkey.crt")

    @Synchronized
    fun loadOrCreate(): AdbIdentity {
        dir.mkdirs()

        val existingKey = readPrivateKey()
        val existingCert = readCertificate()

        if (existingKey != null) {
            if (existingCert != null && sameKey(existingKey, existingCert)) {
                return AdbIdentity(existingKey, existingCert)
            }
            val publicKey = publicFromPrivate(existingKey)
            if (publicKey != null) {
                val cert = createCertificate(existingKey, publicKey)
                certFile.writeBytes(cert.encoded)
                return AdbIdentity(existingKey, cert)
            }
        }

        val generated = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val cert = createCertificate(generated.private, generated.public)
        keyFile.writeBytes(generated.private.encoded)
        certFile.writeBytes(cert.encoded)
        return AdbIdentity(generated.private, cert)
    }

    @Synchronized
    fun forget() {
        keyFile.delete()
        certFile.delete()
    }

    fun hasIdentity(): Boolean = keyFile.exists() && certFile.exists()

    private fun readPrivateKey(): PrivateKey? = runCatching {
        if (!keyFile.exists()) return null
        KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
    }.getOrNull()

    private fun readCertificate(): Certificate? = runCatching {
        if (!certFile.exists()) return null
        certFile.inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
    }.getOrNull()

    private fun sameKey(privateKey: PrivateKey, certificate: Certificate): Boolean {
        val pub = publicFromPrivate(privateKey) ?: return false
        return pub.encoded.contentEquals(certificate.publicKey.encoded)
    }

    private fun publicFromPrivate(privateKey: PrivateKey): PublicKey? {
        val rsa = privateKey as? RSAPrivateCrtKey ?: return null
        return runCatching {
            KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(rsa.modulus, rsa.publicExponent))
        }.getOrNull()
    }

    private fun createCertificate(privateKey: PrivateKey, publicKey: PublicKey): Certificate {
        val subject = X500Name("CN=Rootbeer, O=Rootbeer Group")
        val now = System.currentTimeMillis()
        val builder = JcaX509v3CertificateBuilder(
            subject,
            BigInteger.valueOf(now),
            Date(now - 86_400_000L),
            Date(now + 10L * 365L * 86_400_000L),
            subject,
            publicKey,
        )
        val signer = JcaContentSignerBuilder("SHA256withRSA").build(privateKey)
        return JcaX509CertificateConverter().getCertificate(builder.build(signer))
    }
}
