package com.pulse.rune.store.core

import com.pulse.rune.store.api.EncryptedDataEntry
import com.pulse.rune.store.api.EncryptedDataItem
import com.pulse.rune.store.api.EncryptedDataRef
import com.pulse.rune.store.core.local.SecretData
import com.pulse.rune.store.core.local.SecretDataRef

object EntityMapper {
    fun toEncryptedDataItem(entity: SecretData): EncryptedDataItem {
        return EncryptedDataItem(
            entity.id, entity.title, entity.encryptedData, entity.initializationVector
        )
    }

    fun toEncryptedDataRef(entityRef: SecretDataRef): EncryptedDataRef {
        return EncryptedDataRef(entityRef.id, entityRef.title)
    }

    fun toEntity(
        id: String,
        entry: EncryptedDataEntry,
        version: Long,
        updatedAt: Long,
        lastSyncedVersion: Long?
    ): SecretData {
        return SecretData(
            id = id,
            title = entry.title,
            encryptedData = entry.encryptedBody,
            initializationVector = entry.initializationVector,
            version = version,
            updatedAt = updatedAt,
            deletedAt = null,
            lastSyncedVersion = lastSyncedVersion
        )
    }
}