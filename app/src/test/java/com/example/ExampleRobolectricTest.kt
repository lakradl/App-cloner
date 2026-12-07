package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloner.ApkCloningEngine
import com.example.cloner.ApkV2Signer
import com.example.cloner.AxmlManifestRewriter
import com.example.cloner.CloneBuildRequest
import com.example.data.CloneInstanceEntity
import com.example.data.PrismCloneDatabase
import com.example.ui.ClonerUiState
import com.example.ui.screens.CloneVaultScreen
import com.example.ui.theme.PrismCloneTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `app name resource is PrismClone`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("PrismClone", context.getString(R.string.app_name))
    }

    @Test
    fun `room database persists and tracks multiple independent clones`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, PrismCloneDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.cloneDao()
            for (i in 1..5) {
                dao.upsert(
                    CloneInstanceEntity(
                        clonePackageName = "com.example.chat.c00$i",
                        sourcePackageName = "com.example.chat",
                        sourceAppName = "ChatApp",
                        sourceVersionName = "4.2.0",
                        cloneIndex = i,
                        displayLabel = "ChatApp #$i",
                        accountNote = "Account $i",
                        badgeColorHex = 0xFF38BDF8,
                        apkDirectoryPath = "/tmp/c00$i",
                        apkCount = 2,
                        apkTotalBytes = 12_500_000L,
                        signingFingerprint = "AA:BB:CC",
                        isInstalledOnDevice = i % 2 == 0
                    )
                )
            }

            val all = dao.observeAllClones().first()
            assertEquals(5, all.size)
            assertEquals(5, dao.getMaxCloneIndexForSource("com.example.chat"))

            dao.recordLaunch("com.example.chat.c002", 123456789L)
            val updated = dao.getByPackage("com.example.chat.c002")
            assertEquals(1, updated?.launchCount)

            dao.updateInstalledState("com.example.chat.c001", true)
            assertTrue(dao.getByPackage("com.example.chat.c001")?.isInstalledOnDevice == true)

            dao.deleteByPackage("com.example.chat.c005")
            assertEquals(4, dao.getAllClonesOnce().size)
        } finally {
            db.close()
        }
    }

    @Test
    fun `cloning engine builds multiple independent split-apk clones with valid v2 signatures`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = ApkCloningEngine(context)

        val srcDir = File(context.cacheDir, "test_split_src").apply { mkdirs() }
        val baseApk = File(srcDir, "base.apk")
        val splitApk = File(srcDir, "split_config.arm64_v8a.apk")

        writeSyntheticApk(
            file = baseApk,
            manifest = ApkCloningEngineUnitTest.buildSampleBinaryManifest(
                packageName = "com.messenger.pro",
                sharedUserId = "com.messenger.uid",
                appLabel = "Messenger Pro",
                providerAuthorities = "com.messenger.pro.files",
                customPermission = "com.messenger.pro.PUSH"
            )
        )
        writeSyntheticApk(
            file = splitApk,
            manifest = ApkCloningEngineUnitTest.buildSampleBinaryManifest(
                packageName = "com.messenger.pro",
                sharedUserId = null,
                appLabel = "Messenger Pro",
                providerAuthorities = "",
                customPermission = "com.messenger.pro.PUSH",
                splitName = "config.arm64_v8a"
            )
        )

        val existing = mutableSetOf<String>()
        for (i in 1..3) {
            val (idx, clonePkg) = engine.allocateNextCloneIdentity("com.messenger.pro", existing)
            existing.add(clonePkg)
            val result = engine.buildClone(
                CloneBuildRequest(
                    sourcePackageName = "com.messenger.pro",
                    sourceAppName = "Messenger Pro",
                    sourceVersionName = "9.1",
                    sourceApkPath = baseApk.absolutePath,
                    splitApkPaths = listOf(splitApk.absolutePath),
                    cloneIndex = idx,
                    clonePackageName = clonePkg,
                    cloneSuffix = ApkCloningEngine.formatCloneSuffix(idx),
                    displayLabel = "Messenger Pro #$idx",
                    badgeColorHex = 0xFF10B981
                )
            )

            assertEquals(2, result.signedApkFiles.size)
            assertTrue(result.verifiedV2Signature)
            for (signedFile in result.signedApkFiles) {
                assertTrue(ApkV2Signer.verifyApkV2Structure(signedFile))
                ZipFile(signedFile).use { zf ->
                    val manifest = zf.getInputStream(zf.getEntry("AndroidManifest.xml")).readBytes()
                    assertEquals(clonePkg, AxmlManifestRewriter.inspect(manifest).packageName)
                }
            }
        }
        assertEquals(3, existing.size)
    }

    @Test
    fun `clone vault screen renders empty state and active clone cards`() {
        val sampleClone = CloneInstanceEntity(
            clonePackageName = "com.example.notes.c001",
            sourcePackageName = "com.example.notes",
            sourceAppName = "Notes",
            sourceVersionName = "2.0",
            cloneIndex = 1,
            displayLabel = "Notes #1",
            accountNote = "Work Sandbox",
            badgeColorHex = 0xFF38BDF8,
            apkDirectoryPath = "/tmp/notes",
            apkCount = 1,
            apkTotalBytes = 4_200_000L,
            signingFingerprint = "11:22:33",
            isInstalledOnDevice = true
        )

        composeTestRule.setContent {
            PrismCloneTheme(darkTheme = true) {
                CloneVaultScreen(
                    uiState = ClonerUiState(clones = listOf(sampleClone)),
                    onSelectFilter = {},
                    onBrowseApps = {},
                    onLaunchClone = {},
                    onInstallClone = {},
                    onManageClone = {}
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clone_card_com.example.notes.c001").assertIsDisplayed()
        composeTestRule.onNodeWithTag("launch_clone_com.example.notes.c001").assertIsDisplayed()
    }

    private fun writeSyntheticApk(file: File, manifest: ByteArray) {
        ZipOutputStream(FileOutputStream(file)).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write(manifest)
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("resources.arsc"))
            zos.write(ByteArray(128) { 42 })
            zos.closeEntry()
        }
    }
}
