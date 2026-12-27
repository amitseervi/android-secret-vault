package com.rignis.backup.api

import com.rignis.auth.domain.CipherManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

// Alias used by every caller that doesn't yet offer an alias picker (today's
// Settings-driven backup UI) - keeps one Google account = one vault the
// de facto behavior until onboarding's alias picker is built.
const val DEFAULT_VAULT_ALIAS = "default"

interface BackupManager {
    val backupState: StateFlow<BackupState>
    val syncStatus: StateFlow<SyncStatus>
    val issues: Flow<List<SyncIssue>>
    val notBackedUpCount: Flow<Int>

    // Loads persisted backup settings into backupState/syncStatus - cheap to
    // call repeatedly (a no-op after the first successful restore this
    // process). The UI calls this at screen entry so it never shows the
    // pre-restore default before the real state is known.
    suspend fun refreshState()

    // Step 1: stores the backup key on this device, under its own dedicated
    // non-biometric Keystore key (see KeystoreBackupCodeCipher in
    // backup:core) - never the per-secret CipherManager - before any Google
    // account exists. Only allowed while no account is linked.
    suspend fun saveBackupKey(code: CharArray): Result<Unit>

    // Generates a fresh XXXX-XXXX-XXXX-XXXX backup key. Pure/non-suspend -
    // the caller is responsible for showing it to the user before it's used,
    // since this is the user's only copy until they transcribe it themselves.
    fun generateBackupCode(): String

    // Step 2: signs in to Google and checks the stored backup key against the
    // named vault's meta file on Drive - a missing file is created from the
    // key, an existing one must verify. On any failure nothing is linked and
    // the stored key is kept. Never deletes anything on Drive.
    suspend fun linkAccount(host: BackupAuthHost, alias: String = DEFAULT_VAULT_ALIAS): Result<String>

    // Generate-and-connect: stores [code] and links the account, but only if
    // the named alias has no vault meta file yet (fails with
    // VaultAlreadyExistsException otherwise - an existing vault is never
    // replaced). On failure the key stored for this attempt is discarded.
    suspend fun generateKeyAndLinkAccount(
        host: BackupAuthHost, code: CharArray, alias: String = DEFAULT_VAULT_ALIAS
    ): Result<String>

    // Every named vault that already exists on the signed-in account, so an
    // onboarding restore flow can offer a picker before asking for a key.
    suspend fun listVaultAliases(host: BackupAuthHost): Result<List<String>>

    // Only reachable after the user explicitly confirms they've lost access
    // to the existing backup's key: permanently deletes every Drive file
    // belonging to [alias] (the vault meta file and every secret under it),
    // then mints a fresh vault from [code] in its place. Irreversible - the
    // old backup's ciphertext is gone the moment this succeeds.
    suspend fun deleteVaultAndLinkAccount(
        host: BackupAuthHost, code: CharArray, alias: String = DEFAULT_VAULT_ALIAS
    ): Result<String>

    // Same destructive delete as deleteVaultAndLinkAccount, but for a caller
    // that already has a key stored on-device (e.g. onboarding, which saves
    // one via saveBackupKey before ever reaching Drive) - reuses that stored
    // code instead of taking a new one, mirroring linkAccount vs
    // generateKeyAndLinkAccount's existing split.
    suspend fun deleteVaultAndLink(host: BackupAuthHost, alias: String = DEFAULT_VAULT_ALIAS): Result<String>

    // Manual fallback when the on-device stored code is missing, wrong, or
    // syncNow's automatic unlock failed for any other reason.
    suspend fun unlockWithCode(host: BackupAuthHost, code: CharArray): Result<Unit>

    fun lockBackupKey()

    // For a Settings "show my backup key" affordance - needed before setting
    // up a second device since Keystore storage never travels on its own.
    suspend fun revealStoredCode(): Result<CharArray>

    suspend fun changeBackupKey(host: BackupAuthHost, oldCode: CharArray, newCode: CharArray): Result<Unit>

    // Local-only: forgets the linked account and the stored key. Nothing on
    // Drive is ever deleted (including the vault meta file).
    suspend fun disableBackup(): Result<Unit>

    // Auto-unlocks from the on-device stored code (one biometric prompt) if
    // the key isn't already held in memory, before running the sync pass.
    suspend fun syncNow(host: BackupAuthHost, cipherManager: CipherManager, trigger: SyncTrigger): SyncReport
    suspend fun resolveIssue(
        secretId: String, resolution: ConflictResolution, host: BackupAuthHost, cipherManager: CipherManager
    ): Result<Unit>

    // Decrypts both sides of a CONFLICT issue for display - triggers the
    // normal biometric/PIN prompt via cipherManager, same as opening any
    // other secret. Only meaningful while the conflict is still parked.
    suspend fun previewConflict(secretId: String, cipherManager: CipherManager): Result<ConflictPreview>

    suspend fun retryAllFailed(host: BackupAuthHost, cipherManager: CipherManager): SyncReport
}
