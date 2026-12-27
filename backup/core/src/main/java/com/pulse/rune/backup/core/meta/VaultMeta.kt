package com.pulse.rune.backup.core.meta

import com.pulse.rune.crypto.core.KdfParams

// Everything a brand-new device needs to validate a re-entered backup
// password and derive the same key, without ever touching real secret
// data. All fields here are public-safe: salt/KDF cost params are not
// secret, and the verifier only proves "this password is right" - it
// never reveals anything about vault content.
data class VaultMeta(
    val kdfParams: KdfParams,
    val keyEpoch: String,
    val verifierIv: ByteArray,
    val verifierCipherText: ByteArray
)
