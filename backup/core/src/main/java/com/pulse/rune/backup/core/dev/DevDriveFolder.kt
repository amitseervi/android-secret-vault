package com.pulse.rune.backup.core.dev

import android.content.Context
import java.io.File

// Shared by LocalFolderDriveClient (reads/writes it) and
// DevBackupSettingsImpl (wipes it on request) so there is exactly one
// definition of where the fake "Drive" lives on disk.
internal object DevDriveFolder {
    fun dir(context: Context): File = File(context.filesDir, "dev_drive").apply { mkdirs() }
}
