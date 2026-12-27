package com.pulse.rune.backup.api

// Decrypted content for both sides of a CONFLICT issue, so the user can
// compare before choosing ACCEPT_LOCAL/ACCEPT_REMOTE - requested on demand
// only (never carried by SyncIssue itself) since it requires a fresh
// biometric/PIN prompt to decrypt.
data class ConflictPreview(
    val localTitle: String,
    val localBody: ByteArray,
    val remoteTitle: String,
    val remoteBody: ByteArray
)
