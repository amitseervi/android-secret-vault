package com.pulse.rune.backup.core.meta

import com.pulse.rune.backup.api.VaultAlreadyExistsException
import com.pulse.rune.backup.api.WrongBackupPasswordException
import com.pulse.rune.backup.core.drive.DriveClient
import com.pulse.rune.crypto.core.AesGcmCipher
import com.pulse.rune.crypto.core.Argon2KeyDeriver
import com.pulse.rune.crypto.core.DerivedKey
import com.pulse.rune.crypto.core.KdfParams
import com.pulse.rune.crypto.core.newRandomSalt
import org.json.JSONObject
import java.util.UUID

class VaultNotConfiguredException : Exception("No backup vault exists on Drive yet")

// keyEpoch travels with the derived key (not just inside VaultMeta) so a
// caller never needs a second Drive round-trip just to learn which
// "generation" of the password it now holds.
data class UnlockedVault(val derivedKey: DerivedKey, val keyEpoch: String)

// Manages the single _vault_meta.json file every vault has in appDataFolder:
// the Argon2 salt/cost params (public, not secret) plus a password verifier
// ciphertext, so a password can be validated - or a change-elsewhere
// detected via keyEpoch - before touching any actual secret's ciphertext.
class VaultMetaStore(
    private val driveClient: DriveClient,
    private val deriveKey: (password: CharArray, params: KdfParams) -> DerivedKey =
        { password, params -> Argon2KeyDeriver().derive(password, params) }
) {
    suspend fun fetch(accessToken: String, alias: String): Result<VaultMeta?> = runCatching {
        val file = driveClient.findFileByName(accessToken, fileName(alias)).getOrThrow() ?: return@runCatching null
        val bytes = driveClient.downloadFile(accessToken, file.fileId).getOrThrow()
        parse(bytes)
    }

    // Every vault_meta file on the account, regardless of alias - used to
    // offer a picker before any one alias's key is known. appProperties is
    // the authoritative tag (Drive's query API only supports exact name
    // equality, not a prefix search over fileName(alias)'s pattern).
    suspend fun listAliases(accessToken: String): Result<List<String>> = runCatching {
        driveClient.listAppDataFiles(accessToken).getOrThrow()
            .filter { it.appProperties[KIND_PROPERTY] == KIND_VAULT_META }
            .mapNotNull { it.appProperties[ALIAS_PROPERTY] }
    }

    // Used both to enable backup for the first time and to change the
    // password later - both cases mint a fresh salt and a fresh keyEpoch,
    // then overwrite whatever vault meta (if any) already exists on Drive.
    suspend fun setPassword(accessToken: String, alias: String, password: CharArray): Result<UnlockedVault> = runCatching {
        val params = KdfParams(salt = newRandomSalt())
        val derived = deriveKey(password, params)
        val cipher = AesGcmCipher(AesGcmCipher.keyFrom(derived.keyBytes))
        val sealed = cipher.seal(VERIFIER_SECRET_ID, VERIFIER_VERSION, VERIFIER_PLAINTEXT)
        val epoch = UUID.randomUUID().toString()
        val meta = VaultMeta(
            kdfParams = derived.paramsUsed, keyEpoch = epoch, verifierIv = sealed.iv, verifierCipherText = sealed.cipherText
        )

        upload(accessToken, alias, meta)
        UnlockedVault(derived, epoch)
    }

    // Create-only variant of setPassword: never replaces a meta file that is
    // already on Drive, so a freshly generated key can only ever claim an
    // alias that has no vault yet.
    suspend fun createIfAbsent(accessToken: String, alias: String, password: CharArray): Result<UnlockedVault> =
        runCatching {
            if (fetch(accessToken, alias).getOrThrow() != null) throw VaultAlreadyExistsException()
            setPassword(accessToken, alias, password).getOrThrow()
        }

    // Deletes every Drive appDataFolder file tagged with [alias] - the vault
    // meta plus every secret/tombstone file a sync ever wrote under it (see
    // SyncEngine's own "alias" appProperty) - so a forgotten key's vault can
    // be fully replaced rather than leaving ciphertext no key will ever
    // unlock again. Irreversible; callers must confirm with the user first.
    suspend fun deleteVault(accessToken: String, alias: String): Result<Unit> = runCatching {
        driveClient.listAppDataFiles(accessToken).getOrThrow()
            .filter { (it.appProperties[ALIAS_PROPERTY] ?: DEFAULT_ALIAS) == alias }
            .forEach { driveClient.deleteFile(accessToken, it.fileId).getOrThrow() }
    }

    suspend fun unlockWithPassword(accessToken: String, alias: String, password: CharArray): Result<UnlockedVault> =
        runCatching {
            val meta = fetch(accessToken, alias).getOrThrow() ?: throw VaultNotConfiguredException()
            val derived = deriveKey(password, meta.kdfParams)
            val cipher = AesGcmCipher(AesGcmCipher.keyFrom(derived.keyBytes))
            try {
                cipher.open(VERIFIER_SECRET_ID, VERIFIER_VERSION, meta.verifierIv, meta.verifierCipherText)
            } catch (e: Exception) {
                throw WrongBackupPasswordException()
            }
            UnlockedVault(derived, meta.keyEpoch)
        }

    private suspend fun upload(accessToken: String, alias: String, meta: VaultMeta) {
        val bytes = serialize(meta)
        val name = fileName(alias)
        val properties = mapOf(KIND_PROPERTY to KIND_VAULT_META, ALIAS_PROPERTY to alias)
        val existing = driveClient.findFileByName(accessToken, name).getOrThrow()
        if (existing == null) {
            driveClient.createFile(accessToken, name, properties, bytes).getOrThrow()
        } else {
            driveClient.patchFile(accessToken, existing.fileId, properties, bytes).getOrThrow()
        }
    }

    private fun fileName(alias: String): String = "_vault_meta_$alias.json"

    private fun serialize(meta: VaultMeta): ByteArray {
        val json = JSONObject().apply {
            put("salt", meta.kdfParams.salt.toHex())
            put("tCostIterations", meta.kdfParams.tCostIterations)
            put("mCostKib", meta.kdfParams.mCostKib)
            put("parallelism", meta.kdfParams.parallelism)
            put("keyLengthBytes", meta.kdfParams.keyLengthBytes)
            put("keyEpoch", meta.keyEpoch)
            put("verifierIv", meta.verifierIv.toHex())
            put("verifierCipherText", meta.verifierCipherText.toHex())
        }
        return json.toString().toByteArray()
    }

    private fun parse(bytes: ByteArray): VaultMeta {
        val json = JSONObject(String(bytes))
        val params = KdfParams(
            salt = json.getString("salt").fromHex(),
            tCostIterations = json.getInt("tCostIterations"),
            mCostKib = json.getInt("mCostKib"),
            parallelism = json.getInt("parallelism"),
            keyLengthBytes = json.getInt("keyLengthBytes")
        )
        return VaultMeta(
            kdfParams = params,
            keyEpoch = json.getString("keyEpoch"),
            verifierIv = json.getString("verifierIv").fromHex(),
            verifierCipherText = json.getString("verifierCipherText").fromHex()
        )
    }

    // Plain hex, not Base64: java.util.Base64 needs API 26 (minSdk here is
    // 24) and android.util.Base64 is a framework stub in plain JVM unit
    // tests - hex sidesteps both for these small blobs.
    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    private fun String.fromHex(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    companion object {
        const val DEFAULT_ALIAS = "default"
        private const val KIND_PROPERTY = "kind"
        private const val KIND_VAULT_META = "vault_meta"
        private const val ALIAS_PROPERTY = "alias"
        private const val VERIFIER_SECRET_ID = "__vault_meta_verifier__"
        private const val VERIFIER_VERSION = 1L
        private val VERIFIER_PLAINTEXT = "rignis-backup-vault-v1".toByteArray()
    }
}
