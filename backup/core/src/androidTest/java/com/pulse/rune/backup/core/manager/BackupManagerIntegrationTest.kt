package com.pulse.rune.backup.core.manager

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pulse.rune.backup.api.BackupState
import com.pulse.rune.backup.api.ConflictResolution
import com.pulse.rune.backup.api.DEFAULT_VAULT_ALIAS
import com.pulse.rune.backup.api.SyncIssueKind
import com.pulse.rune.backup.api.SyncTrigger
import com.pulse.rune.backup.api.VaultAlreadyExistsException
import com.pulse.rune.backup.api.WrongBackupPasswordException
import com.pulse.rune.backup.core.dev.DevDriveFolder
import com.pulse.rune.backup.core.dev.LocalFolderDriveClient
import com.pulse.rune.backup.core.drive.DriveClient
import com.pulse.rune.backup.core.testing.BackupTestDevice
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

// Full end-to-end BackupManagerImpl integration tests, running against a
// real in-memory Room DB per simulated device and the local-folder
// DriveClient/auth stand-ins (see com.pulse.rune.backup.core.dev) instead of
// real Google Drive - the same dev backend a human can flip on in
// Developer Options, just driven from a test instead of by hand. Every
// test gets a fresh "cloud" folder (see setUp), so tests never see each
// other's data.
@RunWith(AndroidJUnit4::class)
class BackupManagerIntegrationTest {

    private lateinit var context: Context
    private lateinit var driveClient: DriveClient
    private var deviceCounter = 0
    private val devices = mutableListOf<BackupTestDevice>()

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        DevDriveFolder.dir(context).listFiles()?.forEach { it.delete() }
        driveClient = LocalFolderDriveClient(context)
    }

    @After
    fun tearDown() {
        devices.forEach { it.close() }
        devices.clear()
    }

    private fun newDevice(): BackupTestDevice =
        BackupTestDevice(context, driveClient, cipherKeyAlias = "integration-test-device-${deviceCounter++}-${UUID.randomUUID()}")
            .also { devices.add(it) }

    private fun code(value: String = "AAAA-BBBB-CCCC-DDDD") = value.toCharArray()

    @Test
    fun generateKeyAndLinkAccount_onFreshAccount_mintsVaultAndBecomesReady() = runBlocking {
        val device = newDevice()

        val result = device.manager.generateKeyAndLinkAccount(device.host, code(), DEFAULT_VAULT_ALIAS)

        assertTrue(result.isSuccess)
        assertTrue(device.manager.backupState.value is BackupState.Ready)
        assertEquals(1, device.syncScheduler.scheduleCalls)
    }

    @Test
    fun syncNow_afterCreatingSecret_pushesItToTheSharedDrive() = runBlocking {
        val device = newDevice()
        device.manager.generateKeyAndLinkAccount(device.host, code(), DEFAULT_VAULT_ALIAS).getOrThrow()
        val ref = device.createSecret("Wi-Fi", "hunter2")

        val report = device.manager.syncNow(device.host, device.cipherManager, SyncTrigger.USER_REQUESTED)

        assertEquals(1, report.pushed)
        assertEquals(0, report.failed)
        val remoteFiles = driveClient.listAppDataFiles("ignored").getOrThrow()
        assertTrue(remoteFiles.any { it.appProperties["secretId"] == ref.id })
    }

    @Test
    fun secondDevice_restoringSameVault_pullsThePushedSecret() = runBlocking {
        val deviceA = newDevice()
        deviceA.manager.generateKeyAndLinkAccount(deviceA.host, code(), DEFAULT_VAULT_ALIAS).getOrThrow()
        val ref = deviceA.createSecret("Wi-Fi", "hunter2")
        deviceA.manager.syncNow(deviceA.host, deviceA.cipherManager, SyncTrigger.USER_REQUESTED)

        val deviceB = newDevice()
        deviceB.manager.saveBackupKey(code()).getOrThrow()
        val linkResult = deviceB.manager.linkAccount(deviceB.host, DEFAULT_VAULT_ALIAS)
        assertTrue(linkResult.isSuccess)
        val report = deviceB.manager.syncNow(deviceB.host, deviceB.cipherManager, SyncTrigger.USER_REQUESTED)

        assertEquals(1, report.pulled)
        assertEquals("Wi-Fi", deviceB.readSecretTitle(ref.id))
        assertEquals("hunter2", deviceB.readSecretBody(ref.id))
    }

    @Test
    fun generateKeyAndLinkAccount_whenVaultAlreadyExistsForAlias_fails() = runBlocking {
        val deviceA = newDevice()
        deviceA.manager.generateKeyAndLinkAccount(deviceA.host, code(), DEFAULT_VAULT_ALIAS).getOrThrow()

        val deviceB = newDevice()
        val result = deviceB.manager.generateKeyAndLinkAccount(deviceB.host, code("ZZZZ-ZZZZ-ZZZZ-ZZZZ"), DEFAULT_VAULT_ALIAS)

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is VaultAlreadyExistsException)
    }

    @Test
    fun linkAccount_withWrongStoredCode_failsWithWrongBackupPasswordException() = runBlocking {
        val deviceA = newDevice()
        deviceA.manager.generateKeyAndLinkAccount(deviceA.host, code(), DEFAULT_VAULT_ALIAS).getOrThrow()

        val deviceB = newDevice()
        deviceB.manager.saveBackupKey(code("WRONG-WRONG-WRONG-WRONG")).getOrThrow()
        val result = deviceB.manager.linkAccount(deviceB.host, DEFAULT_VAULT_ALIAS)

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is WrongBackupPasswordException)
        // A rejected link must never clobber whatever was there before.
        assertFalse(deviceB.manager.backupState.value is BackupState.Ready)
    }

    @Test
    fun editOnRestoredDevice_pushesBack_andOriginalDevicePullsTheEdit() = runBlocking {
        val deviceA = newDevice()
        deviceA.manager.generateKeyAndLinkAccount(deviceA.host, code(), DEFAULT_VAULT_ALIAS).getOrThrow()
        val ref = deviceA.createSecret("Wi-Fi", "hunter2")
        deviceA.manager.syncNow(deviceA.host, deviceA.cipherManager, SyncTrigger.USER_REQUESTED)

        val deviceB = newDevice()
        deviceB.manager.saveBackupKey(code()).getOrThrow()
        deviceB.manager.linkAccount(deviceB.host, DEFAULT_VAULT_ALIAS).getOrThrow()
        deviceB.manager.syncNow(deviceB.host, deviceB.cipherManager, SyncTrigger.USER_REQUESTED)

        deviceB.editSecret(ref.id, "Wi-Fi", "new-password")
        val pushReport = deviceB.manager.syncNow(deviceB.host, deviceB.cipherManager, SyncTrigger.USER_REQUESTED)
        assertEquals(1, pushReport.pushed)

        val pullReport = deviceA.manager.syncNow(deviceA.host, deviceA.cipherManager, SyncTrigger.USER_REQUESTED)
        assertEquals(1, pullReport.pulled)
        assertEquals("new-password", deviceA.readSecretBody(ref.id))
    }

    @Test
    fun deleteOnOneDevice_propagatesTombstoneToTheOtherDevice() = runBlocking {
        val deviceA = newDevice()
        deviceA.manager.generateKeyAndLinkAccount(deviceA.host, code(), DEFAULT_VAULT_ALIAS).getOrThrow()
        val ref = deviceA.createSecret("Wi-Fi", "hunter2")
        deviceA.manager.syncNow(deviceA.host, deviceA.cipherManager, SyncTrigger.USER_REQUESTED)

        val deviceB = newDevice()
        deviceB.manager.saveBackupKey(code()).getOrThrow()
        deviceB.manager.linkAccount(deviceB.host, DEFAULT_VAULT_ALIAS).getOrThrow()
        deviceB.manager.syncNow(deviceB.host, deviceB.cipherManager, SyncTrigger.USER_REQUESTED)
        assertEquals("hunter2", deviceB.readSecretBody(ref.id))

        deviceA.deleteSecret(ref.id)
        deviceA.manager.syncNow(deviceA.host, deviceA.cipherManager, SyncTrigger.USER_REQUESTED)

        deviceB.manager.syncNow(deviceB.host, deviceB.cipherManager, SyncTrigger.USER_REQUESTED)
        assertNull(deviceB.readSecretBody(ref.id))
    }

    // Shared setup for the three conflict-focused tests below: deviceA pushes
    // an edit, then deviceB (unaware of it) makes its own independent edit
    // before syncing again - the textbook "changed on both sides" case.
    private suspend fun setUpConflict(): Triple<BackupTestDevice, BackupTestDevice, String> {
        val deviceA = newDevice()
        deviceA.manager.generateKeyAndLinkAccount(deviceA.host, code(), DEFAULT_VAULT_ALIAS).getOrThrow()
        val ref = deviceA.createSecret("Wi-Fi", "original")
        deviceA.manager.syncNow(deviceA.host, deviceA.cipherManager, SyncTrigger.USER_REQUESTED)

        val deviceB = newDevice()
        deviceB.manager.saveBackupKey(code()).getOrThrow()
        deviceB.manager.linkAccount(deviceB.host, DEFAULT_VAULT_ALIAS).getOrThrow()
        deviceB.manager.syncNow(deviceB.host, deviceB.cipherManager, SyncTrigger.USER_REQUESTED)

        deviceA.editSecret(ref.id, "Wi-Fi", "edited-on-A")
        deviceA.manager.syncNow(deviceA.host, deviceA.cipherManager, SyncTrigger.USER_REQUESTED)

        deviceB.editSecret(ref.id, "Wi-Fi", "edited-on-B")
        val conflictReport = deviceB.manager.syncNow(deviceB.host, deviceB.cipherManager, SyncTrigger.USER_REQUESTED)
        assertEquals(1, conflictReport.conflicts)

        return Triple(deviceA, deviceB, ref.id)
    }

    @Test
    fun resolveIssue_acceptRemote_overwritesLocalWithTheCloudVersion() = runBlocking {
        val (_, deviceB, secretId) = setUpConflict()

        val result = deviceB.manager.resolveIssue(
            secretId, ConflictResolution.ACCEPT_REMOTE, deviceB.host, deviceB.cipherManager
        )

        assertTrue(result.isSuccess)
        assertEquals("edited-on-A", deviceB.readSecretBody(secretId))
    }

    @Test
    fun resolveIssue_acceptLocal_sticksAndPropagatesToTheOtherDeviceInsteadOfReConflicting() = runBlocking {
        val (deviceA, deviceB, secretId) = setUpConflict()

        val result = deviceB.manager.resolveIssue(
            secretId, ConflictResolution.ACCEPT_LOCAL, deviceB.host, deviceB.cipherManager
        )
        assertTrue(result.isSuccess)
        assertEquals("edited-on-B", deviceB.readSecretBody(secretId))

        // Regression check for the bug where ACCEPT_LOCAL never actually
        // stuck: re-syncing the same device must not immediately re-detect
        // this as a brand new conflict.
        val reSyncReport = deviceB.manager.syncNow(deviceB.host, deviceB.cipherManager, SyncTrigger.USER_REQUESTED)
        assertEquals(0, reSyncReport.conflicts)

        // And the override must have genuinely reached the cloud: the other
        // device pulls it cleanly too, with no conflict of its own.
        val pullReport = deviceA.manager.syncNow(deviceA.host, deviceA.cipherManager, SyncTrigger.USER_REQUESTED)
        assertEquals(0, pullReport.conflicts)
        assertEquals("edited-on-B", deviceA.readSecretBody(secretId))
    }

    @Test
    fun previewConflict_returnsDecryptedContentForBothSides() = runBlocking {
        val (_, deviceB, secretId) = setUpConflict()

        val preview = deviceB.manager.previewConflict(secretId, deviceB.cipherManager).getOrThrow()

        assertEquals("edited-on-B", String(preview.localBody))
        assertEquals("edited-on-A", String(preview.remoteBody))
    }

    @Test
    fun separateAliasesOnTheSameAccount_neverSeeEachOthersSecrets() = runBlocking {
        val work = newDevice()
        work.manager.generateKeyAndLinkAccount(work.host, code("WORK-WORK-WORK-WORK"), "work").getOrThrow()
        work.createSecret("Office Wi-Fi", "work-secret")
        work.manager.syncNow(work.host, work.cipherManager, SyncTrigger.USER_REQUESTED)

        val personal = newDevice()
        personal.manager.generateKeyAndLinkAccount(personal.host, code("HOME-HOME-HOME-HOME"), "personal").getOrThrow()
        val report = personal.manager.syncNow(personal.host, personal.cipherManager, SyncTrigger.USER_REQUESTED)

        assertEquals(0, report.pulled)
        assertEquals(0, report.conflicts)
    }

    @Test
    fun resolveIssue_acceptLocalOnOrphanedUnreadableRemote_discardsItWithoutCrashing() = runBlocking {
        val device = newDevice()
        device.manager.generateKeyAndLinkAccount(device.host, code(), DEFAULT_VAULT_ALIAS).getOrThrow()

        // A stale file from a forgotten/previous vault epoch: tagged as a
        // real secret for this alias, but its content can never be
        // decrypted (garbage, not even a valid envelope) and no local
        // secret with this id exists on this device.
        driveClient.createFile(
            "ignored", "orphan.bin",
            mapOf("secretId" to "orphan-1", "version" to "1", "deleted" to "false", "alias" to DEFAULT_VAULT_ALIAS),
            byteArrayOf(1, 2, 3)
        ).getOrThrow()

        val report = device.manager.syncNow(device.host, device.cipherManager, SyncTrigger.USER_REQUESTED)
        assertEquals(1, report.failed)
        val issue = device.manager.issues.first().single { it.secretId == "orphan-1" }
        assertEquals(SyncIssueKind.UNREADABLE_REMOTE, issue.kind)

        val result = device.manager.resolveIssue(
            "orphan-1", ConflictResolution.ACCEPT_LOCAL, device.host, device.cipherManager
        )

        assertTrue(result.isSuccess)
        assertTrue(device.manager.issues.first().none { it.secretId == "orphan-1" })
        val remoteFiles = driveClient.listAppDataFiles("ignored").getOrThrow()
        assertTrue(remoteFiles.none { it.appProperties["secretId"] == "orphan-1" })
    }

    @Test
    fun disableBackup_wipesStateAndCancelsBackgroundSync() = runBlocking {
        val device = newDevice()
        device.manager.generateKeyAndLinkAccount(device.host, code(), DEFAULT_VAULT_ALIAS).getOrThrow()
        device.createSecret("Wi-Fi", "hunter2")
        device.manager.syncNow(device.host, device.cipherManager, SyncTrigger.USER_REQUESTED)

        val result = device.manager.disableBackup()

        assertTrue(result.isSuccess)
        assertEquals(BackupState.NotConfigured, device.manager.backupState.value)
        assertEquals(1, device.syncScheduler.cancelCalls)
    }
}
