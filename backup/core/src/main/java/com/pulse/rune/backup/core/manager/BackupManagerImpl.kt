package com.pulse.rune.backup.core.manager

import com.pulse.rune.auth.domain.CipherManager
import com.pulse.rune.backup.api.BackgroundSyncScheduler
import com.pulse.rune.backup.api.BackupAuthHost
import com.pulse.rune.backup.api.BackupManager
import com.pulse.rune.backup.api.BackupState
import com.pulse.rune.backup.api.BackupStager
import com.pulse.rune.backup.api.ConflictPreview
import com.pulse.rune.backup.api.ConflictResolution
import com.pulse.rune.backup.api.DEFAULT_VAULT_ALIAS
import com.pulse.rune.backup.api.SyncIssue
import com.pulse.rune.backup.api.SyncIssueKind
import com.pulse.rune.backup.api.SyncReport
import com.pulse.rune.backup.api.SyncStatus
import com.pulse.rune.backup.api.SyncTrigger
import com.pulse.rune.backup.api.VaultAlreadyExistsException
import com.pulse.rune.backup.api.WrongBackupPasswordException
import com.pulse.rune.backup.core.auth.GoogleAccountAuthenticator
import com.pulse.rune.backup.core.auth.GoogleAuthException
import com.pulse.rune.backup.core.code.BackupCodeStore
import com.pulse.rune.backup.core.crypto.BackupCodeGenerator
import com.pulse.rune.backup.core.crypto.BackupKeyHolder
import com.pulse.rune.backup.core.drive.DriveException
import com.pulse.rune.backup.core.meta.VaultMetaStore
import com.pulse.rune.backup.core.sync.SyncEngine
import com.pulse.rune.store.api.BackupSettings
import com.pulse.rune.store.api.DataStore
import com.pulse.rune.store.api.EncryptedDataEntry
import com.pulse.rune.store.api.SecretSyncRef
import com.pulse.rune.store.api.StagedBackupBlob
import com.pulse.rune.store.api.SyncDataStore
import com.pulse.rune.store.api.SyncFailureKind
import com.pulse.rune.store.api.SyncItemRecord
import com.pulse.rune.store.api.SyncItemStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

class BackupManagerImpl(
    private val authenticator: GoogleAccountAuthenticator,
    private val vaultMetaStore: VaultMetaStore,
    private val keyHolder: BackupKeyHolder,
    private val backupStager: BackupStager,
    private val syncEngine: SyncEngine,
    private val syncDataStore: SyncDataStore,
    private val dataStore: DataStore,
    private val codeStore: BackupCodeStore,
    private val syncScheduler: BackgroundSyncScheduler
) : BackupManager {

    // Guards every method below - an app-open sync and a manual "Back up
    // now" (or a conflict resolution mid-sync) must never interleave.
    private val mutex = Mutex()

    private val _backupState = MutableStateFlow<BackupState>(BackupState.NotConfigured)
    override val backupState: StateFlow<BackupState> get() = _backupState

    private val _syncStatus = MutableStateFlow<SyncStatus>(SyncStatus.Disabled)
    override val syncStatus: StateFlow<SyncStatus> get() = _syncStatus

    override val issues: Flow<List<SyncIssue>> get() = syncDataStore.observeIssues().map { list -> list.map { it.toIssue() } }
    override val notBackedUpCount: Flow<Int> get() = syncDataStore.observeNotBackedUpCount()

    // The Drive access token, kept only for this process's lifetime - same
    // "no persisted key material" rule the backup key itself follows.
    @Volatile
    private var cachedAccessToken: String? = null

    private var restored = false

    private suspend fun ensureStateRestored() {
        if (restored) return
        val settings = syncDataStore.backupSettings()
        val email = settings?.accountEmail
        _backupState.value = when {
            settings == null -> BackupState.NotConfigured
            email == null -> BackupState.NeedsAccount
            keyHolder.available.value -> BackupState.Ready(email, settings.lastSyncAt ?: 0L)
            else -> BackupState.NeedsCode(email)
        }
        _syncStatus.value = if (email == null) SyncStatus.Disabled else SyncStatus.Idle(settings.lastSyncAt ?: 0L)
        restored = true
        Timber.d("BackupManagerImpl: state restored, backupState=%s", _backupState.value::class.simpleName)
    }

    override suspend fun refreshState() = mutex.withLock { ensureStateRestored() }

    override fun generateBackupCode(): String = BackupCodeGenerator.generate()

    override suspend fun saveBackupKey(code: CharArray): Result<Unit> = mutex.withLock {
        ensureStateRestored()
        if (syncDataStore.backupSettings()?.accountEmail != null) {
            return@withLock Result.failure(IllegalStateException("An account is already linked"))
        }
        val normalized = code.normalizedCode()
        runCatching { codeStore.store(normalized) }.onSuccess {
            _backupState.value = BackupState.NeedsAccount
            Timber.d("BackupManagerImpl: saveBackupKey succeeded")
        }.onFailure { Timber.e(it, "BackupManagerImpl: saveBackupKey failed") }
    }

    override suspend fun linkAccount(host: BackupAuthHost, alias: String): Result<String> = mutex.withLock {
        ensureStateRestored()
        Timber.d("BackupManagerImpl: linkAccount started")
        val code = codeStore.retrieve().getOrElse {
            Timber.e(it, "BackupManagerImpl: linkAccount could not read the stored backup key")
            return@withLock Result.failure(it)
        }
        try {
            connectLocked(host, code, alias, createOnly = false)
        } finally {
            code.fill(' ')
        }
    }

    override suspend fun generateKeyAndLinkAccount(
        host: BackupAuthHost, code: CharArray, alias: String
    ): Result<String> = mutex.withLock {
        ensureStateRestored()
        Timber.d("BackupManagerImpl: generateKeyAndLinkAccount started")
        if (syncDataStore.backupSettings()?.storedCode != null) {
            return@withLock Result.failure(IllegalStateException("A backup key is already stored"))
        }
        val normalized = code.normalizedCode()
        // The key is made durable on-device before anything is written to
        // Drive, so a vault is never created for a key that exists nowhere
        // on this device.
        runCatching { codeStore.store(normalized) }.onFailure {
            Timber.e(it, "BackupManagerImpl: generateKeyAndLinkAccount could not store the key")
            return@withLock Result.failure(it)
        }
        connectLocked(host, normalized, alias, createOnly = true).onFailure {
            codeStore.clear()
            _backupState.value = BackupState.NotConfigured
        }
    }

    override suspend fun deleteVaultAndLinkAccount(
        host: BackupAuthHost, code: CharArray, alias: String
    ): Result<String> = mutex.withLock {
        ensureStateRestored()
        Timber.d("BackupManagerImpl: deleteVaultAndLinkAccount started")
        // Unlike generateKeyAndLinkAccount, a code already being stored here
        // is expected, not an error - the whole point of this method is to
        // forcibly overwrite whatever key (if any) was stored before, along
        // with the vault it belonged to.
        val normalized = code.normalizedCode()
        runCatching { codeStore.store(normalized) }.onFailure {
            Timber.e(it, "BackupManagerImpl: deleteVaultAndLinkAccount could not store the key")
            return@withLock Result.failure(it)
        }
        val token = authenticator.authorizeDriveAppData(host).getOrElse {
            Timber.e(it, "BackupManagerImpl: deleteVaultAndLinkAccount authorizeDriveAppData failed")
            codeStore.clear()
            return@withLock Result.failure(it)
        }
        cachedAccessToken = token
        vaultMetaStore.deleteVault(token, alias).getOrElse {
            Timber.e(it, "BackupManagerImpl: deleteVaultAndLinkAccount could not delete the existing vault")
            codeStore.clear()
            return@withLock Result.failure(it)
        }
        connectLocked(host, normalized, alias, createOnly = true).onFailure {
            codeStore.clear()
            _backupState.value = BackupState.NotConfigured
        }
    }

    override suspend fun listVaultAliases(host: BackupAuthHost): Result<List<String>> = mutex.withLock {
        Timber.d("BackupManagerImpl: listVaultAliases started")
        val token = authenticator.authorizeDriveAppData(host).getOrElse {
            Timber.e(it, "BackupManagerImpl: listVaultAliases authorizeDriveAppData failed")
            return@withLock Result.failure(it)
        }
        cachedAccessToken = token
        vaultMetaStore.listAliases(token).also { result ->
            result.onSuccess { Timber.d("BackupManagerImpl: listVaultAliases found %d alias(es)", it.size) }
                .onFailure { e -> Timber.e(e, "BackupManagerImpl: listVaultAliases failed") }
        }
    }

    // Signs in and verifies/creates the named alias's vault meta from
    // [code]. Persists the account only once that succeeds, so a rejected
    // account leaves the stored key (and any previous link state) untouched.
    // Never deletes anything on Drive. Callers hold the mutex.
    private suspend fun connectLocked(
        host: BackupAuthHost, code: CharArray, alias: String, createOnly: Boolean
    ): Result<String> {
        val identity = authenticator.signIn(host.context).getOrElse {
            Timber.e(it, "BackupManagerImpl: connect signIn failed")
            return Result.failure(it)
        }
        val token = authenticator.authorizeDriveAppData(host).getOrElse {
            Timber.e(it, "BackupManagerImpl: connect authorizeDriveAppData failed")
            return Result.failure(it)
        }
        val existingMeta = vaultMetaStore.fetch(token, alias).getOrElse {
            Timber.e(it, "BackupManagerImpl: connect fetch vault meta failed")
            return Result.failure(it)
        }
        Timber.d(
            "BackupManagerImpl: connect, mode=%s", when {
                existingMeta == null -> "mint"
                createOnly -> "reject_existing"
                else -> "validate"
            }
        )
        val unlocked = when {
            existingMeta == null -> vaultMetaStore.setPassword(token, alias, code)
            createOnly -> Result.failure(VaultAlreadyExistsException())
            else -> vaultMetaStore.unlockWithPassword(token, alias, code)
        }.getOrElse {
            Timber.e(it, "BackupManagerImpl: connect failed")
            return Result.failure(it)
        }

        cachedAccessToken = token
        keyHolder.unlock(unlocked.derivedKey.keyBytes, unlocked.keyEpoch)
        syncDataStore.clearStaleEpochBlobs(unlocked.keyEpoch)
        val previous = syncDataStore.backupSettings() ?: BackupSettings(null, null, null, null)
        val sameAccount = previous.accountEmail == identity.accountEmail
        syncDataStore.saveBackupSettings(
            previous.copy(
                accountEmail = identity.accountEmail,
                keyEpoch = unlocked.keyEpoch,
                lastSyncAt = if (sameAccount) previous.lastSyncAt else null,
                alias = alias
            )
        )
        _backupState.value = BackupState.Ready(identity.accountEmail, if (sameAccount) previous.lastSyncAt ?: 0L else 0L)
        _syncStatus.value = SyncStatus.Idle(if (sameAccount) previous.lastSyncAt ?: 0L else 0L)
        syncScheduler.schedule()
        Timber.d("BackupManagerImpl: connect succeeded, account=%s", identity.accountEmail)
        return Result.success(identity.accountEmail)
    }

    override suspend fun unlockWithCode(host: BackupAuthHost, code: CharArray): Result<Unit> = mutex.withLock {
        if (cachedAccessToken == null) {
            cachedAccessToken = authenticator.authorizeDriveAppData(host)
                .getOrElse { return@withLock Result.failure(it) }
        }
        unlockWithCodeLocked(code)
    }

    // Callers already holding the mutex (syncNow's auto-unlock) call this
    // directly instead of unlockWithCode, to avoid re-entrant deadlock.
    private suspend fun unlockWithCodeLocked(code: CharArray): Result<Unit> {
        ensureStateRestored()
        val settings = linkedSettings()
            ?: return Result.failure(IllegalStateException("No account linked"))
        val token = cachedAccessToken
            ?: return Result.failure(IllegalStateException("Reauthorize via sync or linkAccount first"))

        val normalized = code.normalizedCode()
        val unlocked = vaultMetaStore.unlockWithPassword(
            token, settings.alias ?: DEFAULT_VAULT_ALIAS, normalized
        ).getOrElse {
            Timber.e(it, "BackupManagerImpl: unlockWithCode failed")
            return Result.failure(it)
        }
        keyHolder.unlock(unlocked.derivedKey.keyBytes, unlocked.keyEpoch)
        syncDataStore.clearStaleEpochBlobs(unlocked.keyEpoch)
        codeStore.store(normalized)
        syncDataStore.saveBackupSettings(settings.copy(keyEpoch = unlocked.keyEpoch))
        _backupState.value = BackupState.Ready(settings.email, settings.lastSyncAt ?: 0L)
        Timber.d("BackupManagerImpl: unlockWithCode succeeded")
        return Result.success(Unit)
    }

    override fun lockBackupKey() {
        Timber.d("BackupManagerImpl: lockBackupKey")
        keyHolder.lock()
        (_backupState.value as? BackupState.Ready)?.let {
            _backupState.value = BackupState.NeedsCode(it.accountEmail)
        }
    }

    override suspend fun revealStoredCode(): Result<CharArray> = mutex.withLock {
        ensureStateRestored()
        codeStore.retrieve().also { result ->
            result.onSuccess { Timber.d("BackupManagerImpl: revealStoredCode succeeded") }
                .onFailure { e -> Timber.e(e, "BackupManagerImpl: revealStoredCode failed") }
        }
    }

    override suspend fun changeBackupKey(
        host: BackupAuthHost, oldCode: CharArray, newCode: CharArray
    ): Result<Unit> = mutex.withLock {
        ensureStateRestored()
        val settings = linkedSettings()
            ?: return@withLock Result.failure(IllegalStateException("No account linked"))
        val token = cachedAccessToken ?: authenticator.authorizeDriveAppData(host)
            .getOrElse { return@withLock Result.failure(it) }.also { cachedAccessToken = it }

        Timber.d("BackupManagerImpl: changeBackupKey started")
        val alias = settings.alias ?: DEFAULT_VAULT_ALIAS
        val normalizedOld = oldCode.normalizedCode()
        val normalizedNew = newCode.normalizedCode()
        vaultMetaStore.unlockWithPassword(token, alias, normalizedOld).getOrElse {
            Timber.e(it, "BackupManagerImpl: changeBackupKey old code did not validate")
            return@withLock Result.failure(it)
        }
        val unlocked = vaultMetaStore.setPassword(token, alias, normalizedNew).getOrElse {
            Timber.e(it, "BackupManagerImpl: changeBackupKey setPassword failed")
            return@withLock Result.failure(it)
        }

        keyHolder.unlock(unlocked.derivedKey.keyBytes, unlocked.keyEpoch)
        // Every existing Drive file is still under the old key - force a
        // full re-push (opportunistic, as each secret is reopened; never a
        // bulk decrypt) rather than leaving old backups permanently unreadable.
        syncDataStore.bumpAllVersionsForRekey()
        codeStore.store(normalizedNew)
        syncDataStore.saveBackupSettings(settings.copy(keyEpoch = unlocked.keyEpoch))
        _backupState.value = BackupState.Ready(settings.email, settings.lastSyncAt ?: 0L)
        Timber.d("BackupManagerImpl: changeBackupKey succeeded")
        Result.success(Unit)
    }

    override suspend fun disableBackup(): Result<Unit> = mutex.withLock {
        ensureStateRestored()
        Timber.d("BackupManagerImpl: disableBackup started")
        keyHolder.lock()
        syncDataStore.wipeAllSyncState()
        syncDataStore.clearBackupSettings()
        cachedAccessToken = null
        syncScheduler.cancel()
        _backupState.value = BackupState.NotConfigured
        _syncStatus.value = SyncStatus.Disabled
        Timber.d("BackupManagerImpl: disableBackup succeeded")
        Result.success(Unit)
    }

    override suspend fun syncNow(
        host: BackupAuthHost, cipherManager: CipherManager, trigger: SyncTrigger
    ): SyncReport = mutex.withLock {
        ensureStateRestored()
        Timber.d("BackupManagerImpl: syncNow started, trigger=%s", trigger.name)
        val settings = linkedSettings() ?: return@withLock emptyReport().also {
            Timber.d("BackupManagerImpl: syncNow skipped, no account linked")
        }
        _syncStatus.value = SyncStatus.InProgress

        val token = authenticator.authorizeDriveAppData(host).getOrElse {
            Timber.e(it, "BackupManagerImpl: syncNow authorizeDriveAppData failed")
            _syncStatus.value = SyncStatus.Failed(it.toSafeMessage())
            return@withLock emptyReport(failed = 1)
        }
        cachedAccessToken = token

        // A backup key changed on another device shows up as Drive's vault
        // epoch no longer matching the key we're currently holding.
        val remoteMeta = vaultMetaStore.fetch(token, settings.alias ?: DEFAULT_VAULT_ALIAS).getOrNull()
        if (remoteMeta != null && keyHolder.available.value && keyHolder.keyEpoch != remoteMeta.keyEpoch) {
            Timber.w("BackupManagerImpl: syncNow detected backup key changed elsewhere - locking")
            keyHolder.lock()
            _backupState.value = BackupState.PasswordChangedElsewhere(settings.email)
            _syncStatus.value = SyncStatus.Failed("password_changed_elsewhere")
            return@withLock emptyReport()
        }

        // Not held in memory yet this session - try the on-device stored
        // code first (one biometric prompt) before asking the user to type
        // anything. A mismatch here means the wrong code or the wrong
        // Google account, not a transient failure - never keep retrying.
        if (!keyHolder.available.value) {
            Timber.d("BackupManagerImpl: syncNow key not held - attempting auto-unlock from stored code")
            val autoUnlocked = codeStore.retrieve().fold(
                onSuccess = { code ->
                    val result = unlockWithCodeLocked(code)
                    code.fill(' ')
                    result.isSuccess
                },
                onFailure = { e ->
                    Timber.w(e, "BackupManagerImpl: syncNow auto-unlock could not retrieve stored code")
                    false
                }
            )
            if (!autoUnlocked) {
                Timber.w("BackupManagerImpl: syncNow auto-unlock failed - surfacing NeedsCode/CodeMismatch")
                _backupState.value = if (syncDataStore.backupSettings()?.storedCode != null) {
                    BackupState.CodeMismatch(settings.email)
                } else {
                    BackupState.NeedsCode(settings.email)
                }
                _syncStatus.value = SyncStatus.Idle(settings.lastSyncAt ?: 0L)
                return@withLock emptyReport()
            }
        }

        backupStager.stageAllPendingTombstones()
        val outcome = syncEngine.run(token, cipherManager, settings.alias ?: DEFAULT_VAULT_ALIAS)
        val now = System.currentTimeMillis()
        syncDataStore.saveBackupSettings(settings.copy(lastSyncAt = now))
        _backupState.value = BackupState.Ready(settings.email, now)
        val issueCount = outcome.failed + outcome.skippedNotStaged + outcome.conflicts
        _syncStatus.value = if (issueCount > 0) SyncStatus.PartiallyCompleted(now, issueCount) else SyncStatus.Idle(now)

        Timber.d(
            "BackupManagerImpl: syncNow finished, trigger=%s pushed=%d pulled=%d conflicts=%d failed=%d skippedNotStaged=%d",
            trigger.name, outcome.pushed, outcome.pulled, outcome.conflicts, outcome.failed, outcome.skippedNotStaged
        )
        SyncReport(outcome.pushed, outcome.pulled, outcome.conflicts, outcome.failed, outcome.skippedNotStaged, now)
    }

    override suspend fun resolveIssue(
        secretId: String, resolution: ConflictResolution, host: BackupAuthHost, cipherManager: CipherManager
    ): Result<Unit> = mutex.withLock {
        ensureStateRestored()
        // secretId is a random local UUID, not derived from secret content -
        // safe to log; the title/plaintext handled below never are.
        Timber.d("BackupManagerImpl: resolveIssue started, secretId=%s resolution=%s", secretId, resolution.name)
        if (resolution == ConflictResolution.DEFER_TO_USER) return@withLock Result.success(Unit)

        val token = authenticator.authorizeDriveAppData(host).getOrElse {
            Timber.e(it, "BackupManagerImpl: resolveIssue authorizeDriveAppData failed")
            return@withLock Result.failure(it)
        }
        cachedAccessToken = token
        if (!keyHolder.available.value) {
            Timber.w("BackupManagerImpl: resolveIssue called with backup key locked")
            return@withLock Result.failure(IllegalStateException("Backup key is locked"))
        }

        val alias = syncDataStore.backupSettings()?.alias ?: DEFAULT_VAULT_ALIAS

        when (resolution) {
            ConflictResolution.ACCEPT_REMOTE -> {
                val parked = syncDataStore.parkedRemote(secretId)
                    ?: return@withLock Result.failure(IllegalStateException("Nothing parked for $secretId"))
                if (parked.remoteDeleted) {
                    syncDataStore.applyRemoteTombstone(secretId, parked.remoteVersion, parked.remoteUpdatedAt)
                } else {
                    val ref = SecretSyncRef(
                        secretId, parked.title, parked.remoteVersion, parked.remoteUpdatedAt, null, parked.remoteVersion
                    )
                    val entry = EncryptedDataEntry(parked.title, parked.encryptedBody, parked.iv)
                    val blob = StagedBackupBlob(
                        secretId, parked.remoteVersion, parked.backupCipherText, parked.backupIv,
                        keyHolder.keyEpoch ?: return@withLock Result.failure(IllegalStateException("Backup key is locked"))
                    )
                    syncDataStore.applyRemoteSecret(ref, entry, blob, parked.remoteFileId)
                }
                syncDataStore.clearParkedRemote(secretId)
            }

            ConflictResolution.ACCEPT_LOCAL -> {
                val ref = syncDataStore.syncRef(secretId)
                if (ref == null) {
                    // No local copy at all - this issue is a remote-only
                    // orphan (e.g. a stale file from a previous/forgotten
                    // vault epoch). "Keep this device's version" has nothing
                    // to keep, so the only sane resolution is to remove the
                    // unreadable file from Drive - otherwise it would simply
                    // fail again, identically, on the very next sync.
                    val remoteFileId = syncDataStore.issueRecord(secretId)?.remoteFileId
                    if (remoteFileId != null) {
                        syncEngine.deleteRemoteOrphan(token, remoteFileId).getOrElse {
                            Timber.e(it, "BackupManagerImpl: resolveIssue could not delete orphaned remote file, secretId=%s", secretId)
                            return@withLock Result.failure(it)
                        }
                    }
                    syncDataStore.clearParkedRemote(secretId)
                    syncDataStore.dismissIssue(secretId)
                    Timber.w("BackupManagerImpl: resolveIssue ACCEPT_LOCAL on secretId=%s with no local copy - discarded", secretId)
                    return@withLock Result.success(Unit)
                }
                val issue = syncDataStore.issueRecord(secretId)
                val remoteVersion = issue?.remoteVersion ?: 0L
                val newVersion = maxOf(ref.version, remoteVersion) + 1
                val bumped = syncDataStore.bumpVersionForOverride(secretId, newVersion, remoteVersion)
                if (bumped.isDeleted) {
                    backupStager.stageFor(secretId, bumped.version, "", ByteArray(0))
                } else {
                    val item = dataStore.getDataById(secretId)
                        ?: return@withLock Result.failure(IllegalStateException("Secret $secretId not found"))
                    val plaintext = cipherManager.decryptData(item.encryptedBody, item.initializationVector)
                        .getOrElse { return@withLock Result.failure(it) }
                    backupStager.stageFor(secretId, bumped.version, item.title, plaintext)
                }
                syncDataStore.clearParkedRemote(secretId)
            }

            ConflictResolution.DEFER_TO_USER -> Unit
        }

        val outcome = syncEngine.run(token, cipherManager, alias)
        if (outcome.failed > 0) {
            Timber.w("BackupManagerImpl: resolveIssue resolved locally but re-sync reported failures, secretId=%s", secretId)
            Result.failure(IllegalStateException("Resolution succeeded locally but re-sync reported failures"))
        } else {
            Timber.d("BackupManagerImpl: resolveIssue succeeded, secretId=%s", secretId)
            Result.success(Unit)
        }
    }

    override suspend fun previewConflict(secretId: String, cipherManager: CipherManager): Result<ConflictPreview> {
        Timber.d("BackupManagerImpl: previewConflict started, secretId=%s", secretId)
        val local = dataStore.getDataById(secretId)
            ?: return Result.failure(IllegalStateException("Secret $secretId not found"))
        val localPlaintext = cipherManager.decryptData(local.encryptedBody, local.initializationVector).getOrElse {
            Timber.e(it, "BackupManagerImpl: previewConflict could not decrypt local side")
            return Result.failure(it)
        }
        val parked = syncDataStore.parkedRemote(secretId)
            ?: return Result.failure(IllegalStateException("Nothing parked for $secretId"))
        val (remoteTitle, remotePlaintext) = if (parked.remoteDeleted) {
            "" to ByteArray(0)
        } else {
            val plaintext = cipherManager.decryptData(parked.encryptedBody, parked.iv).getOrElse {
                Timber.e(it, "BackupManagerImpl: previewConflict could not decrypt remote side")
                return Result.failure(it)
            }
            parked.title to plaintext
        }
        Timber.d("BackupManagerImpl: previewConflict succeeded, secretId=%s", secretId)
        return Result.success(ConflictPreview(local.title, localPlaintext, remoteTitle, remotePlaintext))
    }

    override suspend fun retryAllFailed(host: BackupAuthHost, cipherManager: CipherManager): SyncReport {
        Timber.d("BackupManagerImpl: retryAllFailed started")
        return syncNow(host, cipherManager, SyncTrigger.ISSUE_RETRY)
    }

    // Settings of a linked account only - a stored key without an account
    // (BackupState.NeedsAccount) has nothing to sync yet.
    private suspend fun linkedSettings(): BackupSettings? =
        syncDataStore.backupSettings()?.takeIf { it.accountEmail != null }

    private val BackupSettings.email: String get() = checkNotNull(accountEmail)

    private fun emptyReport(failed: Int = 0) = SyncReport(0, 0, 0, failed, 0, System.currentTimeMillis())

    // Every code-accepting method normalizes through here before it's used
    // as a password or stored - the KDF treats every character (including
    // the hyphens) as part of the password, so a code the user typed
    // without them, in the wrong case, or with stray whitespace would
    // otherwise never match the vault it actually belongs to, even though
    // it's the "right" key. No-op for a code that's already canonical
    // (e.g. fresh from generateBackupCode()).
    private fun CharArray.normalizedCode(): CharArray = BackupCodeGenerator.normalize(String(this)).toCharArray()

    private fun Throwable.toSafeMessage(): String = when (this) {
        is DriveException.NetworkFailure -> "network_error"
        is DriveException.AuthRequired -> "auth_error"
        is DriveException.RateLimited -> "rate_limited"
        is DriveException.ServerError, is DriveException.UnexpectedResponse -> "server_error"
        is DriveException.NotFound -> "not_found"
        is GoogleAuthException -> "google_auth_error"
        is WrongBackupPasswordException -> "code_mismatch"
        is VaultAlreadyExistsException -> "vault_already_exists"
        else -> "unknown_error"
    }

    private fun SyncItemRecord.toIssue(): SyncIssue {
        val kind = when (status) {
            SyncItemStatus.CONFLICT -> SyncIssueKind.CONFLICT
            SyncItemStatus.NOT_STAGED -> SyncIssueKind.NOT_STAGED
            else -> when (failureKind) {
                SyncFailureKind.AUTH -> SyncIssueKind.AUTH_REQUIRED
                SyncFailureKind.UNREADABLE_REMOTE -> SyncIssueKind.UNREADABLE_REMOTE
                else -> SyncIssueKind.UPLOAD_FAILED
            }
        }
        return SyncIssue(
            secretId = secretId,
            title = title,
            kind = kind,
            localVersion = localVersion,
            localUpdatedAt = localUpdatedAt,
            localDeleted = localDeleted,
            remoteVersion = remoteVersion,
            remoteUpdatedAt = remoteUpdatedAt,
            remoteDeleted = remoteDeleted,
            canPullFromCloud = kind == SyncIssueKind.CONFLICT,
            canOverrideCloud = kind != SyncIssueKind.AUTH_REQUIRED,
            retryable = kind != SyncIssueKind.CONFLICT,
            lastAttemptAt = lastAttemptAt
        )
    }
}
