package vn.hunghd.flutterdownloader

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

internal data class PartialDownloadTarget(
    val filePath: String?,
    val publicUri: Uri?,
    val bytesDownloaded: Long,
)

/**
 * Shared helpers for locating, measuring, opening, and cleaning partial downloads
 * across both app-specific storage and MediaStore public Downloads.
 */
internal object DownloadStorageHelper {
    fun resolveFilename(
        filename: String?,
        url: String?,
    ): String? {
        if (!filename.isNullOrBlank()) {
            return filename
        }
        val fromUrl = url?.substringAfterLast('/')
        return if (fromUrl.isNullOrBlank()) null else fromUrl
    }

    fun findPartialDownload(
        context: Context,
        task: DownloadTask,
    ): PartialDownloadTarget? =
        findPartialDownload(
            context = context,
            savedDir = task.savedDir,
            filename = task.filename,
            saveInPublicStorage = task.saveInPublicStorage,
            publicUriString = task.publicUri,
            url = task.url,
        )

    fun findPartialDownload(
        context: Context,
        savedDir: String?,
        filename: String?,
        saveInPublicStorage: Boolean,
        publicUriString: String?,
        url: String?,
    ): PartialDownloadTarget? {
        val effectiveName = resolveFilename(filename, url)
        val filePath =
            if (!savedDir.isNullOrBlank() && !effectiveName.isNullOrBlank()) {
                savedDir + File.separator + effectiveName
            } else {
                null
            }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && saveInPublicStorage) {
            val persistedUri = parseValidUri(publicUriString)
            val resolvedUri =
                when {
                    persistedUri != null && canReadPublicUri(context, persistedUri) -> persistedUri
                    !effectiveName.isNullOrBlank() -> findMediaStoreDownloadUri(context, effectiveName, filePath)
                    else -> null
                }
            if (resolvedUri != null) {
                val uriSize = resolvePublicUriSize(context, resolvedUri)
                if (uriSize >= 0L) {
                    return PartialDownloadTarget(filePath = filePath, publicUri = resolvedUri, bytesDownloaded = uriSize)
                }
            }
            return null
        }

        if (filePath != null) {
            val file = File(filePath)
            if (file.exists() && file.isFile) {
                return PartialDownloadTarget(filePath = filePath, publicUri = null, bytesDownloaded = file.length())
            }
        }
        return null
    }

    fun openPublicResumeOutputStream(
        context: Context,
        uri: Uri,
        truncate: Boolean,
    ): OutputStream {
        val resolver = context.contentResolver
        if (!truncate) {
            return resolver.openOutputStream(uri, "wa")
                ?: throw IOException("Failed to open append output stream for $uri")
        }
        return try {
            resolver.openOutputStream(uri, "wt")
                ?: throw IOException("Failed to open truncated output stream for $uri")
        } catch (e: Exception) {
            val fallback =
                resolver.openOutputStream(uri, "w")
                    ?: throw IOException("Failed to open output stream for $uri: ${e.message}", e)
            if (fallback is FileOutputStream) {
                fallback.channel.truncate(0L)
            }
            fallback
        }
    }

    fun deleteFileQuietly(file: File): Boolean =
        try {
            file.exists() && file.delete()
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }

    fun deletePublicUriQuietly(
        context: Context,
        uri: Uri,
    ): Boolean =
        try {
            context.contentResolver.delete(uri, null, null) > 0
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }

    private fun parseValidUri(uriString: String?): Uri? {
        if (uriString.isNullOrBlank()) {
            return null
        }
        return try {
            Uri.parse(uriString)
        } catch (_: Exception) {
            null
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun canReadPublicUri(
        context: Context,
        uri: Uri,
    ): Boolean =
        try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: false
        } catch (_: Exception) {
            false
        }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun resolvePublicUriSize(
        context: Context,
        uri: Uri,
    ): Long {
        try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                if (pfd.statSize >= 0L) {
                    return pfd.statSize
                }
            }
        } catch (_: Exception) {
            return -1L
        }
        return try {
            context.contentResolver
                .query(
                    uri,
                    arrayOf(MediaStore.Downloads.SIZE),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(MediaStore.Downloads.SIZE)
                        if (idx != -1) cursor.getLong(idx) else -1L
                    } else {
                        -1L
                    }
                } ?: -1L
        } catch (_: Exception) {
            -1L
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun findMediaStoreDownloadUri(
        context: Context,
        filename: String,
        expectedPath: String?,
    ): Uri? {
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val resolver = context.contentResolver
        val selection =
            "${MediaStore.Downloads.DISPLAY_NAME} = ? AND (${MediaStore.Downloads.RELATIVE_PATH} = ? OR ${MediaStore.Downloads.RELATIVE_PATH} = ? OR ${MediaStore.Downloads.RELATIVE_PATH} IS NULL)"
        val selectionArgs =
            arrayOf(
                filename,
                Environment.DIRECTORY_DOWNLOADS,
                "${Environment.DIRECTORY_DOWNLOADS}/",
            )
        try {
            resolver
                .query(
                    collection,
                    arrayOf(MediaStore.Downloads._ID, MediaStore.Files.FileColumns.DATA),
                    selection,
                    selectionArgs,
                    "${MediaStore.Downloads._ID} DESC",
                )?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(MediaStore.Downloads._ID)
                    val dataIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATA)
                    var firstReadable: Uri? = null
                    while (cursor.moveToNext()) {
                        if (idIdx == -1) continue
                        val candidateUri = Uri.withAppendedPath(collection, cursor.getLong(idIdx).toString())
                        if (!canReadPublicUri(context, candidateUri)) continue
                        val candidateData = if (dataIdx != -1) cursor.getString(dataIdx) else null
                        if (!expectedPath.isNullOrBlank() && candidateData == expectedPath) {
                            return candidateUri
                        }
                        if (firstReadable == null) {
                            firstReadable = candidateUri
                        }
                    }
                    return firstReadable
                }
        } catch (_: Exception) {
            return null
        }
        return null
    }
}
