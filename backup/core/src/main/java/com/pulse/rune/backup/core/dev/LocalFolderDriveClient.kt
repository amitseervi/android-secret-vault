package com.pulse.rune.backup.core.dev

import android.content.Context
import com.pulse.rune.backup.core.drive.DriveClient
import com.pulse.rune.backup.core.drive.DriveFileMeta
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.UUID

// Stands in for the real Drive REST client entirely - same contract, same
// semantics (content + small queryable appProperties per file) - but backed
// by plain files in this app's private storage instead of a network call.
// Lets SyncEngine/VaultMetaStore run completely unmodified against a fully
// offline, single-device backend for local testing. See DevBackupSettings
// for how this gets swapped in.
class LocalFolderDriveClient(private val context: Context) : DriveClient {

    private val dir get() = DevDriveFolder.dir(context)
    private fun binFile(fileId: String) = File(dir, "$fileId.bin")
    private fun metaFile(fileId: String) = File(dir, "$fileId.meta.json")

    override suspend fun listAppDataFiles(accessToken: String): Result<List<DriveFileMeta>> =
        withContext(Dispatchers.IO) {
            runCatching {
                dir.listFiles { f -> f.name.endsWith(".meta.json") }.orEmpty()
                    .mapNotNull { f -> readMeta(f.name.removeSuffix(".meta.json"), f) }
            }
        }

    override suspend fun findFileByName(accessToken: String, name: String): Result<DriveFileMeta?> =
        listAppDataFiles(accessToken).fold(
            onSuccess = { files -> Result.success(files.firstOrNull { it.name == name }) },
            onFailure = { Result.failure(it) }
        )

    override suspend fun downloadFile(accessToken: String, fileId: String): Result<ByteArray> =
        withContext(Dispatchers.IO) { runCatching { binFile(fileId).readBytes() } }

    override suspend fun createFile(
        accessToken: String, name: String, appProperties: Map<String, String>, content: ByteArray
    ): Result<DriveFileMeta> = withContext(Dispatchers.IO) {
        runCatching { writeFile(UUID.randomUUID().toString(), name, appProperties, content) }
    }

    override suspend fun patchFile(
        accessToken: String, fileId: String, appProperties: Map<String, String>, content: ByteArray
    ): Result<DriveFileMeta> = withContext(Dispatchers.IO) {
        runCatching {
            val existingName = readMeta(fileId, metaFile(fileId))?.name ?: throw NoSuchElementException(fileId)
            writeFile(fileId, existingName, appProperties, content)
        }
    }

    override suspend fun deleteFile(accessToken: String, fileId: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                binFile(fileId).delete()
                metaFile(fileId).delete()
                Unit
            }
        }

    private fun writeFile(
        fileId: String, name: String, appProperties: Map<String, String>, content: ByteArray
    ): DriveFileMeta {
        val modifiedAt = System.currentTimeMillis()
        binFile(fileId).writeBytes(content)
        val json = JSONObject().apply {
            put("name", name)
            put("appProperties", JSONObject(appProperties))
            put("modifiedAtEpochMillis", modifiedAt)
        }
        metaFile(fileId).writeText(json.toString())
        return DriveFileMeta(fileId, name, appProperties, modifiedAt)
    }

    private fun readMeta(fileId: String, file: File): DriveFileMeta? {
        if (!file.exists()) return null
        val json = JSONObject(file.readText())
        val appProperties = mutableMapOf<String, String>()
        json.optJSONObject("appProperties")?.let { obj -> obj.keys().forEach { key -> appProperties[key] = obj.getString(key) } }
        return DriveFileMeta(fileId, json.getString("name"), appProperties, json.optLong("modifiedAtEpochMillis", 0L))
    }
}
