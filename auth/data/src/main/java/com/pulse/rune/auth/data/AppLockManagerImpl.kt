package com.pulse.rune.auth.data

import com.pulse.rune.auth.domain.AppLockManager
import com.pulse.rune.auth.domain.LockAlreadyConfiguredException
import com.pulse.rune.auth.domain.LockMethod
import com.pulse.rune.auth.domain.LockNotConfiguredException
import com.pulse.rune.auth.domain.WrongPinException
import com.pulse.rune.crypto.core.AesGcmCipher
import com.pulse.rune.crypto.core.Argon2KeyDeriver
import com.pulse.rune.crypto.core.DerivedKey
import com.pulse.rune.crypto.core.KdfParams
import com.pulse.rune.crypto.core.newRandomSalt
import com.pulse.rune.store.api.AppLockSettingsStore
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.security.SecureRandom

private const val DEK_LENGTH_BYTES = 32
private const val DEK_WRAP_CONTEXT_ID = "__app_lock_dek__"
private const val DEK_WRAP_CONTEXT_VERSION = 1L

private data class PinMeta(val kdfParams: KdfParams, val wrappedDekIv: ByteArray, val wrappedDekCipherText: ByteArray)

// Biometric mode defers entirely to CipherManagerImpl's existing
// Keystore+BiometricPrompt key (unchanged - this class never touches it).
// PIN/pattern mode wraps a random data-encryption-key (DEK) with an
// Argon2id-derived key from the PIN; successfully unwrapping the DEK *is*
// the PIN check (a wrong PIN fails the AES-GCM tag, same AEADBadTagException
// pattern VaultMetaStore's verifier uses) - no separate verifier needed
// since the real payload (the DEK) is already sitting right here locally.
class AppLockManagerImpl(
    private val appLockSettingsStore: AppLockSettingsStore,
    private val dekHolder: DekHolder,
    private val deriveKey: (pin: CharArray, params: KdfParams) -> DerivedKey =
        { pin, params -> Argon2KeyDeriver().derive(pin, params) }
) : AppLockManager {

    override val isSessionUnlocked: StateFlow<Boolean> get() = dekHolder.available

    override suspend fun isLockConfigured(): Boolean = appLockSettingsStore.lockMethod() != null

    override suspend fun currentLockMethod(): LockMethod? =
        appLockSettingsStore.lockMethod()?.let { runCatching { LockMethod.valueOf(it) }.getOrNull() }

    override suspend fun setupBiometricLock(): Result<Unit> = runCatching {
        if (isLockConfigured()) throw LockAlreadyConfiguredException()
        appLockSettingsStore.saveLockMethod(LockMethod.BIOMETRIC.name)
    }

    override suspend fun setupPinLock(pin: CharArray, method: LockMethod): Result<Unit> = runCatching {
        if (isLockConfigured()) throw LockAlreadyConfiguredException()
        val params = KdfParams(salt = newRandomSalt())
        val derived = deriveKey(pin, params)
        val dek = ByteArray(DEK_LENGTH_BYTES).also { SecureRandom().nextBytes(it) }
        val wrapCipher = AesGcmCipher(AesGcmCipher.keyFrom(derived.keyBytes))
        val wrapped = wrapCipher.seal(DEK_WRAP_CONTEXT_ID, DEK_WRAP_CONTEXT_VERSION, dek)

        appLockSettingsStore.savePinMetaJson(serialize(PinMeta(derived.paramsUsed, wrapped.iv, wrapped.cipherText)))
        appLockSettingsStore.saveLockMethod(method.name)
        dekHolder.unlock(dek)
    }

    override suspend fun unlockWithPin(pin: CharArray): Result<Unit> = runCatching {
        val json = appLockSettingsStore.pinMetaJson() ?: throw LockNotConfiguredException()
        val meta = parse(json)
        val derived = deriveKey(pin, meta.kdfParams)
        val cipher = AesGcmCipher(AesGcmCipher.keyFrom(derived.keyBytes))
        val dek = try {
            cipher.open(DEK_WRAP_CONTEXT_ID, DEK_WRAP_CONTEXT_VERSION, meta.wrappedDekIv, meta.wrappedDekCipherText)
        } catch (e: Exception) {
            throw WrongPinException()
        }
        dekHolder.unlock(dek)
    }

    override fun lockSession() = dekHolder.lock()

    private fun serialize(meta: PinMeta): String = JSONObject().apply {
        put("salt", meta.kdfParams.salt.toHex())
        put("tCostIterations", meta.kdfParams.tCostIterations)
        put("mCostKib", meta.kdfParams.mCostKib)
        put("parallelism", meta.kdfParams.parallelism)
        put("keyLengthBytes", meta.kdfParams.keyLengthBytes)
        put("wrappedDekIv", meta.wrappedDekIv.toHex())
        put("wrappedDekCipherText", meta.wrappedDekCipherText.toHex())
    }.toString()

    private fun parse(json: String): PinMeta {
        val obj = JSONObject(json)
        val params = KdfParams(
            salt = obj.getString("salt").fromHex(),
            tCostIterations = obj.getInt("tCostIterations"),
            mCostKib = obj.getInt("mCostKib"),
            parallelism = obj.getInt("parallelism"),
            keyLengthBytes = obj.getInt("keyLengthBytes")
        )
        return PinMeta(
            kdfParams = params,
            wrappedDekIv = obj.getString("wrappedDekIv").fromHex(),
            wrappedDekCipherText = obj.getString("wrappedDekCipherText").fromHex()
        )
    }

    // Plain hex, not Base64 - see the identical note in VaultMetaStore/
    // SyncDataStoreImpl: java.util.Base64 needs API 26 (minSdk here is 24)
    // and android.util.Base64 is a framework stub in plain JVM unit tests.
    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    private fun String.fromHex(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
