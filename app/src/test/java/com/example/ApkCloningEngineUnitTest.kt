package com.example

import com.example.cloner.ApkCloningEngine
import com.example.cloner.ApkV2Signer
import com.example.cloner.AxmlManifestRewriter
import com.example.cloner.ManifestRewriteConfig
import com.example.cloner.SigningKeyManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class ApkCloningEngineUnitTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `axml manifest rewriter renames package strips sharedUserId expands classes and isolates providers`() {
        val sampleAxml = buildSampleBinaryManifest(
            packageName = "com.demo.notes",
            sharedUserId = "com.demo.shared",
            appLabel = "Demo Notes",
            providerAuthorities = "com.demo.notes.fileprovider;com.demo.common.provider",
            customPermission = "com.demo.notes.SYNC_DATA"
        )

        val before = AxmlManifestRewriter.inspect(sampleAxml)
        assertEquals("com.demo.notes", before.packageName)
        assertEquals("com.demo.shared", before.sharedUserId)
        assertEquals("Demo Notes", before.label)
        assertEquals(listOf("com.demo.notes.fileprovider", "com.demo.common.provider"), before.providerAuthorities)
        assertEquals(listOf("com.demo.notes.SYNC_DATA"), before.declaredPermissions)

        val rewritten = AxmlManifestRewriter.rewrite(
            axmlBytes = sampleAxml,
            config = ManifestRewriteConfig(
                newPackageName = "com.demo.notes.c012",
                cloneSuffix = "c012",
                customLabel = "Demo Notes #12",
                stripSharedUserId = true,
                disambiguateProviders = true,
                disambiguatePermissions = true
            )
        )

        val after = AxmlManifestRewriter.inspect(rewritten)
        assertEquals("com.demo.notes.c012", after.packageName)
        assertNull(after.sharedUserId)
        assertEquals("Demo Notes #12", after.label)
        assertEquals(
            listOf("com.demo.notes.c012.fileprovider", "com.demo.common.provider.c012"),
            after.providerAuthorities
        )
        assertEquals(listOf("com.demo.notes.SYNC_DATA.c012"), after.declaredPermissions)
    }

    @Test
    fun `signing key manager generates verifies persists and rotates rsa2048 x509 cert`() {
        val ksDir = tempFolder.newFolder("keystore")
        val manager = SigningKeyManager(ksDir)

        val first = manager.getOrCreateCredentials()
        assertTrue(first.sha256Fingerprint.isNotBlank())
        first.certificate.verify(first.certificate.publicKey)

        // Fresh manager instance should load persisted key identically
        val reloaded = SigningKeyManager(ksDir).getOrCreateCredentials()
        assertEquals(first.sha256Fingerprint, reloaded.sha256Fingerprint)

        // Rotating produces a new distinct certificate
        val rotated = manager.rotateCredentials()
        assertNotEquals(first.sha256Fingerprint, rotated.sha256Fingerprint)
        rotated.certificate.verify(rotated.certificate.publicKey)
    }

    @Test
    fun `apk repackager aligns resources and native libs strips old sigs and signs v1 plus v2`() {
        val srcApk = File(tempFolder.newFolder("src"), "base.apk")
        val outApk = File(tempFolder.newFolder("out"), "clone_base.apk")
        val ksDir = tempFolder.newFolder("ks")

        val manifestBytes = buildSampleBinaryManifest(
            packageName = "com.sample.app",
            sharedUserId = null,
            appLabel = "Sample",
            providerAuthorities = "com.sample.app.provider",
            customPermission = "com.sample.app.PERM"
        )

        // Create a synthetic APK containing manifest, resources.arsc, native .so, dex, and legacy META-INF
        ZipOutputStream(FileOutputStream(srcApk)).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write(manifestBytes)
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("classes.dex"))
            zos.write("dex\n039\u0000fake-dex-payload".toByteArray())
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("resources.arsc"))
            zos.write(ByteArray(256) { (it % 251).toByte() })
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("lib/arm64-v8a/libsample.so"))
            zos.write(ByteArray(1024) { (it % 127).toByte() })
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("META-INF/OLDKEY.RSA"))
            zos.write(byteArrayOf(1, 2, 3, 4))
            zos.closeEntry()
        }

        val rewrittenManifest = AxmlManifestRewriter.rewrite(
            manifestBytes,
            ManifestRewriteConfig(
                newPackageName = "com.sample.app.c001",
                cloneSuffix = "c001",
                customLabel = "Sample #1"
            )
        )

        val creds = SigningKeyManager(ksDir).getOrCreateCredentials()
        ApkV2Signer.repackageAndSign(
            sourceApk = srcApk,
            outputApk = outApk,
            rewrittenManifest = rewrittenManifest,
            credentials = creds
        )

        assertTrue("Output APK must exist", outApk.exists() && outApk.length() > 0)
        assertTrue("APK Signature Scheme v2 block must verify", ApkV2Signer.verifyApkV2Structure(outApk))

        ZipFile(outApk).use { zip ->
            assertNull("Old signature file must be removed", zip.getEntry("META-INF/OLDKEY.RSA"))
            assertTrue("MANIFEST.MF must be generated", zip.getEntry("META-INF/MANIFEST.MF") != null)
            assertTrue("PRISM.SF must be generated", zip.getEntry("META-INF/PRISM.SF") != null)
            assertTrue("PRISM.RSA must be generated", zip.getEntry("META-INF/PRISM.RSA") != null)

            val arscEntry = zip.getEntry("resources.arsc")
            assertEquals("resources.arsc must be STORED", ZipEntry.STORED, arscEntry.method)

            val soEntry = zip.getEntry("lib/arm64-v8a/libsample.so")
            assertEquals("native .so must be STORED", ZipEntry.STORED, soEntry.method)

            val outManifest = zip.getInputStream(zip.getEntry("AndroidManifest.xml")).readBytes()
            val inspected = AxmlManifestRewriter.inspect(outManifest)
            assertEquals("com.sample.app.c001", inspected.packageName)
            assertEquals("Sample #1", inspected.label)
        }

        // Verify exact byte-offset alignment in output APK: resources.arsc % 4 == 0, .so % 4096 == 0
        val arscPayloadOffset = findZipEntryPayloadOffset(outApk, "resources.arsc")
        val soPayloadOffset = findZipEntryPayloadOffset(outApk, "lib/arm64-v8a/libsample.so")
        assertEquals("resources.arsc must be 4-byte aligned", 0L, arscPayloadOffset % 4L)
        assertEquals("native .so must be 4096-byte page aligned", 0L, soPayloadOffset % 4096L)
    }

    @Test
    fun `unlimited clone suffix and package naming has no upper cap`() {
        val packages = (1..120).map { idx ->
            val suffix = ApkCloningEngine.formatCloneSuffix(idx)
            ApkCloningEngine.buildClonePackageName("org.example.chat", suffix)
        }.toSet()
        assertEquals(120, packages.size)
        assertTrue("org.example.chat.c001" in packages)
        assertTrue("org.example.chat.c010" in packages)
        assertTrue("org.example.chat.c120" in packages)
        assertFalse(packages.any { it.contains(" ") })
    }

    @Test
    fun `real compiled android apk clones cleanly with provider disambiguation and v2 signing`() {
        val realApk = File("build/outputs/apk/debug/app-debug.apk")
        if (!realApk.exists()) return // Only runs after assembleDebug

        val origManifest = ZipFile(realApk).use { zf ->
            zf.getInputStream(zf.getEntry("AndroidManifest.xml")).readBytes()
        }
        val inspectedBefore = AxmlManifestRewriter.inspect(origManifest)
        assertEquals("com.aistudio.prismclone.vktmrx", inspectedBefore.packageName)
        assertTrue(
            "Expected FileProvider authority in real manifest",
            inspectedBefore.providerAuthorities.any { it.contains("fileprovider") }
        )

        val rewritten = AxmlManifestRewriter.rewrite(
            origManifest,
            ManifestRewriteConfig(
                newPackageName = "com.aistudio.prismclone.vktmrx.c007",
                cloneSuffix = "c007",
                customLabel = "PrismClone #7"
            )
        )
        val outApk = File(tempFolder.newFolder("real_clone"), "clone_c007.apk")
        val creds = SigningKeyManager(tempFolder.newFolder("real_ks")).getOrCreateCredentials()

        ApkV2Signer.repackageAndSign(
            sourceApk = realApk,
            outputApk = outApk,
            rewrittenManifest = rewritten,
            credentials = creds
        )

        assertTrue("Real cloned APK must verify APK Signature Scheme v2", ApkV2Signer.verifyApkV2Structure(outApk))

        val outManifest = ZipFile(outApk).use { zf ->
            zf.getInputStream(zf.getEntry("AndroidManifest.xml")).readBytes()
        }
        val inspectedAfter = AxmlManifestRewriter.inspect(outManifest)
        assertEquals("com.aistudio.prismclone.vktmrx.c007", inspectedAfter.packageName)
        assertEquals("PrismClone #7", inspectedAfter.label)
        assertTrue(
            "FileProvider authority must be rewritten for clone c007",
            inspectedAfter.providerAuthorities.any { it.contains("c007") }
        )

        val arscOffset = findZipEntryPayloadOffset(outApk, "resources.arsc")
        assertEquals("Real APK resources.arsc must remain 4-byte aligned", 0L, arscOffset % 4L)
    }

    // ---- Test Helpers ----

    private fun findZipEntryPayloadOffset(zipFile: File, targetName: String): Long {
        RandomAccessFile(zipFile, "r").use { raf ->
            var offset = 0L
            val header = ByteArray(30)
            while (offset + 30 <= raf.length()) {
                raf.seek(offset)
                raf.readFully(header)
                val sig = ByteBuffer.wrap(header, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
                if (sig != 0x04034b50) break
                val compressedSize = ByteBuffer.wrap(header, 18, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
                val nameLen = ByteBuffer.wrap(header, 26, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
                val extraLen = ByteBuffer.wrap(header, 28, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
                val nameBytes = ByteArray(nameLen)
                raf.readFully(nameBytes)
                val name = String(nameBytes, StandardCharsets.UTF_8)
                val payloadStart = offset + 30L + nameLen + extraLen
                if (name == targetName) return payloadStart
                // For DEFLATED with data descriptor (flag bit 3), skip via ZipFile is simpler;
                // our synthetic test puts STORED entries cleanly or compressed without bit3? Actually ZipOutputStream sets bit 3 on DEFLATED.
                // Let's scan forward for next local header signature if needed!
                var nextOffset = payloadStart + compressedSize
                val flags = ByteBuffer.wrap(header, 6, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
                if ((flags and 0x08) != 0) {
                    nextOffset = scanForNextLocalHeader(raf, payloadStart)
                }
                offset = nextOffset
            }
        }
        throw AssertionError("Entry $targetName not found in ZIP")
    }

    private fun scanForNextLocalHeader(raf: RandomAccessFile, from: Long): Long {
        val len = raf.length()
        val buf = ByteArray((len - from).toInt())
        raf.seek(from)
        raf.readFully(buf)
        for (i in 0 until buf.size - 4) {
            if (buf[i] == 0x50.toByte() && buf[i + 1] == 0x4B.toByte() &&
                buf[i + 2] == 0x03.toByte() && buf[i + 3] == 0x04.toByte()
            ) {
                return from + i
            }
        }
        return len
    }

    companion object {
        /**
         * Synthesizes a valid Android Binary XML (AXML) manifest byte array matching the
         * exact AOSP ResChunk_header / ResStringPool / ResXMLTree_node binary format.
         */
        fun buildSampleBinaryManifest(
            packageName: String,
            sharedUserId: String?,
            appLabel: String,
            providerAuthorities: String,
            customPermission: String,
            splitName: String? = null
        ): ByteArray {
            val strings = mutableListOf(
                // Indices 0..5 map to resourceIds below
                "label",
                "name",
                "sharedUserId",
                "authorities",
                "permission",
                "targetActivity",
                // Non-resource strings
                "http://schemas.android.com/apk/res/android",
                "android",
                "manifest",
                "package",
                packageName,
                "application",
                appLabel,
                ".NotesApp",
                "activity",
                ".MainActivity",
                "provider",
                ".FileProvider",
                providerAuthorities,
                "permission",
                customPermission,
                "uses-permission",
                "android.permission.INTERNET"
            )
            val resIds = intArrayOf(
                0x01010001, // 0: label
                0x01010003, // 1: name
                0x0101000b, // 2: sharedUserId
                0x01010018, // 3: authorities
                0x01010006, // 4: permission
                0x01010202  // 5: targetActivity
            )

            val sharedUserIdx = if (sharedUserId != null) {
                strings.add(sharedUserId)
                strings.lastIndex
            } else -1

            val splitAttrNameIdx = if (splitName != null) {
                strings.add("split")
                strings.lastIndex
            } else -1
            val splitAttrValIdx = if (splitName != null) {
                strings.add(splitName)
                strings.lastIndex
            } else -1

            val nsIdx = 6
            val manifestAttrs = mutableListOf(
                intArrayOf(-1, 9, 10, 0x03, 10) // package
            )
            if (sharedUserIdx >= 0) {
                manifestAttrs.add(intArrayOf(nsIdx, 2, sharedUserIdx, 0x03, sharedUserIdx))
            }
            if (splitAttrNameIdx >= 0) {
                manifestAttrs.add(intArrayOf(-1, splitAttrNameIdx, splitAttrValIdx, 0x03, splitAttrValIdx))
            }

            val chunks = mutableListOf<ByteArray>()
            // Start manifest
            chunks.add(buildStartElement(8, manifestAttrs))
            // <permission android:name="..."/>
            chunks.add(buildStartElement(19, listOf(intArrayOf(nsIdx, 1, 20, 0x03, 20))))
            chunks.add(buildEndElement(19))
            // <uses-permission android:name="android.permission.INTERNET"/>
            chunks.add(buildStartElement(21, listOf(intArrayOf(nsIdx, 1, 22, 0x03, 22))))
            chunks.add(buildEndElement(21))
            // <uses-permission android:name="customPermission"/>
            chunks.add(buildStartElement(21, listOf(intArrayOf(nsIdx, 1, 20, 0x03, 20))))
            chunks.add(buildEndElement(21))
            // <application android:label="..." android:name=".NotesApp">
            chunks.add(
                buildStartElement(
                    11,
                    listOf(
                        intArrayOf(nsIdx, 0, 12, 0x03, 12),
                        intArrayOf(nsIdx, 1, 13, 0x03, 13)
                    )
                )
            )
            // <activity android:name=".MainActivity"/>
            chunks.add(buildStartElement(14, listOf(intArrayOf(nsIdx, 1, 15, 0x03, 15))))
            chunks.add(buildEndElement(14))
            // <provider android:name=".FileProvider" android:authorities="..."/>
            chunks.add(
                buildStartElement(
                    16,
                    listOf(
                        intArrayOf(nsIdx, 1, 17, 0x03, 17),
                        intArrayOf(nsIdx, 3, 18, 0x03, 18)
                    )
                )
            )
            chunks.add(buildEndElement(16))
            chunks.add(buildEndElement(11)) // </application>
            chunks.add(buildEndElement(8)) // </manifest>

            val stringPool = buildUtf8StringPool(strings)
            val resMap = ByteBuffer.allocate(8 + resIds.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
                putShort(0x0180.toShort())
                putShort(8.toShort())
                putInt(8 + resIds.size * 4)
                resIds.forEach { putInt(it) }
            }.array()

            val totalSize = 8 + stringPool.size + resMap.size + chunks.sumOf { it.size }
            val out = ByteArrayOutputStream(totalSize)
            out.write(
                ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                    .putShort(0x0003.toShort())
                    .putShort(8.toShort())
                    .putInt(totalSize)
                    .array()
            )
            out.write(stringPool)
            out.write(resMap)
            chunks.forEach { out.write(it) }
            return out.toByteArray()
        }

        private fun buildUtf8StringPool(strings: List<String>): ByteArray {
            val data = ByteArrayOutputStream()
            val offsets = IntArray(strings.size)
            for (i in strings.indices) {
                offsets[i] = data.size()
                val s = strings[i]
                val utf8 = s.toByteArray(StandardCharsets.UTF_8)
                data.write(s.length)
                data.write(utf8.size)
                data.write(utf8)
                data.write(0)
            }
            while (data.size() % 4 != 0) data.write(0)
            val strBytes = data.toByteArray()
            val stringsStart = 28 + strings.size * 4
            val chunkSize = stringsStart + strBytes.size
            return ByteBuffer.allocate(chunkSize).order(ByteOrder.LITTLE_ENDIAN).apply {
                putShort(0x0001.toShort())
                putShort(28.toShort())
                putInt(chunkSize)
                putInt(strings.size)
                putInt(0)
                putInt(1 shl 8) // UTF-8
                putInt(stringsStart)
                putInt(0)
                offsets.forEach { putInt(it) }
                put(strBytes)
            }.array()
        }

        private fun buildStartElement(nameIdx: Int, attrs: List<IntArray>): ByteArray {
            val size = 36 + attrs.size * 20
            return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply {
                putShort(0x0102.toShort())
                putShort(16.toShort())
                putInt(size)
                putInt(1)
                putInt(-1)
                putInt(-1)
                putInt(nameIdx)
                putShort(20.toShort())
                putShort(20.toShort())
                putShort(attrs.size.toShort())
                putShort(0.toShort())
                putShort(0.toShort())
                putShort(0.toShort())
                for (a in attrs) {
                    putInt(a[0]) // ns
                    putInt(a[1]) // name
                    putInt(a[2]) // rawVal
                    putShort(8.toShort())
                    put(0.toByte())
                    put(a[3].toByte()) // type
                    putInt(a[4]) // data
                }
            }.array()
        }

        private fun buildEndElement(nameIdx: Int): ByteArray {
            return ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).apply {
                putShort(0x0103.toShort())
                putShort(16.toShort())
                putInt(24)
                putInt(1)
                putInt(-1)
                putInt(-1)
                putInt(nameIdx)
            }.array()
        }
    }
}
