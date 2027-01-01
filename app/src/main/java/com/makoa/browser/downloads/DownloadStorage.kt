package com.makoa.browser.downloads

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

/**
 * Where download bytes live.
 *
 * Partials always live in app-private storage
 * (`files/downloads-partial/<id>.part`): append/resume is reliable
 * there, unlike SAF providers where append support varies. On
 * completion the file is streamed (never loaded into memory) to
 * the user's chosen SAF folder, or to the app's external Downloads
 * directory when no folder is picked, under a collision-free name,
 * and only then is the partial deleted. A partial is therefore
 * never presented as a completed file.
 */
class DownloadStorage(private val context: Context) {

    private val appContext = context.applicationContext

    fun partialDir(): File =
        File(appContext.filesDir, "downloads-partial").apply { mkdirs() }

    fun partialFile(downloadId: Long, suffix: String = "part"): File =
        File(partialDir(), "$downloadId.$suffix")

    /** Default completed-downloads location until a folder is picked. */
    fun defaultDir(): File {
        val external = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        val dir = external ?: File(appContext.filesDir, "downloads")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun defaultDirLabel(): String = "App downloads folder"

    /** Display name of the picked SAF folder, or null if none/invalid. */
    fun safFolderName(treeUri: String?): String? {
        if (treeUri.isNullOrBlank()) return null
        return runCatching {
            DocumentFile.fromTreeUri(appContext, Uri.parse(treeUri))?.name
        }.getOrNull()
    }

    /**
     * Names (with sizes) of completed files in the save folder, for
     * scraper dedupe. Partials never live here, so a listed file is
     * a completed file. Empty when the folder is unavailable.
     */
    fun listSavedFiles(safTreeUri: String?): Map<String, Long> {
        if (!safTreeUri.isNullOrBlank() && hasPersistedGrant(safTreeUri)) {
            val tree = runCatching {
                DocumentFile.fromTreeUri(appContext, Uri.parse(safTreeUri))
            }.getOrNull() ?: return emptyMap()
            return runCatching {
                tree.listFiles()
                    .filter { it.isFile }
                    .mapNotNull { doc ->
                        doc.name?.let { it to doc.length() }
                    }
                    .toMap()
            }.getOrDefault(emptyMap())
        }
        return runCatching {
            defaultDir().listFiles()
                ?.filter { it.isFile }
                ?.associate { it.name to it.length() }
                ?: emptyMap()
        }.getOrDefault(emptyMap())
    }

    fun hasPersistedGrant(treeUri: String?): Boolean {
        if (treeUri.isNullOrBlank()) return false
        val uri = Uri.parse(treeUri)
        return appContext.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isWritePermission
        }
    }

    /**
     * Moves [partial] to its final home as [fileName] (made unique
     * on collision) and returns the saved URI string. Streaming
     * copy for SAF; rename for the default dir when possible.
     * Throws IOException on failure; the partial is kept then.
     */
    data class FinalizedFile(val fileName: String, val uri: String)

    fun finalizeDownload(
        partial: File,
        fileName: String,
        mimeType: String?,
        safTreeUri: String?,
    ): FinalizedFile {
        if (!partial.exists() || partial.length() == 0L) {
            throw IOException("Downloaded file is empty")
        }
        if (!safTreeUri.isNullOrBlank() && hasPersistedGrant(safTreeUri)) {
            return finalizeToSaf(partial, fileName, mimeType, safTreeUri)
        }
        return finalizeToDefaultDir(partial, fileName)
    }

    private fun finalizeToDefaultDir(partial: File, fileName: String): FinalizedFile {
        val dir = defaultDir()
        val existing = dir.list()?.toSet().orEmpty()
        val uniqueName = Filenames.unique(fileName) { candidate ->
            existing.any { it.equals(candidate, ignoreCase = true) }
        }
        val destination = File(dir, uniqueName)
        if (!partial.renameTo(destination)) {
            // Different filesystem: stream copy, then delete partial.
            FileInputStream(partial).use { input ->
                FileOutputStream(destination).use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            }
            if (destination.length() != partial.length()) {
                destination.delete()
                throw IOException("Copy to downloads folder was incomplete")
            }
            partial.delete()
        }
        return FinalizedFile(uniqueName, Uri.fromFile(destination).toString())
    }

    private fun finalizeToSaf(
        partial: File,
        fileName: String,
        mimeType: String?,
        safTreeUri: String,
    ): FinalizedFile {
        val tree = DocumentFile.fromTreeUri(appContext, Uri.parse(safTreeUri))
            ?: throw IOException("Chosen download folder is unavailable")
        if (!tree.canWrite()) {
            throw IOException("Chosen download folder is not writable")
        }
        val existing = tree.listFiles().mapNotNull { it.name }.toSet()
        val uniqueName = Filenames.unique(fileName) { candidate ->
            existing.any { it.equals(candidate, ignoreCase = true) }
        }
        val document = tree.createFile(
            mimeType ?: "application/octet-stream",
            uniqueName,
        ) ?: throw IOException("Could not create file in chosen folder")
        try {
            val output = appContext.contentResolver.openOutputStream(document.uri, "w")
                ?: throw IOException("Could not open chosen folder for writing")
            output.use { out ->
                FileInputStream(partial).use { input ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
            }
        } catch (e: Exception) {
            runCatching { document.delete() }
            throw e
        }
        val writtenLength = runCatching { document.length() }.getOrDefault(-1L)
        if (writtenLength in 0 until partial.length()) {
            runCatching { document.delete() }
            throw IOException("Copy to chosen folder was incomplete")
        }
        partial.delete()
        return FinalizedFile(uniqueName, document.uri.toString())
    }

    fun deletePartial(downloadId: Long) {
        partialDir().listFiles()
            ?.filter { it.name.startsWith("$downloadId.") }
            ?.forEach { runCatching { it.delete() } }
    }
}
