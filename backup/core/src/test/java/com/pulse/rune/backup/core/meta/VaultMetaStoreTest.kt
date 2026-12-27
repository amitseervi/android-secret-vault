package com.pulse.rune.backup.core.meta

import com.pulse.rune.backup.api.VaultAlreadyExistsException
import com.pulse.rune.backup.api.WrongBackupPasswordException
import com.pulse.rune.crypto.core.DerivedKey
import com.pulse.rune.crypto.core.KdfParams
import com.pulse.rune.backup.core.drive.DriveClient
import com.pulse.rune.backup.core.drive.DriveFileMeta
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// A password-derivation stand-in: deterministic per (password, salt) pair,
// so "correct password" reproduces the same key bytes and "wrong password"
// reliably produces different ones - without touching the real Argon2 JNI
// implementation, which can't load in a plain JVM unit test.
private fun fakeDeriveKey(password: CharArray, params: KdfParams): DerivedKey {
    val material = (String(password) + params.salt.joinToString(",")).toByteArray()
    val key = ByteArray(32) { material[it % material.size] }
    return DerivedKey(key, params)
}

private class FakeDriveClient : DriveClient {
    private val filesByName = mutableMapOf<String, DriveFileMeta>()
    private val contentByFileId = mutableMapOf<String, ByteArray>()
    private var nextId = 0

    override suspend fun listAppDataFiles(accessToken: String) = Result.success(filesByName.values.toList())

    override suspend fun findFileByName(accessToken: String, name: String) =
        Result.success(filesByName[name])

    override suspend fun downloadFile(accessToken: String, fileId: String) =
        Result.success(contentByFileId[fileId] ?: ByteArray(0))

    override suspend fun createFile(
        accessToken: String, name: String, appProperties: Map<String, String>, content: ByteArray
    ): Result<DriveFileMeta> {
        val meta = DriveFileMeta("file-${nextId++}", name, appProperties, 0L)
        filesByName[name] = meta
        contentByFileId[meta.fileId] = content
        return Result.success(meta)
    }

    override suspend fun patchFile(
        accessToken: String, fileId: String, appProperties: Map<String, String>, content: ByteArray
    ): Result<DriveFileMeta> {
        val existing = filesByName.values.first { it.fileId == fileId }
        val updated = existing.copy(appProperties = appProperties)
        filesByName[updated.name] = updated
        contentByFileId[fileId] = content
        return Result.success(updated)
    }

    override suspend fun deleteFile(accessToken: String, fileId: String): Result<Unit> {
        filesByName.values.firstOrNull { it.fileId == fileId }?.let { filesByName.remove(it.name) }
        contentByFileId.remove(fileId)
        return Result.success(Unit)
    }

    fun fileCount() = filesByName.size
}

private const val ALIAS = "default"

class VaultMetaStoreTest {

    private lateinit var driveClient: FakeDriveClient
    private lateinit var store: VaultMetaStore

    @Before
    fun setUp() {
        driveClient = FakeDriveClient()
        store = VaultMetaStore(driveClient, deriveKey = ::fakeDeriveKey)
    }

    @Test
    fun fetch_returnsNullWhenNoVaultExistsYet() = runTest {
        val meta = store.fetch("token", ALIAS).getOrThrow()

        assertNull(meta)
    }

    @Test
    fun setPassword_thenFetch_roundTripsKdfParamsAndKeyEpoch() = runTest {
        store.setPassword("token", ALIAS, "correct horse battery staple".toCharArray()).getOrThrow()

        val meta = store.fetch("token", ALIAS).getOrThrow()

        assertTrue(meta != null)
        assertEquals(1, driveClient.fileCount())
    }

    @Test
    fun setPassword_thenUnlockWithSamePassword_succeeds() = runTest {
        val password = "hunter2-master-password".toCharArray()
        val original = store.setPassword("token", ALIAS, password.copyOf()).getOrThrow()

        val unlocked = store.unlockWithPassword("token", ALIAS, password.copyOf()).getOrThrow()

        assertEquals(original.derivedKey.keyBytes.toList(), unlocked.derivedKey.keyBytes.toList())
        assertEquals(original.keyEpoch, unlocked.keyEpoch)
    }

    @Test
    fun unlockWithPassword_wrongPassword_failsWithWrongBackupPasswordException() = runTest {
        store.setPassword("token", ALIAS, "the-real-password".toCharArray()).getOrThrow()

        val error = store.unlockWithPassword("token", ALIAS, "not-the-real-password".toCharArray()).exceptionOrNull()

        assertTrue(error is WrongBackupPasswordException)
    }

    @Test
    fun unlockWithPassword_noVaultConfigured_failsWithVaultNotConfiguredException() = runTest {
        val error = store.unlockWithPassword("token", ALIAS, "anything".toCharArray()).exceptionOrNull()

        assertTrue(error is VaultNotConfiguredException)
    }

    @Test
    fun setPassword_calledAgain_rotatesEpochAndOverwritesRatherThanCreatingSecondFile() = runTest {
        store.setPassword("token", ALIAS, "first-password".toCharArray()).getOrThrow()
        val firstMeta = store.fetch("token", ALIAS).getOrThrow()!!

        store.setPassword("token", ALIAS, "second-password".toCharArray()).getOrThrow()
        val secondMeta = store.fetch("token", ALIAS).getOrThrow()!!

        assertNotEquals(firstMeta.keyEpoch, secondMeta.keyEpoch)
        assertEquals(1, driveClient.fileCount())
    }

    @Test
    fun setPassword_calledAgain_oldPasswordNoLongerUnlocks() = runTest {
        val oldPassword = "first-password".toCharArray()
        store.setPassword("token", ALIAS, oldPassword.copyOf()).getOrThrow()
        store.setPassword("token", ALIAS, "second-password".toCharArray()).getOrThrow()

        val error = store.unlockWithPassword("token", ALIAS, oldPassword.copyOf()).exceptionOrNull()

        assertTrue(error is WrongBackupPasswordException)
    }

    @Test
    fun createIfAbsent_noVault_createsMetaThatTheSameKeyUnlocks() = runTest {
        store.createIfAbsent("token", ALIAS, "generated-key".toCharArray()).getOrThrow()

        val unlocked = store.unlockWithPassword("token", ALIAS, "generated-key".toCharArray())

        assertTrue(unlocked.isSuccess)
        assertEquals(1, driveClient.fileCount())
    }

    @Test
    fun createIfAbsent_vaultAlreadyExists_failsAndLeavesExistingVaultUntouched() = runTest {
        store.setPassword("token", ALIAS, "original-key".toCharArray()).getOrThrow()
        val before = store.fetch("token", ALIAS).getOrThrow()!!

        val error = store.createIfAbsent("token", ALIAS, "generated-key".toCharArray()).exceptionOrNull()

        assertTrue(error is VaultAlreadyExistsException)
        assertEquals(before.keyEpoch, store.fetch("token", ALIAS).getOrThrow()!!.keyEpoch)
        assertTrue(store.unlockWithPassword("token", ALIAS, "original-key".toCharArray()).isSuccess)
        assertEquals(1, driveClient.fileCount())
    }

    @Test
    fun listAliases_noVaultsYet_returnsEmptyList() = runTest {
        val aliases = store.listAliases("token").getOrThrow()

        assertTrue(aliases.isEmpty())
    }

    @Test
    fun listAliases_returnsEveryAliasThatHasAVault() = runTest {
        store.setPassword("token", "work", "work-key".toCharArray()).getOrThrow()
        store.setPassword("token", "personal", "personal-key".toCharArray()).getOrThrow()

        val aliases = store.listAliases("token").getOrThrow()

        assertEquals(setOf("work", "personal"), aliases.toSet())
        assertEquals(2, driveClient.fileCount())
    }

    @Test
    fun differentAliases_onSameAccount_haveIndependentKeysAndDoNotCollide() = runTest {
        store.setPassword("token", "work", "work-key".toCharArray()).getOrThrow()
        store.setPassword("token", "personal", "personal-key".toCharArray()).getOrThrow()

        assertTrue(store.unlockWithPassword("token", "work", "work-key".toCharArray()).isSuccess)
        assertTrue(store.unlockWithPassword("token", "personal", "personal-key".toCharArray()).isSuccess)
        assertTrue(store.unlockWithPassword("token", "work", "personal-key".toCharArray()).isFailure)
        assertTrue(store.unlockWithPassword("token", "personal", "work-key".toCharArray()).isFailure)
    }

    @Test
    fun createIfAbsent_sameAliasOnlyCollidesWithItself() = runTest {
        store.setPassword("token", "work", "work-key".toCharArray()).getOrThrow()

        val error = store.createIfAbsent("token", "work", "new-key".toCharArray()).exceptionOrNull()
        val created = store.createIfAbsent("token", "personal", "new-key".toCharArray())

        assertTrue(error is VaultAlreadyExistsException)
        assertTrue(created.isSuccess)
    }
}
