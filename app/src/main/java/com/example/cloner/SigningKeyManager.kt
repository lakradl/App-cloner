package com.example.cloner

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class SigningCredentials(
    val privateKey: PrivateKey,
    val certificate: X509Certificate,
    val certificateDer: ByteArray,
    val publicKeyDer: ByteArray,
    val sha256Fingerprint: String,
    val subjectDn: String,
    val createdAtMillis: Long
)

/**
 * Generates and persists a local RSA-2048 X.509 v3 signing certificate for signing
 * cloned APKs using pure Java/Kotlin crypto + ASN.1 DER encoding (zero external binaries).
 */
class SigningKeyManager(private val keystoreDir: File) {

    private val privateKeyFile = File(keystoreDir, "prism_clone_key.pk8")
    private val publicKeyFile = File(keystoreDir, "prism_clone_pub.der")
    private val certFile = File(keystoreDir, "prism_clone_cert.der")

    @Volatile
    private var cached: SigningCredentials? = null

    fun getOrCreateCredentials(): SigningCredentials {
        cached?.let { return it }
        synchronized(this) {
            cached?.let { return it }
            if (!keystoreDir.exists()) keystoreDir.mkdirs()

            if (privateKeyFile.exists() && publicKeyFile.exists() && certFile.exists()) {
                runCatching { loadExisting() }.getOrNull()?.let { creds ->
                    cached = creds
                    return creds
                }
            }

            val created = generateAndPersist()
            cached = created
            return created
        }
    }

    fun rotateCredentials(): SigningCredentials {
        synchronized(this) {
            cached = null
            if (!keystoreDir.exists()) keystoreDir.mkdirs()
            val created = generateAndPersist()
            cached = created
            return created
        }
    }

    private fun loadExisting(): SigningCredentials {
        val kf = KeyFactory.getInstance("RSA")
        val privBytes = privateKeyFile.readBytes()
        val pubBytes = publicKeyFile.readBytes()
        val certDer = certFile.readBytes()

        val privateKey = kf.generatePrivate(PKCS8EncodedKeySpec(privBytes))
        val cf = CertificateFactory.getInstance("X.509")
        val cert = cf.generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
        // Validate matching public key
        val pubKey = kf.generatePublic(X509EncodedKeySpec(pubBytes))
        cert.verify(pubKey)

        return SigningCredentials(
            privateKey = privateKey,
            certificate = cert,
            certificateDer = certDer,
            publicKeyDer = pubBytes,
            sha256Fingerprint = computeSha256Hex(certDer),
            subjectDn = cert.subjectX500Principal.name,
            createdAtMillis = certFile.lastModified()
        )
    }

    private fun generateAndPersist(): SigningCredentials {
        val keyGen = KeyPairGenerator.getInstance("RSA")
        keyGen.initialize(2048, SecureRandom())
        val keyPair = keyGen.generateKeyPair()

        val certDer = buildSelfSignedX509Der(
            keyPair = keyPair,
            commonName = "PrismClone Local Sandbox Signer",
            orgName = "PrismClone",
            validityYears = 25
        )
        val cf = CertificateFactory.getInstance("X.509")
        val cert = cf.generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
        cert.verify(keyPair.public)

        privateKeyFile.writeBytes(keyPair.private.encoded)
        publicKeyFile.writeBytes(keyPair.public.encoded)
        certFile.writeBytes(certDer)

        return SigningCredentials(
            privateKey = keyPair.private,
            certificate = cert,
            certificateDer = certDer,
            publicKeyDer = keyPair.public.encoded,
            sha256Fingerprint = computeSha256Hex(certDer),
            subjectDn = cert.subjectX500Principal.name,
            createdAtMillis = System.currentTimeMillis()
        )
    }

    companion object {
        private val OID_SHA256_WITH_RSA = intArrayOf(1, 2, 840, 113549, 1, 1, 11)
        private val OID_COMMON_NAME = intArrayOf(2, 5, 4, 3)
        private val OID_ORGANIZATION = intArrayOf(2, 5, 4, 10)

        fun computeSha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.joinToString(":") { "%02X".format(it) }
        }

        fun buildSelfSignedX509Der(
            keyPair: KeyPair,
            commonName: String,
            orgName: String,
            validityYears: Int
        ): ByteArray {
            val now = System.currentTimeMillis()
            val notBefore = Date(now - 24L * 60 * 60 * 1000) // -1 day clock skew buffer
            val notAfter = Date(now + validityYears.toLong() * 365L * 24 * 60 * 60 * 1000)

            val serial = BigInteger(63, SecureRandom()).abs().add(BigInteger.ONE)

            val version = derContextSpecific(0, derInteger(BigInteger.valueOf(2))) // v3
            val serialDer = derInteger(serial)
            val sigAlgId = derSequence(derOid(OID_SHA256_WITH_RSA), derNull())
            val nameDer = derSequence(
                derSet(derSequence(derOid(OID_ORGANIZATION), derUtf8String(orgName))),
                derSet(derSequence(derOid(OID_COMMON_NAME), derUtf8String(commonName)))
            )
            val validity = derSequence(derTime(notBefore), derTime(notAfter))
            val subjectPublicKeyInfo = keyPair.public.encoded

            val tbsCertificate = derSequence(
                version,
                serialDer,
                sigAlgId,
                nameDer, // issuer
                validity,
                nameDer, // subject
                subjectPublicKeyInfo
            )

            val signature = Signature.getInstance("SHA256withRSA").apply {
                initSign(keyPair.private)
                update(tbsCertificate)
            }.sign()

            return derSequence(
                tbsCertificate,
                sigAlgId,
                derBitString(signature)
            )
        }

        // ---- Minimal ASN.1 DER primitives ----

        internal fun derTag(tag: Int, content: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(tag)
            writeDerLength(out, content.size)
            out.write(content)
            return out.toByteArray()
        }

        internal fun derSequence(vararg elements: ByteArray): ByteArray {
            val body = ByteArrayOutputStream()
            for (e in elements) body.write(e)
            return derTag(0x30, body.toByteArray())
        }

        internal fun derSet(vararg elements: ByteArray): ByteArray {
            val body = ByteArrayOutputStream()
            for (e in elements) body.write(e)
            return derTag(0x31, body.toByteArray())
        }

        internal fun derContextSpecific(tagNumber: Int, content: ByteArray): ByteArray =
            derTag(0xA0 or tagNumber, content)

        internal fun derInteger(value: BigInteger): ByteArray =
            derTag(0x02, value.toByteArray())

        internal fun derNull(): ByteArray = byteArrayOf(0x05, 0x00)

        internal fun derOctetString(bytes: ByteArray): ByteArray =
            derTag(0x04, bytes)

        internal fun derBitString(bytes: ByteArray): ByteArray {
            val body = ByteArray(bytes.size + 1)
            body[0] = 0 // 0 unused bits
            System.arraycopy(bytes, 0, body, 1, bytes.size)
            return derTag(0x03, body)
        }

        internal fun derUtf8String(text: String): ByteArray =
            derTag(0x0C, text.toByteArray(StandardCharsets.UTF_8))

        internal fun derOid(arc: IntArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(arc[0] * 40 + arc[1])
            for (i in 2 until arc.size) {
                var v = arc[i]
                val stack = ByteArray(5)
                var count = 0
                stack[count++] = (v and 0x7F).toByte()
                v = v ushr 7
                while (v > 0) {
                    stack[count++] = ((v and 0x7F) or 0x80).toByte()
                    v = v ushr 7
                }
                for (j in count - 1 downTo 0) out.write(stack[j].toInt())
            }
            return derTag(0x06, out.toByteArray())
        }

        private fun derTime(date: Date): ByteArray {
            val calYear = SimpleDateFormat("yyyy", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.format(date).toInt()
            return if (calYear < 2050) {
                val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                derTag(0x17, fmt.format(date).toByteArray(StandardCharsets.US_ASCII))
            } else {
                val fmt = SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                derTag(0x18, fmt.format(date).toByteArray(StandardCharsets.US_ASCII))
            }
        }

        private fun writeDerLength(out: ByteArrayOutputStream, len: Int) {
            if (len < 128) {
                out.write(len)
            } else {
                val tmp = ByteArray(4)
                var n = 0
                var v = len
                while (v > 0) {
                    tmp[n++] = (v and 0xFF).toByte()
                    v = v ushr 8
                }
                out.write(0x80 or n)
                for (i in n - 1 downTo 0) out.write(tmp[i].toInt())
            }
        }
    }
}
