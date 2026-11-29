package com.scluzlep.syncclipboard

import android.content.Context
import android.content.ContextWrapper
import com.scluzlep.syncclipboard.config.ConfigStore
import com.scluzlep.syncclipboard.config.InMemoryConfigBackingStore
import com.scluzlep.syncclipboard.engine.ClipboardChangeGate
import com.scluzlep.syncclipboard.engine.NodeSessionTransport
import com.scluzlep.syncclipboard.engine.NodeTransportFactory
import com.scluzlep.syncclipboard.engine.SyncEngine
import com.scluzlep.syncclipboard.history.HistoryMergePolicy
import com.scluzlep.syncclipboard.history.HistoryRepository
import com.scluzlep.syncclipboard.history.PendingUploadItem
import com.scluzlep.syncclipboard.history.SyncCursorRecord
import com.scluzlep.syncclipboard.model.HistoryFilterState
import com.scluzlep.syncclipboard.model.HistoryRecordDto
import com.scluzlep.syncclipboard.model.HistoryRecordUpdateDto
import com.scluzlep.syncclipboard.model.LocalHistoryItem
import com.scluzlep.syncclipboard.model.NodeProbeResult
import com.scluzlep.syncclipboard.model.ProfileDto
import com.scluzlep.syncclipboard.model.ProfileType
import com.scluzlep.syncclipboard.model.ServerCapabilitiesDto
import com.scluzlep.syncclipboard.model.ServerNode
import com.scluzlep.syncclipboard.protocol.ClipboardTransportClient
import com.scluzlep.syncclipboard.protocol.OfficialClipboardClient
import com.scluzlep.syncclipboard.protocol.ProfileHashUtils
import com.scluzlep.syncclipboard.protocol.RemoteProfileSnapshot
import com.scluzlep.syncclipboard.protocol.WebDavClipboardClient
import com.scluzlep.syncclipboard.selector.NetworkMonitor
import com.scluzlep.syncclipboard.selector.NodeProber
import com.scluzlep.syncclipboard.selector.ProbeBackend
import com.scluzlep.syncclipboard.update.AppUpdateManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

class UpdateAndClipBurstTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeHistoryRepo : HistoryRepository {
        private val items = ConcurrentHashMap<Triple<String, ProfileType, String>, LocalHistoryItem>()
        private val cursors = ConcurrentHashMap<String, SyncCursorRecord>()
        private val uploads = ConcurrentHashMap<Triple<String, ProfileType, String>, PendingUploadItem>()
        private val _filterFlow = MutableStateFlow(HistoryFilterState())
        override val filterFlow: StateFlow<HistoryFilterState> = _filterFlow.asStateFlow()
        private val _historyFlow = MutableStateFlow<List<LocalHistoryItem>>(emptyList())
        override val historyFlow: StateFlow<List<LocalHistoryItem>> = _historyFlow.asStateFlow()
        private val _availableTagsFlow = MutableStateFlow<List<String>>(emptyList())
        override val availableTagsFlow: StateFlow<List<String>> = _availableTagsFlow.asStateFlow()

        override fun setActiveNode(nodeStorageKey: String?) {}
        override fun setFilter(filter: HistoryFilterState) { _filterFlow.value = filter }
        override fun getItem(nodeStorageKey: String, type: ProfileType, hashUpper: String): LocalHistoryItem? =
            items[Triple(nodeStorageKey, type, hashUpper.uppercase())]
        override fun getAllForNode(nodeStorageKey: String, includeDeleted: Boolean): List<LocalHistoryItem> = emptyList()
        override fun upsertItem(item: LocalHistoryItem) {
            items[Triple(item.nodeStorageKey, item.type, item.hashUpper.uppercase())] = item
        }
        override fun mergeRemoteRecords(
            nodeStorageKey: String,
            records: List<HistoryRecordDto>,
            capabilities: ServerCapabilitiesDto
        ): List<LocalHistoryItem> = emptyList()
        override fun applyServerUpdate(
            nodeStorageKey: String,
            type: ProfileType,
            hashUpper: String,
            update: HistoryRecordUpdateDto,
            capabilities: ServerCapabilitiesDto
        ): LocalHistoryItem? = null
        override fun updateLocalDataPath(
            nodeStorageKey: String,
            type: ProfileType,
            hashUpper: String,
            localDataPath: String?,
            transferDataHash: String?
        ) {}
        override fun clearBackfillFlag(nodeStorageKey: String, type: ProfileType, hashUpper: String) {}
        override fun itemsNeedingMetadataBackfill(nodeStorageKey: String): List<LocalHistoryItem> = emptyList()
        override fun clearNodeHistory(nodeStorageKey: String) {}
        override fun getCursor(nodeStorageKey: String): SyncCursorRecord =
            cursors[nodeStorageKey] ?: SyncCursorRecord(nodeStorageKey)
        override fun saveCursor(cursor: SyncCursorRecord) { cursors[cursor.nodeStorageKey] = cursor }
        override fun enqueueUpload(item: PendingUploadItem) {
            uploads[Triple(item.nodeStorageKey, item.type, item.hashUpper.uppercase())] = item
        }
        override fun peekDueUploads(nodeStorageKey: String, nowMs: Long, limit: Int): List<PendingUploadItem> =
            uploads.values.toList()
        override fun removeUpload(nodeStorageKey: String, type: ProfileType, hashUpper: String) {
            uploads.remove(Triple(nodeStorageKey, type, hashUpper.uppercase()))
        }
        override fun markUploadRetry(
            nodeStorageKey: String,
            type: ProfileType,
            hashUpper: String,
            retryCount: Int,
            nextAttemptAtMs: Long,
            lastError: String?
        ) {}

        fun pendingUploadCount(): Int = uploads.size
    }

    private fun testContext(cacheDir: File): Context {
        return object : ContextWrapper(null) {
            override fun getPackageName(): String = "com.scluzlep.syncclipboard"
            override fun getApplicationContext(): Context = this
            override fun getCacheDir(): File = cacheDir
            override fun getFilesDir(): File = cacheDir
            override fun getSystemService(name: String): Any? = null
        }
    }

    @Test
    fun versionParsingAndComparison_matchesReleaseTagFormula() {
        val v101 = AppUpdateManager.parseReleaseVersion("v1.0.1")!!
        assertEquals("1.0.1", v101.first)
        assertEquals(1_000_002, v101.second)

        val v120 = AppUpdateManager.parseReleaseVersion("v1.2")!!
        assertEquals("1.2", v120.first)
        assertEquals(1_002_001, v120.second)

        assertTrue(AppUpdateManager.isNewerVersion(1_000_002, "1.0.1", 1_000_001, "1.0.0"))
        assertFalse(AppUpdateManager.isNewerVersion(1_000_001, "1.0.0", 1_000_002, "1.0.1"))
        assertFalse(AppUpdateManager.isNewerVersion(1_000_002, "1.0.1", 1_000_002, "1.0.1"))
        assertNull(AppUpdateManager.parseReleaseVersion("invalid-tag"))
    }

    @Test
    fun checkLatestReleaseAndDownloadVerifyApk_succeedsWithSha256Sums() = runBlocking {
        val cacheDir = tempFolder.newFolder("cache_ok")
        val server = MockWebServer()
        server.start()
        try {
            val apkBytes = "FAKE-SIGNED-APK-PAYLOAD-v1.0.1".toByteArray()
            val expectedSha = ProfileHashUtils.sha256Hex(apkBytes)
            val baseUrl = server.url("").toString().trimEnd('/')

            val releaseJson = """
                {
                  "tag_name": "v1.0.1",
                  "name": "SyncClipboard Xposed v1.0.1",
                  "body": "- Follow up v3.3.5 clip burst token\n- Add in-app updater",
                  "html_url": "https://github.com/Scluzlep/syncclipboard-Xposed/releases/tag/v1.0.1",
                  "published_at": "2026-11-30T00:00:00Z",
                  "draft": false,
                  "prerelease": false,
                  "assets": [
                    {
                      "name": "app-release-unsigned.apk",
                      "size": 100,
                      "browser_download_url": "$baseUrl/dl/unsigned.apk"
                    },
                    {
                      "name": "syncclipboard-xposed-v1.0.1.apk",
                      "size": ${apkBytes.size},
                      "browser_download_url": "$baseUrl/dl/syncclipboard-xposed-v1.0.1.apk",
                      "digest": "sha256:$expectedSha"
                    },
                    {
                      "name": "SHA256SUMS.txt",
                      "size": 128,
                      "browser_download_url": "$baseUrl/dl/SHA256SUMS.txt"
                    }
                  ]
                }
            """.trimIndent()

            server.enqueue(MockResponse().setResponseCode(200).setBody(releaseJson))
            server.enqueue(MockResponse().setResponseCode(200).setBody("$expectedSha  syncclipboard-xposed-v1.0.1.apk\n"))
            server.enqueue(MockResponse().setResponseCode(200).setBody(String(apkBytes)))

            val mgr = AppUpdateManager(
                context = testContext(cacheDir),
                apiBaseUrl = baseUrl,
                repoSlug = "Scluzlep/syncclipboard-Xposed"
            )

            val check = mgr.checkLatestRelease(currentVersionName = "1.0.0", currentVersionCode = 1_000_001).getOrThrow()
            assertTrue(check.hasUpdate)
            assertEquals("syncclipboard-xposed-v1.0.1.apk", check.latest.apkName)
            assertEquals(expectedSha, check.latest.assetSha256Hex)

            var lastProgressBytes = 0L
            val apkFile = mgr.downloadAndVerifyApk(check.latest) { downloaded, _ ->
                lastProgressBytes = downloaded
            }.getOrThrow()

            assertTrue(apkFile.exists())
            assertEquals(apkBytes.size.toLong(), apkFile.length())
            assertEquals(apkBytes.size.toLong(), lastProgressBytes)
            assertFalse(File(cacheDir, "updates/syncclipboard-xposed-v1.0.1.apk.part").exists())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun downloadAndVerifyApk_rejectsTamperedApkAndDeletesPartFile() = runBlocking {
        val cacheDir = tempFolder.newFolder("cache_tamper")
        val server = MockWebServer()
        server.start()
        try {
            val goodBytes = "CLEAN-APK".toByteArray()
            val goodSha = ProfileHashUtils.sha256Hex(goodBytes)
            val tamperedBytes = "TAMPERED-APK".toByteArray()
            val baseUrl = server.url("").toString().trimEnd('/')

            val releaseJson = """
                {
                  "tag_name": "v1.0.1",
                  "name": "v1.0.1",
                  "body": "",
                  "html_url": "https://github.com/Scluzlep/syncclipboard-Xposed/releases/tag/v1.0.1",
                  "published_at": "2026-11-30T00:00:00Z",
                  "draft": false,
                  "prerelease": false,
                  "assets": [
                    {
                      "name": "syncclipboard-xposed-v1.0.1.apk",
                      "size": ${tamperedBytes.size},
                      "browser_download_url": "$baseUrl/dl/syncclipboard-xposed-v1.0.1.apk"
                    },
                    {
                      "name": "SHA256SUMS.txt",
                      "size": 128,
                      "browser_download_url": "$baseUrl/dl/SHA256SUMS.txt"
                    }
                  ]
                }
            """.trimIndent()

            server.enqueue(MockResponse().setResponseCode(200).setBody(releaseJson))
            server.enqueue(MockResponse().setResponseCode(200).setBody("$goodSha  syncclipboard-xposed-v1.0.1.apk\n"))
            server.enqueue(MockResponse().setResponseCode(200).setBody(String(tamperedBytes)))

            val mgr = AppUpdateManager(
                context = testContext(cacheDir),
                apiBaseUrl = baseUrl,
                repoSlug = "Scluzlep/syncclipboard-Xposed"
            )
            val check = mgr.checkLatestRelease("1.0.0", 1_000_001).getOrThrow()
            val downloadResult = mgr.downloadAndVerifyApk(check.latest)

            assertTrue(downloadResult.isFailure)
            val updatesDir = File(cacheDir, "updates")
            assertFalse(File(updatesDir, "syncclipboard-xposed-v1.0.1.apk").exists())
            assertFalse(File(updatesDir, "syncclipboard-xposed-v1.0.1.apk.part").exists())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun clipboardChangeGate_cancelsSupersededBurstsWithoutCancellingOtpOrShare() = runBlocking {
        // 1. Direct gate cancellation test
        val gate = ClipboardChangeGate()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val completed = Collections.synchronizedList(mutableListOf<String>())

        val g1 = gate.nextGeneration()
        val j1: Job = scope.launch { delay(120); if (gate.isCurrent(g1)) completed += "first" }
        gate.replaceActiveJob(g1, j1)

        val g2 = gate.nextGeneration()
        val j2: Job = scope.launch { delay(120); if (gate.isCurrent(g2)) completed += "second" }
        gate.replaceActiveJob(g2, j2)

        val g3 = gate.nextGeneration()
        val j3: Job = scope.launch { delay(40); if (gate.isCurrent(g3)) completed += "third" }
        gate.replaceActiveJob(g3, j3)

        delay(220)
        assertEquals(listOf("third"), completed)
        assertTrue(j1.isCancelled)
        assertTrue(j2.isCancelled)

        // 2. End-to-end SyncEngine burst test: rapid clipboard texts only upload final item,
        // while OTP capture & ShareActivity uploads are never cancelled.
        val cacheDir = tempFolder.newFolder("engine_burst")
        val ctx = testContext(cacheDir)
        val node = ServerNode(id = "n1", name = "Node1", baseUrl = "https://sync.example.com")
        val configStore = ConfigStore(InMemoryConfigBackingStore()).apply {
            update { it.copy(nodes = listOf(node), writeOtpToClipboard = false) }
        }
        val historyRepo = FakeHistoryRepo()
        val uploadedTexts = Collections.synchronizedList(mutableListOf<String>())

        val transportFactory = NodeTransportFactory { _ ->
            val fakeClient = object : ClipboardTransportClient {
                override suspend fun testConnection() {}
                override suspend fun initialize() {}
                override suspend fun getProfile(): RemoteProfileSnapshot = RemoteProfileSnapshot(ProfileDto())
                override suspend fun setProfile(profile: ProfileDto) {
                    delay(80)
                    uploadedTexts += profile.text
                }
                override suspend fun uploadFile(fileName: String, localFile: File) {}
                override suspend fun downloadFile(fileName: String, destFile: File) {}
                override fun close() {}
            }
            object : NodeSessionTransport {
                override val client: ClipboardTransportClient = fakeClient
                override val officialClient: OfficialClipboardClient? = null
                override val webDavClient: WebDavClipboardClient? = null
                override suspend fun connectRealtime(
                    scope: CoroutineScope,
                    onConnected: () -> Unit,
                    onProfileChanged: (ProfileDto) -> Unit,
                    onHistoryChanged: (HistoryRecordDto) -> Unit,
                    onDisconnected: (Throwable?) -> Unit
                ) = onConnected()
                override suspend fun disconnectRealtime() {}
                override fun close() {}
            }
        }

        val engine = SyncEngine(
            context = ctx,
            configStore = configStore,
            historyStore = historyRepo,
            networkMonitor = NetworkMonitor(ctx),
            nodeProber = NodeProber(customBackend = object : ProbeBackend {
                override suspend fun probe(node: ServerNode) = NodeProbeResult(node.id, true, 10L)
            }),
            transportFactory = transportFactory,
            engineScope = scope
        )

        engine.activateNode(node)
        delay(50)

        engine.engineBridge.onClipboardTextChanged("burst-1", false, 1L)
        delay(10)
        engine.engineBridge.onClipboardTextChanged("burst-2", false, 2L)
        delay(10)
        engine.engineBridge.onClipboardTextChanged("burst-final", false, 3L)

        // Fire an OTP notification & ShareActivity upload right after; neither may be cancelled
        engine.engineBridge.onOtpNotificationCandidate("com.android.mms", "验证码：918273，5分钟有效", 4L)
        val shareRes = engine.shareUrisOrText("shared-note", emptyList())
        assertTrue(shareRes.isSuccess)

        delay(450)
        assertFalse(uploadedTexts.contains("burst-1"))
        assertFalse(uploadedTexts.contains("burst-2"))
        assertTrue(uploadedTexts.contains("burst-final"))
        assertTrue(uploadedTexts.contains("918273"))
        assertTrue(uploadedTexts.contains("shared-note"))
        assertEquals(0, historyRepo.pendingUploadCount())
        engine.shutdown()
    }
}
