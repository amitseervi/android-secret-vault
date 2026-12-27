package com.pulse.rune.store.core.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SecretStoreDao {
    @Query("SELECT id,title FROM secret_data WHERE deleted_at IS NULL ORDER BY title COLLATE NOCASE")
    fun getAllSecretData(): Flow<List<SecretDataRef>>

    @Query("SELECT * FROM secret_data WHERE id=:id AND deleted_at IS NULL")
    suspend fun getSecretById(id: String): SecretData?

    // Ignores the deleted_at filter - used internally to preserve version /
    // lastSyncedVersion bookkeeping when writing an update, not for display.
    @Query("SELECT * FROM secret_data WHERE id=:id")
    suspend fun getRawById(id: String): SecretData?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertItem(data: SecretData)

    // Soft delete: keeps a tombstone (deleted_at set, version bumped) so a
    // deletion can propagate to the cloud instead of the secret silently
    // reappearing on the next pull from an out-of-date remote copy.
    @Query("UPDATE secret_data SET deleted_at=:at, updated_at=:at, version=version+1 WHERE id=:id")
    suspend fun softDelete(id: String, at: Long)

    @Query(
        "DELETE FROM secret_data WHERE deleted_at IS NOT NULL AND deleted_at < :cutoff " +
                "AND last_synced_version IS NOT NULL AND last_synced_version = version"
    )
    suspend fun purgeConfirmedTombstones(cutoff: Long)

    // A remote tombstone pull: mirrors softDelete's shape but forces version
    // to the remote's, since the remote copy is now authoritative.
    @Query(
        "UPDATE secret_data SET deleted_at=:at, updated_at=:at, version=:version, last_synced_version=:version " +
                "WHERE id=:id"
    )
    suspend fun applyRemoteTombstone(id: String, version: Long, at: Long)

    // last_synced_version must be set to the remote version being overridden
    // (not left stale) - otherwise the next sync pass still sees both local
    // and remote as "changed since last sync" and re-parks this as a brand
    // new conflict instead of pushing the override, forever.
    @Query(
        "UPDATE secret_data SET version=:version, updated_at=:at, last_synced_version=:supersedesRemoteVersion " +
                "WHERE id=:id"
    )
    suspend fun bumpVersionForOverride(id: String, version: Long, at: Long, supersedesRemoteVersion: Long)

    @Query("UPDATE secret_data SET last_synced_version=:version WHERE id=:id")
    suspend fun markSynced(id: String, version: Long)

    @Query("UPDATE secret_data SET last_synced_version=NULL")
    suspend fun clearAllLastSyncedVersions()

    // After a backup password change, every existing Drive file is still
    // encrypted under the OLD key - bumping version makes every secret look
    // locally-changed so the ordinary push path re-encrypts and re-uploads
    // it under the new key (opportunistically, as the user reopens each one,
    // never via a bulk decrypt).
    @Query("UPDATE secret_data SET version=version+1, updated_at=:at")
    suspend fun bumpAllVersionsForRekey(at: Long)
}
