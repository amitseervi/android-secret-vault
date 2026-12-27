package com.pulse.rune.backup.core.code

import com.pulse.rune.auth.domain.EncryptedData
import com.pulse.rune.backup.core.testing.FakeSyncDataStore
import com.pulse.rune.store.api.BackupSettings
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// A reversible stand-in for the real Keystore cipher: XORs with a fixed
// pad, so encrypt/decrypt genuinely round-trip without touching Android's
// Keystore (which can't run in a plain JVM unit test). canFail lets a test
// simulate the dedicated backup-code key becoming unreadable.
private class FakeBackupCodeCipher {
    var canFail = false
    private val pad = byteArrayOf(0x5A)

    fun encrypt(data: ByteArray): EncryptedData =
        EncryptedData(data.map { (it.toInt() xor pad[0].toInt()).toByte() }.toByteArray(), byteArrayOf(1))

    fun decrypt(body: ByteArray, @Suppress("UNUSED_PARAMETER") iv: ByteArray): ByteArray {
        if (canFail) throw IllegalStateException("backup code key unreadable")
        return body.map { (it.toInt() xor pad[0].toInt()).toByte() }.toByteArray()
    }
}

class BackupCodeStoreTest {

    private lateinit var syncDataStore: FakeSyncDataStore
    private lateinit var cipher: FakeBackupCodeCipher
    private lateinit var codeStore: BackupCodeStore

    @Before
    fun setUp() {
        syncDataStore = FakeSyncDataStore()
        cipher = FakeBackupCodeCipher()
        codeStore = BackupCodeStore(syncDataStore, encrypt = cipher::encrypt, decrypt = cipher::decrypt)
        syncDataStore.backupSettingsValue = BackupSettings("user@example.com", null, null, null)
    }

    @Test
    fun retrieve_noStoredCode_failsWithNoStoredBackupCodeException() = runTest {
        val error = codeStore.retrieve().exceptionOrNull()

        assertTrue(error is NoStoredBackupCodeException)
    }

    @Test
    fun storeThenRetrieve_roundTripsTheExactCode() = runTest {
        val code = "ABCD-EFGH-JKMN-PQRS".toCharArray()

        codeStore.store(code)
        val retrieved = codeStore.retrieve().getOrThrow()

        assertEquals(String(code), String(retrieved))
    }

    @Test
    fun retrieve_whenCipherFails_propagatesFailure() = runTest {
        codeStore.store("ABCD-EFGH-JKMN-PQRS".toCharArray())
        cipher.canFail = true

        val error = codeStore.retrieve().exceptionOrNull()

        assertTrue(error is IllegalStateException)
    }

    @Test
    fun clear_removesStoredCodeButKeepsRestOfSettings() = runTest {
        codeStore.store("ABCD-EFGH-JKMN-PQRS".toCharArray())

        codeStore.clear()

        assertNull(syncDataStore.backupSettingsValue?.storedCode)
        assertEquals("user@example.com", syncDataStore.backupSettingsValue?.accountEmail)
    }

    @Test
    fun store_calledTwice_overwritesRatherThanKeepingBoth() = runTest {
        codeStore.store("AAAA-AAAA-AAAA-AAAA".toCharArray())
        codeStore.store("BBBB-BBBB-BBBB-BBBB".toCharArray())

        val retrieved = codeStore.retrieve().getOrThrow()

        assertEquals("BBBB-BBBB-BBBB-BBBB", String(retrieved))
    }

    @Test
    fun store_beforeAnyAccountIsLinked_keepsKeyWithoutAnAccount() = runTest {
        syncDataStore.backupSettingsValue = null

        codeStore.store("ABCD-EFGH-JKMN-PQRS".toCharArray())

        assertNull(syncDataStore.backupSettingsValue?.accountEmail)
        assertEquals("ABCD-EFGH-JKMN-PQRS", String(codeStore.retrieve().getOrThrow()))
    }
}
