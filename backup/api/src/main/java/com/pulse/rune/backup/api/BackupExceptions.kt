package com.pulse.rune.backup.api

// Surfaced through BackupManager's Result failures so the UI can tell these
// apart from a generic failure without depending on the backup core module.
class WrongBackupPasswordException : Exception("The backup password does not match this vault")
class VaultAlreadyExistsException : Exception("A backup vault already exists on this Google account")
