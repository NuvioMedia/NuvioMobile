package com.nuvio.app.features.plugins

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.nuvio.app.core.build.AppVersionConfig
import com.nuvio.app.features.plugins.cloudstream.DevSideloadManager
import com.nuvio.app.features.plugins.cloudstream.ExternalExtensionLoader
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DevSideloadManagerTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @BeforeTest
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        PluginStorage.initialize(context)
        PluginRepository.clearLocalState()
    }

    @AfterTest
    fun tearDown() {
        PluginRepository.clearLocalState()
    }

    @Test
    fun gateFalseHidesUiAndBlocksImport() = runTest {
        assertFalse(AppVersionConfig.DEV_SIDELOAD_ENABLED)

        composeRule.setContent {
            DevSideloadSettingsSection(
                devScrapers = emptyList(),
                onToggleScraper = { _, _ -> },
            )
        }
        composeRule.onNodeWithText("إضافات تطوير").assertDoesNotExist()
        composeRule.onNodeWithText("استيراد إضافة CS3 محلية").assertDoesNotExist()

        val cs3Bytes = buildTestCs3Bytes("KaaPrototype")
        val inspectResult = DevSideloadManager.inspectStream(
            fileName = "kaa.cs3",
            input = ByteArrayInputStream(cs3Bytes),
            isGateEnabled = { false },
        )
        assertTrue(inspectResult.isFailure)

        val preview = DevSideloadManager.inspectStream(
            fileName = "kaa.cs3",
            input = ByteArrayInputStream(cs3Bytes),
            isGateEnabled = { true },
        ).getOrThrow()

        val tempDir = Files.createTempDirectory("nuvio-dev-gate").toFile()
        try {
            val installResult = DevSideloadManager.installConfirmed(
                preview = preview,
                extensionsDirProvider = { tempDir },
                isGateEnabled = { false },
            )
            assertTrue(installResult.isFailure)
            assertTrue(tempDir.listFiles().isNullOrEmpty())
            assertTrue(PluginRepository.uiState.value.scrapers.none { it.isDevSideload() })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun rejectsFileLargerThan10Mb() = runTest {
        val oversized = ByteArray(DevSideloadManager.MAX_DEV_CS3_SIZE.toInt() + 1)
        val result = DevSideloadManager.inspectStream(
            fileName = "too-big.cs3",
            input = ByteArrayInputStream(oversized),
            isGateEnabled = { true },
        )
        assertTrue(result.isFailure)
    }

    @Test
    fun installRegistersDisabledDevScraperWithoutTouchingPinsAndDeleteClearsFileAndRecord() = runTest {
        val cs3Bytes = buildTestCs3Bytes("KaaPrototype")
        val expectedSha = MessageDigest.getInstance("SHA-256")
            .digest(cs3Bytes)
            .joinToString("") { "%02x".format(it) }

        val preview = DevSideloadManager.inspectStream(
            fileName = "KaaPrototypeProvider.cs3",
            input = ByteArrayInputStream(cs3Bytes),
            isGateEnabled = { true },
        ).getOrThrow()

        assertEquals(expectedSha, preview.sha256)
        assertEquals("KaaPrototype", preview.internalName)
        assertEquals(cs3Bytes.size.toLong(), preview.sizeBytes)

        val tempDir = Files.createTempDirectory("nuvio-dev-install").toFile()
        try {
            val installed = DevSideloadManager.installConfirmed(
                preview = preview,
                extensionsDirProvider = { tempDir },
                isGateEnabled = { true },
                registerScraper = { scraper ->
                    PluginRepository.registerDevSideloadScraper(scraper, isGateEnabled = { true })
                },
                evictCache = {},
            ).getOrThrow()

            assertEquals("dev:KaaPrototype", installed.id)
            assertFalse(installed.enabled)

            val expectedFile = File(tempDir, "${ExternalExtensionLoader.safeFileName(installed.id)}.cs3")
            assertTrue(expectedFile.exists())
            assertTrue(PluginRepository.uiState.value.scrapers.any { it.id == "dev:KaaPrototype" })

            val pins = context.getSharedPreferences("nuvio_cs3_pins", Context.MODE_PRIVATE)
            assertFalse(pins.contains("dev:KaaPrototype:sha256"))

            DevSideloadManager.deleteDevPlugin(
                scraperId = "dev:KaaPrototype",
                deleteFileAndCache = { id ->
                    File(tempDir, "${ExternalExtensionLoader.safeFileName(id)}.cs3").delete()
                },
                unregisterScraper = { id ->
                    PluginRepository.removeDevSideloadScraper(id)
                },
            )

            assertFalse(expectedFile.exists())
            assertTrue(PluginRepository.uiState.value.scrapers.none { it.id == "dev:KaaPrototype" })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun rejectsInvalidCs3MissingManifestClassesDexOrPluginClassName() = runTest {
        val missingManifest = buildZipBytes(
            "classes.dex" to byteArrayOf(1, 2, 3),
        )
        val missingDex = buildZipBytes(
            "manifest.json" to """{"pluginClassName":"com.example.TestPlugin","name":"Test","version":1}""".toByteArray(),
        )
        val missingPluginClass = buildZipBytes(
            "classes.dex" to byteArrayOf(1, 2, 3),
            "manifest.json" to """{"name":"Test","version":1}""".toByteArray(),
        )

        listOf(missingManifest, missingDex, missingPluginClass).forEach { bytes ->
            val res = DevSideloadManager.inspectStream(
                fileName = "bad.cs3",
                input = ByteArrayInputStream(bytes),
                isGateEnabled = { true },
            )
            assertTrue(res.isFailure)
            assertEquals(DevSideloadManager.INVALID_CS3_MESSAGE, res.exceptionOrNull()?.message)
        }
    }

    private fun buildTestCs3Bytes(name: String): ByteArray = buildZipBytes(
        "classes.dex" to byteArrayOf(1, 2, 3, 4),
        "manifest.json" to """{"pluginClassName":"com.example.${name}Plugin","name":"$name","version":1,"tvTypes":["Anime"]}""".toByteArray(Charsets.UTF_8),
    )

    private fun buildZipBytes(vararg entries: Pair<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            entries.forEach { (entryName, data) ->
                zos.putNextEntry(ZipEntry(entryName))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }
}

