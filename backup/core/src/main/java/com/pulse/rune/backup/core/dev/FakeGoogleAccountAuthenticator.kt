package com.pulse.rune.backup.core.dev

import android.content.Context
import com.pulse.rune.backup.api.BackupAuthHost
import com.pulse.rune.backup.core.auth.GoogleAccountAuthenticator
import com.pulse.rune.backup.core.auth.GoogleIdentity

// Pairs with LocalFolderDriveClient: succeeds immediately with a fixed
// identity and a dummy token, no Credential Manager/Play Services/network
// involved - skips the real OAuth consent screen entirely (the exact
// friction this dev mode exists to avoid). The dummy token is never
// actually checked by LocalFolderDriveClient, only ever handed back to it.
class FakeGoogleAccountAuthenticator : GoogleAccountAuthenticator {
    override suspend fun signIn(context: Context): Result<GoogleIdentity> =
        Result.success(GoogleIdentity(accountEmail = "dev-local@example.test", displayName = "Local Dev Account"))

    override suspend fun authorizeDriveAppData(host: BackupAuthHost): Result<String> =
        Result.success("dev-local-access-token")

    override suspend fun signOut(context: Context) = Unit
}
