package com.example.cloner

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipFile

data class CloneBuildRequest(
    val sourcePackageName: String,
    val sourceAppName: String,
    val sourceVersionName: String,
    val sourceApkPath: String,
    val splitApkPaths: List<String>,
    val cloneIndex: Int,
    val clonePackageName: String,
    val cloneSuffix: String,
    val displayLabel: String,
    val badgeColorHex: Long,
    val stripSharedUserId: Boolean = true,
    val disambiguateProviders: Boolean = true,
    val disambiguatePermissions: Boolean = true
)

data class CloneBuildResult(
    val clonePackageName: String,
    val outputDirectory: File,
    val signedApkFiles: List<File>,
    val totalOutputSizeBytes: Long,
    val signingFingerprint: String,
    val verifiedV2Signature: Boolean
)

data class CloneBuildProgress(
    val currentInstanceIndex: Int,
    val totalInstances: Int,
    val currentLabel: String,
    val stage: String,
    val fraction: Float
)

/**
 * Core APK Cloning Engine.
 *
 * Reads the installed app's base.apk (and all split_config.*.apk files), rewrites every
 * binary AndroidManifest.xml with a unique package ID and disambiguated providers/permissions,
 * zip-aligns resources.arsc (4B) and native .so libraries (4KB), signs with JAR v1 + APK
 * Signature Scheme v2, and verifies the resulting installable APK set.
 */
class ApkCloningEngine(
    private val context: Context,
    val signingKeyManager: SigningKeyManager = SigningKeyManager(File(context.filesDir, "keystore"))
) {

    val clonesRootDir: File
        get() = File(context.filesDir, "clones").apply { if (!exists()) mkdirs() }

    /**
     * Allocates a guaranteed unique Android package name for the next clone instance.
     * Supports unlimited clones (c001, c002, ..., c010, c099, c100, c1000...) with no cap.
     */
    fun allocateNextCloneIdentity(
        sourcePackageName: String,
        existingPackages: Set<String>,
        startIndex: Int = 1
    ): Pair<Int, String> {
        var idx = startIndex.coerceAtLeast(1)
        val pm = context.packageManager
        while (true) {
            val suffix = formatCloneSuffix(idx)
            val candidate = buildClonePackageName(sourcePackageName, suffix)
            val existsOnDevice = runCatching {
                pm.getPackageInfo(candidate, 0)
                true
            }.getOrDefault(false)
            if (candidate !in existingPackages && !existsOnDevice) {
                return idx to candidate
            }
            idx++
        }
    }

    suspend fun buildClone(
        request: CloneBuildRequest,
        onStageUpdate: (stage: String, fraction: Float) -> Unit = { _, _ -> }
    ): CloneBuildResult = withContext(Dispatchers.IO) {
        val outputDir = File(clonesRootDir, request.clonePackageName)
        if (outputDir.exists()) outputDir.deleteRecursively()
        outputDir.mkdirs()

        val sourceFiles = buildList {
            add(File(request.sourceApkPath) to false)
            request.splitApkPaths.forEach { add(File(it) to true) }
        }

        require(sourceFiles.first().first.exists()) {
            "Source APK not accessible at ${request.sourceApkPath}"
        }

        onStageUpdate("Loading RSA-2048 signing key", 0.05f)
        val credentials = signingKeyManager.getOrCreateCredentials()
        val signedOutputs = mutableListOf<File>()

        try {
            sourceFiles.forEachIndexed { idx, (srcFile, isSplit) ->
                val baseWeight = idx.toFloat() / sourceFiles.size.toFloat()
                val stepSpan = 0.85f / sourceFiles.size.toFloat()

                val targetFileName = if (!isSplit) "base.apk" else srcFile.name
                val targetFile = File(outputDir, targetFileName)

                onStageUpdate(
                    if (!isSplit) "Rewriting base AndroidManifest.xml" else "Rewriting ${srcFile.name}",
                    0.08f + baseWeight * 0.85f
                )

                val originalManifest = extractManifestBytes(srcFile)
                val rewriteConfig = ManifestRewriteConfig(
                    newPackageName = request.clonePackageName,
                    cloneSuffix = request.cloneSuffix,
                    customLabel = if (!isSplit) request.displayLabel else null,
                    stripSharedUserId = request.stripSharedUserId,
                    disambiguateProviders = request.disambiguateProviders,
                    disambiguatePermissions = request.disambiguatePermissions,
                    isSplitManifest = isSplit
                )
                val rewrittenManifest = AxmlManifestRewriter.rewrite(originalManifest, rewriteConfig)

                onStageUpdate(
                    if (!isSplit) "ZipAligning & signing base.apk (v1 + v2)" else "Signing ${srcFile.name} (v2)",
                    0.08f + baseWeight * 0.85f + stepSpan * 0.25f
                )

                ApkV2Signer.repackageAndSign(
                    sourceApk = srcFile,
                    outputApk = targetFile,
                    rewrittenManifest = rewrittenManifest,
                    credentials = credentials,
                    onEntryProgress = { entryFrac ->
                        onStageUpdate(
                            if (!isSplit) "Repackaging base.apk (${(entryFrac * 100).toInt()}%)"
                            else "Repackaging ${srcFile.name}",
                            0.08f + baseWeight * 0.85f + stepSpan * (0.25f + entryFrac * 0.65f)
                        )
                    }
                )

                signedOutputs.add(targetFile)
            }

            onStageUpdate("Verifying APK Signature Scheme v2", 0.95f)
            val allVerified = signedOutputs.all { ApkV2Signer.verifyApkV2Structure(it) }
            require(allVerified) { "APK Signature Scheme v2 integrity verification failed" }

            // Also verify rewritten manifest package matches target
            val verifiedManifest = AxmlManifestRewriter.inspect(extractManifestBytes(signedOutputs.first()))
            require(verifiedManifest.packageName == request.clonePackageName) {
                "Manifest rewrite verification mismatch: expected ${request.clonePackageName}, got ${verifiedManifest.packageName}"
            }

            onStageUpdate("Clone build complete", 1.0f)

            CloneBuildResult(
                clonePackageName = request.clonePackageName,
                outputDirectory = outputDir,
                signedApkFiles = signedOutputs,
                totalOutputSizeBytes = signedOutputs.sumOf { it.length() },
                signingFingerprint = credentials.sha256Fingerprint,
                verifiedV2Signature = allVerified
            )
        } catch (t: Throwable) {
            outputDir.deleteRecursively()
            throw t
        }
    }

    fun deleteCloneArtifacts(clonePackageName: String) {
        val dir = File(clonesRootDir, clonePackageName)
        if (dir.exists()) dir.deleteRecursively()
    }

    fun purgeAllStagingApks(): Long {
        val before = AppCompatibilityAnalyzer.calculateDirectorySize(clonesRootDir)
        clonesRootDir.listFiles()?.forEach { it.deleteRecursively() }
        return before
    }

    private fun extractManifestBytes(apkFile: File): ByteArray {
        ZipFile(apkFile).use { zip ->
            val entry = zip.getEntry("AndroidManifest.xml")
                ?: throw IllegalStateException("AndroidManifest.xml missing in ${apkFile.name}")
            return zip.getInputStream(entry).use { it.readBytes() }
        }
    }

    companion object {
        fun formatCloneSuffix(index: Int): String =
            "c%03d".format(index.coerceAtLeast(1))

        fun buildClonePackageName(sourcePackage: String, suffix: String): String {
            // Android package segments must start with a letter and contain [a-zA-Z0-9_]
            val sanitizedSuffix = suffix.lowercase().filter { it.isLetterOrDigit() || it == '_' }
                .let { if (it.isEmpty() || !it.first().isLetter()) "c$it" else it }
            return "$sourcePackage.$sanitizedSuffix"
        }
    }
}
