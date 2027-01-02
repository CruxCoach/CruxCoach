package com.cruxcoach.android.nostr.backup

import android.app.Application
import com.cruxcoach.android.data.PendingImports
import com.cruxcoach.data.CruxCoachBackup
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.spyk
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** On a new phone the restored file is the one the next backup replaces; before, nothing ever deleted it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class BackupRestoreReplacesOldFileTest {
    private val prefs = mockk<BackupPreferences>(relaxed = true)
    private val pending = mockk<PendingImports>()
    private val repository = spyk(BackupRepository(mockk(), mockk(), mockk(), mockk(), prefs,
        mockk(), mockk(), mockk(), mockk(), mockk(), mockk(), mockk(), mockk(), pending))

    private val key = ByteArray(32) { 7 }
    private val keyHex = key.joinToString("") { "%02x".format(it) }
    private val sha = "ab".repeat(32)
    private val pointer = BackupPointer(
        sha256 = sha, size = 100, servers = listOf("https://blossom.example.org"),
        previousSha256 = null, updatedAt = 1_700_000_000, deviceId = "old-phone", categories = emptyList(),
    )

    private fun event(content: String) = MinimalEvent("1", OWNER, 30078, 1_700_000_000, emptyList(), content, "")

    private suspend fun restore() = repository.restore(BackupInfo(pointer, event("pointer"), event("wrapped")))

    @Before fun setUp() {
        mockkObject(CruxCoachBackup)
        every { CruxCoachBackup.preview(any()) } returns CruxCoachBackup.ImportPreview(boardAscents = 3)
        every { repository.ownPubkey() } returns OWNER
        coEvery { repository.nip44DecryptToSelf("wrapped") } returns keyHex
        coEvery { repository.nip44EncryptToSelf(keyHex) } returns "wrapped again"
        coEvery { repository.downloadBlob(pointer, any()) } answers {
            BackupCrypto.encrypt(BackupCompression.compress("{}".toByteArray()), key)
        }
        every { pending.restoreOrStageOwnClimbs(any(), any()) } returns PendingImports.OwnClimbsOutcome()
        every { pending.linkImportedLogs() } returns mockk()
    }

    @After fun tearDown() = unmockkObject(CruxCoachBackup)

    private fun imports(result: () -> CruxCoachBackup.ImportResult) = every {
        CruxCoachBackup.import(
            jsonString = any(), selectedCategories = any(), userRepository = any(), bodyStatRepository = any(),
            workoutRepository = any(), climbRepository = any(), planRepository = any(), personalBoardRepo = any(),
            boardRepository = any(), transactionRunner = any(), expectedNostrPubkey = any(),
            restoreOwnClimbsNow = any(), athleteRestore = any(), athleteLegacyBodyStats = any(),
        )
    } answers { result() }

    @Test fun `a restored backup is remembered as the file the next backup replaces`() = runTest {
        imports { CruxCoachBackup.ImportResult(boardAscents = 3) }

        assertEquals(3, restore().logbookEntriesInBackup)

        coVerify(exactly = 1) { prefs.setPreviousBlobSha256(sha) }
    }

    @Test fun `restored logs are filled from the catalogues, a restore without new logs is not`() = runTest {
        imports { CruxCoachBackup.ImportResult(skippedDuplicates = 3) }
        restore()
        verify(exactly = 0) { pending.linkImportedLogs() }

        imports { CruxCoachBackup.ImportResult(boardBids = 1) }
        restore()
        verify(exactly = 1) { pending.linkImportedLogs() }
    }

    @Test fun `a restore that failed leaves the file alone`() = runTest {
        imports { error("import failed") }

        assertTrue(runCatching { restore() }.isFailure)

        coVerify(exactly = 0) { prefs.setPreviousBlobSha256(any()) }
    }

    private companion object { val OWNER = "cd".repeat(32) }
}
