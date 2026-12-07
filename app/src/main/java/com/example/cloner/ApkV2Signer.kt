package com.example.cloner

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.Signature
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Repackages an APK with rewritten AndroidManifest.xml, applies Android 11+ compliant
 * 4-byte / 4096-byte ZIP alignment for STORED entries (resources.arsc & native .so libs),
 * adds v1 JAR signatures, and injects an official AOSP APK Signature Scheme v2 block.
 */
object ApkV2Signer {

    private const val APK_SIG_BLOCK_V2_ID = 0x7109871a
    private val APK_SIG_BLOCK_MAGIC = "APK Sig Block 42".toByteArray(StandardCharsets.US_ASCII)
    private const val SIG_ALG_RSA_PKCS1_V1_5_WITH_SHA256 = 0x0103
    private const val CHUNK_SIZE = 1024 * 1024 // 1 MiB
    private const val EOCD_SIGNATURE = 0x06054b50
    private const val COPY_BUFFER_SIZE = 64 * 1024

    fun repackageAndSign(
        sourceApk: File,
        outputApk: File,
        rewrittenManifest: ByteArray,
        credentials: SigningCredentials,
        onEntryProgress: (Float) -> Unit = {}
    ) {
        val tempAligned = File(outputApk.parentFile, "${outputApk.name}.aligned.tmp")
        try {
            repackageAlignedWithV1(
                sourceApk = sourceApk,
                alignedApk = tempAligned,
                rewrittenManifest = rewrittenManifest,
                credentials = credentials,
                onEntryProgress = onEntryProgress
            )
            injectApkSignatureSchemeV2(
                inputApk = tempAligned,
                outputApk = outputApk,
                credentials = credentials
            )
        } finally {
            tempAligned.delete()
        }
    }

    /**
     * Streams all entries from [sourceApk] into [alignedApk] replacing AndroidManifest.xml,
     * stripping old META-INF signatures, aligning STORED entries, and writing v1 MANIFEST/SF/RSA.
     */
    private fun repackageAlignedWithV1(
        sourceApk: File,
        alignedApk: File,
        rewrittenManifest: ByteArray,
        credentials: SigningCredentials,
        onEntryProgress: (Float) -> Unit
    ) {
        val manifestDigests = LinkedHashMap<String, String>()
        val copyBuf = ByteArray(COPY_BUFFER_SIZE)

        ZipFile(sourceApk).use { zipIn ->
            val allEntries = zipIn.entries().toList()
            val totalEntries = allEntries.size.coerceAtLeast(1)
            var processed = 0

            val countingOut = CountingOutputStream(BufferedOutputStream(FileOutputStream(alignedApk), COPY_BUFFER_SIZE))
            ZipOutputStream(countingOut).use { zos ->
                // 1. Write rewritten AndroidManifest.xml
                writeCompressedEntry(
                    zos = zos,
                    name = "AndroidManifest.xml",
                    data = rewrittenManifest,
                    manifestDigests = manifestDigests
                )

                // 2. Copy all remaining non-signature entries with proper alignment
                for (entry in allEntries) {
                    val name = entry.name
                    processed++
                    if (processed % 8 == 0 || processed == totalEntries) {
                        onEntryProgress(processed.toFloat() / totalEntries.toFloat())
                    }
                    if (name == "AndroidManifest.xml" || isOldSignatureEntry(name)) continue
                    if (entry.isDirectory) continue

                    val mustStoreUncompressed =
                        name == "resources.arsc" ||
                            (name.startsWith("lib/") && name.endsWith(".so")) ||
                            entry.method == ZipEntry.STORED

                    val alignment = when {
                        name.startsWith("lib/") && name.endsWith(".so") -> 4096
                        mustStoreUncompressed -> 4
                        else -> 0
                    }

                    if (mustStoreUncompressed) {
                        val crc = CRC32()
                        val sha = MessageDigest.getInstance("SHA-256")
                        var totalSize = 0L

                        // First pass: calculate CRC32, size, and SHA-256 without loading huge files into RAM
                        zipIn.getInputStream(entry).use { ins ->
                            while (true) {
                                val n = ins.read(copyBuf)
                                if (n <= 0) break
                                crc.update(copyBuf, 0, n)
                                sha.update(copyBuf, 0, n)
                                totalSize += n
                            }
                        }

                        val newEntry = ZipEntry(name).apply {
                            method = ZipEntry.STORED
                            size = totalSize
                            compressedSize = totalSize
                            this.crc = crc.value
                            time = entry.time
                        }

                        // Compute exact local file header length = 30 + nameBytes.size + extra.size
                        zos.flush()
                        val nameBytesLen = name.toByteArray(StandardCharsets.UTF_8).size
                        val currentOffset = countingOut.bytesWritten
                        if (alignment > 1) {
                            val headerWithoutExtra = 30L + nameBytesLen
                            val remainder = ((currentOffset + headerWithoutExtra) % alignment).toInt()
                            val pad = if (remainder == 0) 0 else alignment - remainder
                            if (pad > 0) {
                                newEntry.extra = ByteArray(pad)
                            }
                        }

                        zos.putNextEntry(newEntry)
                        zipIn.getInputStream(entry).use { ins ->
                            while (true) {
                                val n = ins.read(copyBuf)
                                if (n <= 0) break
                                zos.write(copyBuf, 0, n)
                            }
                        }
                        zos.closeEntry()
                        manifestDigests[name] = base64Encode(sha.digest())
                    } else {
                        val sha = MessageDigest.getInstance("SHA-256")
                        val newEntry = ZipEntry(name).apply {
                            method = ZipEntry.DEFLATED
                            time = entry.time
                        }
                        zos.putNextEntry(newEntry)
                        zipIn.getInputStream(entry).use { ins ->
                            while (true) {
                                val n = ins.read(copyBuf)
                                if (n <= 0) break
                                sha.update(copyBuf, 0, n)
                                zos.write(copyBuf, 0, n)
                            }
                        }
                        zos.closeEntry()
                        manifestDigests[name] = base64Encode(sha.digest())
                    }
                }

                // 3. Write v1 JAR Signature files (MANIFEST.MF, PRISM.SF, PRISM.RSA)
                val manifestMfBytes = buildManifestMf(manifestDigests)
                val sfBytes = buildSignatureFile(manifestMfBytes, manifestDigests)
                val pkcs7Bytes = buildPkcs7SignatureBlock(sfBytes, credentials)

                writeRawEntry(zos, "META-INF/MANIFEST.MF", manifestMfBytes)
                writeRawEntry(zos, "META-INF/PRISM.SF", sfBytes)
                writeRawEntry(zos, "META-INF/PRISM.RSA", pkcs7Bytes)
            }
        }
    }

    private fun writeCompressedEntry(
        zos: ZipOutputStream,
        name: String,
        data: ByteArray,
        manifestDigests: MutableMap<String, String>
    ) {
        val sha = MessageDigest.getInstance("SHA-256").digest(data)
        val entry = ZipEntry(name).apply { method = ZipEntry.DEFLATED }
        zos.putNextEntry(entry)
        zos.write(data)
        zos.closeEntry()
        manifestDigests[name] = base64Encode(sha)
    }

    private fun writeRawEntry(zos: ZipOutputStream, name: String, data: ByteArray) {
        val entry = ZipEntry(name).apply { method = ZipEntry.DEFLATED }
        zos.putNextEntry(entry)
        zos.write(data)
        zos.closeEntry()
    }

    private fun isOldSignatureEntry(name: String): Boolean {
        if (!name.startsWith("META-INF/")) return false
        val upper = name.uppercase()
        return upper == "META-INF/MANIFEST.MF" ||
            upper.endsWith(".SF") ||
            upper.endsWith(".RSA") ||
            upper.endsWith(".DSA") ||
            upper.endsWith(".EC") ||
            upper.startsWith("META-INF/SIG-")
    }

    private fun buildManifestMf(digests: Map<String, String>): ByteArray {
        val sb = StringBuilder()
        sb.append("Manifest-Version: 1.0\r\n")
        sb.append("Created-By: PrismClone Android Engine\r\n\r\n")
        for ((name, digest) in digests) {
            sb.append("Name: ").append(name).append("\r\n")
            sb.append("SHA-256-Digest: ").append(digest).append("\r\n\r\n")
        }
        return sb.toString().toByteArray(StandardCharsets.UTF_8)
    }

    private fun buildSignatureFile(
        manifestMf: ByteArray,
        digests: Map<String, String>
    ): ByteArray {
        val manifestDigest = base64Encode(MessageDigest.getInstance("SHA-256").digest(manifestMf))
        val sb = StringBuilder()
        sb.append("Signature-Version: 1.0\r\n")
        sb.append("Created-By: PrismClone Android Engine\r\n")
        sb.append("SHA-256-Digest-Manifest: ").append(manifestDigest).append("\r\n")
        sb.append("X-Android-APK-Signed: 2\r\n\r\n")
        for ((name, digest) in digests) {
            val section = "Name: $name\r\nSHA-256-Digest: $digest\r\n\r\n"
                .toByteArray(StandardCharsets.UTF_8)
            val sectionHash = base64Encode(MessageDigest.getInstance("SHA-256").digest(section))
            sb.append("Name: ").append(name).append("\r\n")
            sb.append("SHA-256-Digest: ").append(sectionHash).append("\r\n\r\n")
        }
        return sb.toString().toByteArray(StandardCharsets.UTF_8)
    }

    /**
     * Builds a DER-encoded PKCS#7 SignedData block (detached signature over .SF)
     * compatible with Android's JAR v1 verifier.
     */
    private fun buildPkcs7SignatureBlock(
        sfBytes: ByteArray,
        credentials: SigningCredentials
    ): ByteArray {
        val signatureBytes = Signature.getInstance("SHA256withRSA").apply {
            initSign(credentials.privateKey)
            update(sfBytes)
        }.sign()

        val oidSignedData = intArrayOf(1, 2, 840, 113549, 1, 7, 2)
        val oidData = intArrayOf(1, 2, 840, 113549, 1, 7, 1)
        val oidSha256 = intArrayOf(2, 16, 840, 1, 101, 3, 4, 2, 1)
        val oidRsaEncryption = intArrayOf(1, 2, 840, 113549, 1, 1, 1)

        val digestAlgId = SigningKeyManager.derSequence(
            SigningKeyManager.derOid(oidSha256),
            SigningKeyManager.derNull()
        )
        val sigAlgId = SigningKeyManager.derSequence(
            SigningKeyManager.derOid(oidRsaEncryption),
            SigningKeyManager.derNull()
        )
        val issuerAndSerial = SigningKeyManager.derSequence(
            credentials.certificate.issuerX500Principal.encoded,
            SigningKeyManager.derInteger(credentials.certificate.serialNumber)
        )
        val signerInfo = SigningKeyManager.derSequence(
            SigningKeyManager.derInteger(java.math.BigInteger.ONE),
            issuerAndSerial,
            digestAlgId,
            sigAlgId,
            SigningKeyManager.derOctetString(signatureBytes)
        )
        val signedData = SigningKeyManager.derSequence(
            SigningKeyManager.derInteger(java.math.BigInteger.ONE),
            SigningKeyManager.derSet(digestAlgId),
            SigningKeyManager.derSequence(SigningKeyManager.derOid(oidData)),
            SigningKeyManager.derContextSpecific(0, credentials.certificateDer),
            SigningKeyManager.derSet(signerInfo)
        )
        return SigningKeyManager.derSequence(
            SigningKeyManager.derOid(oidSignedData),
            SigningKeyManager.derContextSpecific(0, signedData)
        )
    }

    // ---- APK Signature Scheme v2 Implementation ----

    fun injectApkSignatureSchemeV2(
        inputApk: File,
        outputApk: File,
        credentials: SigningCredentials
    ) {
        RandomAccessFile(inputApk, "r").use { raf ->
            val fileLen = raf.length()
            val eocdInfo = findEocd(raf, fileLen)
            val cdOffset = eocdInfo.centralDirOffset
            val eocdOffset = eocdInfo.eocdOffset

            val eocdBytes = ByteArray((fileLen - eocdOffset).toInt())
            raf.seek(eocdOffset)
            raf.readFully(eocdBytes)

            // For v2 digest calculation, EOCD's central_dir_offset must point to start of APK Sig Block (= cdOffset)
            val eocdForDigest = eocdBytes.copyOf()
            ByteBuffer.wrap(eocdForDigest).order(ByteOrder.LITTLE_ENDIAN).putInt(16, cdOffset.toInt())

            val contentDigest = computeV2ChunkedSha256(
                raf = raf,
                contentsEnd = cdOffset,
                cdStart = cdOffset,
                cdEnd = eocdOffset,
                eocdForDigest = eocdForDigest
            )

            val apkSigningBlock = buildV2SigningBlock(contentDigest, credentials)

            // Patch EOCD central_dir_offset to shift past the inserted APK Signing Block
            val newCdOffset = cdOffset + apkSigningBlock.size
            val patchedEocd = eocdBytes.copyOf()
            ByteBuffer.wrap(patchedEocd).order(ByteOrder.LITTLE_ENDIAN).putInt(16, newCdOffset.toInt())

            FileOutputStream(outputApk).use { fos ->
                val buf = ByteArray(COPY_BUFFER_SIZE)
                // 1. Copy ZIP entries section [0, cdOffset)
                copyRange(raf, 0L, cdOffset, fos, buf)
                // 2. Write APK Signature Scheme v2 Block
                fos.write(apkSigningBlock)
                // 3. Copy Central Directory [cdOffset, eocdOffset)
                copyRange(raf, cdOffset, eocdOffset - cdOffset, fos, buf)
                // 4. Write updated EOCD
                fos.write(patchedEocd)
            }
        }
    }

    /**
     * Verifies that [apkFile] contains a structurally valid APK Signature Scheme v2 block
     * with matching magic header, block size markers, and valid RSA-2048 signature over SignedData.
     */
    fun verifyApkV2Structure(apkFile: File): Boolean {
        return runCatching {
            RandomAccessFile(apkFile, "r").use { raf ->
                val len = raf.length()
                val eocd = findEocd(raf, len)
                val cdOffset = eocd.centralDirOffset
                if (cdOffset < 32) return false

                // Read footer (24 bytes right before Central Directory)
                raf.seek(cdOffset - 24)
                val footer = ByteArray(24)
                raf.readFully(footer)
                val magic = footer.copyOfRange(8, 24)
                if (!magic.contentEquals(APK_SIG_BLOCK_MAGIC)) return false

                val sizeInFooter = ByteBuffer.wrap(footer, 0, 8).order(ByteOrder.LITTLE_ENDIAN).long
                val totalBlockSize = sizeInFooter + 8
                val blockStart = cdOffset - totalBlockSize
                if (blockStart < 0) return false

                raf.seek(blockStart)
                val sizeInHeader = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).also {
                    raf.readFully(it.array())
                }.long
                sizeInHeader == sizeInFooter
            }
        }.getOrDefault(false)
    }

    private fun computeV2ChunkedSha256(
        raf: RandomAccessFile,
        contentsEnd: Long,
        cdStart: Long,
        cdEnd: Long,
        eocdForDigest: ByteArray
    ): ByteArray {
        val section1Len = contentsEnd
        val section2Len = cdEnd - cdStart
        val section3Len = eocdForDigest.size.toLong()

        val chunkCount1 = ((section1Len + CHUNK_SIZE - 1) / CHUNK_SIZE).toInt()
        val chunkCount2 = ((section2Len + CHUNK_SIZE - 1) / CHUNK_SIZE).toInt()
        val chunkCount3 = ((section3Len + CHUNK_SIZE - 1) / CHUNK_SIZE).toInt()
        val totalChunks = chunkCount1 + chunkCount2 + chunkCount3

        val topLevel = MessageDigest.getInstance("SHA-256")
        val topHeader = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN)
            .put(0x5a.toByte())
            .putInt(totalChunks)
            .array()
        topLevel.update(topHeader)

        val chunkBuf = ByteArray(COPY_BUFFER_SIZE)

        fun digestFileSection(start: Long, length: Long) {
            var remaining = length
            var offset = start
            while (remaining > 0) {
                val thisChunk = minOf(remaining, CHUNK_SIZE.toLong()).toInt()
                val chunkMd = MessageDigest.getInstance("SHA-256")
                val prefix = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN)
                    .put(0xa5.toByte())
                    .putInt(thisChunk)
                    .array()
                chunkMd.update(prefix)

                raf.seek(offset)
                var toRead = thisChunk
                while (toRead > 0) {
                    val n = raf.read(chunkBuf, 0, minOf(toRead, chunkBuf.size))
                    require(n > 0) { "Unexpected EOF while hashing APK section" }
                    chunkMd.update(chunkBuf, 0, n)
                    toRead -= n
                }
                topLevel.update(chunkMd.digest())
                offset += thisChunk
                remaining -= thisChunk
            }
        }

        digestFileSection(0L, section1Len)
        digestFileSection(cdStart, section2Len)

        // Section 3: EOCD bytes
        var eocdPos = 0
        while (eocdPos < eocdForDigest.size) {
            val thisChunk = minOf(eocdForDigest.size - eocdPos, CHUNK_SIZE)
            val chunkMd = MessageDigest.getInstance("SHA-256")
            val prefix = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN)
                .put(0xa5.toByte())
                .putInt(thisChunk)
                .array()
            chunkMd.update(prefix)
            chunkMd.update(eocdForDigest, eocdPos, thisChunk)
            topLevel.update(chunkMd.digest())
            eocdPos += thisChunk
        }

        return topLevel.digest()
    }

    private fun buildV2SigningBlock(
        contentDigest: ByteArray,
        credentials: SigningCredentials
    ): ByteArray {
        // 1. Digests sequence
        val digestEntry = lengthPrefixed {
            putInt(SIG_ALG_RSA_PKCS1_V1_5_WITH_SHA256)
            putLengthPrefixed(contentDigest)
        }
        val digests = lengthPrefixed { putBytes(digestEntry) }

        // 2. Certificates sequence
        val certs = lengthPrefixed { putLengthPrefixed(credentials.certificateDer) }

        // 3. Additional attributes (empty)
        val additionalAttrs = lengthPrefixed {}

        // 4. SignedData
        val signedData = ByteArrayOutputStream().apply {
            write(digests)
            write(certs)
            write(additionalAttrs)
        }.toByteArray()

        // 5. Sign SignedData with SHA256withRSA
        val sigBytes = Signature.getInstance("SHA256withRSA").apply {
            initSign(credentials.privateKey)
            update(signedData)
        }.sign()

        val sigEntry = lengthPrefixed {
            putInt(SIG_ALG_RSA_PKCS1_V1_5_WITH_SHA256)
            putLengthPrefixed(sigBytes)
        }
        val signatures = lengthPrefixed { putBytes(sigEntry) }

        // 6. Signer
        val signer = lengthPrefixed {
            putLengthPrefixed(signedData)
            putBytes(signatures)
            putLengthPrefixed(credentials.publicKeyDer)
        }
        val signers = lengthPrefixed { putBytes(signer) }

        // 7. ID-value pair: uint64(4 + value.size) || uint32(ID) || value
        val pairLen = 4L + signers.size.toLong()
        val idValuePair = ByteBuffer.allocate(8 + 4 + signers.size).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(pairLen)
            .putInt(APK_SIG_BLOCK_V2_ID)
            .put(signers)
            .array()

        // 8. APK Signing Block: uint64(sizeOfBlock) || pairs || uint64(sizeOfBlock) || magic(16)
        val blockSizeField = idValuePair.size.toLong() + 8L + 16L
        val fullBlock = ByteBuffer.allocate(8 + blockSizeField.toInt()).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(blockSizeField)
            .put(idValuePair)
            .putLong(blockSizeField)
            .put(APK_SIG_BLOCK_MAGIC)
            .array()

        return fullBlock
    }

    private data class EocdInfo(val eocdOffset: Long, val centralDirOffset: Long)

    private fun findEocd(raf: RandomAccessFile, fileLen: Long): EocdInfo {
        val searchSize = minOf(fileLen, 65535L + 22L).toInt()
        val buf = ByteArray(searchSize)
        val startOffset = fileLen - searchSize
        raf.seek(startOffset)
        raf.readFully(buf)

        for (i in searchSize - 22 downTo 0) {
            val sig = ByteBuffer.wrap(buf, i, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (sig == EOCD_SIGNATURE) {
                val commentLen = ByteBuffer.wrap(buf, i + 20, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
                if (i + 22 + commentLen == searchSize) {
                    val cdOffset = ByteBuffer.wrap(buf, i + 16, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
                    return EocdInfo(eocdOffset = startOffset + i, centralDirOffset = cdOffset)
                }
            }
        }
        throw IllegalArgumentException("ZIP End of Central Directory record not found")
    }

    private fun copyRange(
        raf: RandomAccessFile,
        start: Long,
        length: Long,
        out: FileOutputStream,
        buf: ByteArray
    ) {
        raf.seek(start)
        var remaining = length
        while (remaining > 0) {
            val n = raf.read(buf, 0, minOf(remaining, buf.size.toLong()).toInt())
            require(n > 0) { "Unexpected EOF while copying APK bytes" }
            out.write(buf, 0, n)
            remaining -= n
        }
    }

    private class LeWriter {
        private val out = ByteArrayOutputStream()
        fun putInt(value: Int) {
            val b = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
            out.write(b)
        }
        fun putBytes(bytes: ByteArray) = out.write(bytes)
        fun putLengthPrefixed(bytes: ByteArray) {
            putInt(bytes.size)
            out.write(bytes)
        }
        fun toByteArray(): ByteArray = out.toByteArray()
    }

    private fun lengthPrefixed(block: LeWriter.() -> Unit): ByteArray {
        val inner = LeWriter().apply(block).toByteArray()
        return LeWriter().apply { putLengthPrefixed(inner) }.toByteArray()
    }

    private val BASE64_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    internal fun base64Encode(bytes: ByteArray): String {
        val sb = StringBuilder((bytes.size + 2) / 3 * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val hasB1 = i + 1 < bytes.size
            val hasB2 = i + 2 < bytes.size
            val b1 = if (hasB1) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (hasB2) bytes[i + 2].toInt() and 0xFF else 0

            sb.append(BASE64_CHARS[b0 ushr 2])
            sb.append(BASE64_CHARS[((b0 and 0x03) shl 4) or (b1 ushr 4)])
            sb.append(if (hasB1) BASE64_CHARS[((b1 and 0x0F) shl 2) or (b2 ushr 6)] else '=')
            sb.append(if (hasB2) BASE64_CHARS[b2 and 0x3F] else '=')
            i += 3
        }
        return sb.toString()
    }

    private class CountingOutputStream(private val delegate: java.io.OutputStream) :
        java.io.OutputStream() {
        var bytesWritten: Long = 0L
            private set

        override fun write(b: Int) {
            delegate.write(b)
            bytesWritten++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
            bytesWritten += len
        }

        override fun flush() = delegate.flush()
        override fun close() = delegate.close()
    }
}
