package com.junkfood.seal.util

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.annotation.CheckResult
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import com.junkfood.seal.App
import com.junkfood.seal.App.Companion.context
import com.junkfood.seal.R
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.internal.closeQuietly

const val AUDIO_REGEX = "(mp3|aac|opus|m4a)$"
const val THUMBNAIL_REGEX = "\\.(jpg|png)$"
const val SUBTITLE_REGEX = "\\.(lrc|vtt|srt|ass|json3|srv.|ttml)$"
private const val PRIVATE_DIRECTORY_SUFFIX = ".SealPlus"

object FileUtil {
    private val TEMP_SUFFIXES =
        listOf(
            ".part",
            ".ytdl",
            ".aria2",
            ".tmp",
            ".temp",
            ".partial",
            ".download",
            ".info.json",
        )

    fun openFileFromResult(downloadResult: Result<List<String>>) {
        val filePaths = downloadResult.getOrNull()
        if (filePaths.isNullOrEmpty()) return
        openFile(filePaths.first()) {
            App.applicationScope.launch(Dispatchers.Main) {
                context.makeToast(R.string.file_unavailable)
            }
        }
    }

    inline fun openFile(path: String, onFailureCallback: (Throwable) -> Unit) =
        path
            .runCatching {
                createIntentForOpeningFile(this)?.run { context.startActivity(this) }
                    ?: throw Exception()
            }
            .onFailure { onFailureCallback(it) }

    private fun createIntentForFile(path: String?): Intent? {
        if (path == null) return null

        val uri =
            path
                .runCatching {
                    DocumentFile.fromSingleUri(context, Uri.parse(path)).run {
                        if (this?.exists() == true) {
                            this.uri
                        } else if (File(this@runCatching).exists()) {
                            FileProvider.getUriForFile(
                                context,
                                context.getFileProvider(),
                                File(this@runCatching),
                            )
                        } else null
                    }
                }
                .getOrNull() ?: return null

        return Intent().apply {
            flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
            data = uri
        }
    }

    private fun resolveMimeType(uri: Uri?, path: String?): String {
        val resolverType =
            uri?.let { runCatching { context.contentResolver.getType(it) }.getOrNull() }
        if (!resolverType.isNullOrBlank()) return resolverType
        val ext = path?.substringBefore('?')?.substringBefore('#')?.let { File(it).extension.lowercase() }
        val mapType =
            ext?.takeIf { it.isNotEmpty() }?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }
        return mapType ?: "*/*"
    }

    internal fun sanitizeFileName(name: String): String {
        val cleaned =
            name.replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), "_")
                .trimEnd('.', ' ')
        return cleaned.ifBlank { "download" }
    }

    internal fun containsArchiveEntry(
        archiveFile: File,
        extractorKey: String?,
        extractor: String?,
        videoId: String?,
    ): Boolean {
        val safeId = videoId?.trim().orEmpty()
        if (safeId.isEmpty() || !archiveFile.exists()) return false
        val candidates =
            listOfNotNull(
                extractorKey?.trim()?.takeIf { it.isNotEmpty() },
                extractor?.trim()?.takeIf { it.isNotEmpty() },
            )
        return runCatching {
            archiveFile.bufferedReader().useLines { lines ->
                lines.any { raw ->
                    val parts = raw.trim().split(Regex("\\s+"), limit = 2)
                    parts.size == 2 &&
                        parts[1] == safeId &&
                        (candidates.isEmpty() || candidates.any { it.equals(parts[0], ignoreCase = true) })
                }
            }
        }.getOrDefault(false)
    }

    internal fun removeEntryFromArchiveFile(
        archiveFile: File,
        extractor: String?,
        videoId: String?,
    ): Boolean {
        val safeId = videoId?.trim().orEmpty()
        if (safeId.isEmpty() || !archiveFile.exists()) return false
        val safeExtractor = extractor?.trim().orEmpty()
        return runCatching {
            val lines = archiveFile.readLines()
            val kept =
                lines.filterNot { raw ->
                    val parts = raw.trim().split(Regex("\\s+"), limit = 2)
                    parts.size == 2 &&
                        parts[1] == safeId &&
                        (safeExtractor.isEmpty() || parts[0].equals(safeExtractor, ignoreCase = true))
                }
            if (kept.size != lines.size) {
                archiveFile.writeText(
                    if (kept.isEmpty()) "" else kept.joinToString("\n", postfix = "\n")
                )
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }

    fun createIntentForOpeningFile(path: String?): Intent? =
        createIntentForFile(path)?.let { intent ->
            val uri = intent.data
            intent.apply {
                action = Intent.ACTION_VIEW
                setDataAndType(uri, resolveMimeType(uri, path))
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }

    fun createIntentForSharingFile(path: String?): Intent? =
        createIntentForFile(path)?.let { intent ->
            val uri = intent.data ?: return null
            val mimeType = resolveMimeType(uri, path)
            intent.apply {
                action = Intent.ACTION_SEND
                // ACTION_SEND targets (WhatsApp/Telegram) reject intents when data URI is also set.
                setDataAndType(null, mimeType)
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri(null, uri)
                flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
            }
        }

    fun Context.getFileProvider() = "$packageName.provider"

    fun String.getFileSize(): Long =
        this.run {
            val length = File(this).length()
            if (length == 0L) DocumentFile.fromSingleUri(context, Uri.parse(this))?.length() ?: 0L
            else length
        }

    fun String.getFileName(): String =
        this.run {
            File(this).nameWithoutExtension.ifEmpty {
                DocumentFile.fromSingleUri(context, Uri.parse(this))?.name ?: "video"
            }
        }

    fun deleteFile(path: String) =
        path.runCatching {
            if (!File(path).delete()) DocumentFile.fromSingleUri(context, Uri.parse(this))?.delete()
        }

    @CheckResult
    fun scanFileToMediaLibraryPostDownload(
        title: String,
        downloadDir: String,
        videoId: String = "",
    ): List<String> {
        val titleStem = File(title).nameWithoutExtension.ifEmpty { title }
        val safeStem = sanitizeFileName(titleStem)
        val truncatedId =
            videoId.toByteArray(Charsets.UTF_8).let { bytes ->
                if (bytes.size <= 32) videoId
                else String(bytes, 0, 32, Charsets.UTF_8).trimEnd('\uFFFD')
            }
        return File(downloadDir)
            .walkTopDown()
            .filter {
                it.isFile &&
                    !shouldDeleteTempFile(it.name) &&
                    (it.absolutePath.contains(title) ||
                        (titleStem.isNotEmpty() &&
                            (it.nameWithoutExtension.contains(titleStem, ignoreCase = true) ||
                                sanitizeFileName(it.nameWithoutExtension)
                                    .contains(safeStem, ignoreCase = true))) ||
                        (truncatedId.isNotEmpty() && it.name.contains("[$truncatedId]")))
            }
            .map { it.absolutePath }
            .toMutableList()
            .apply {
                MediaScannerConnection.scanFile(context, this.toList().toTypedArray(), null, null)
                removeAll {
                    it.contains(Regex(THUMBNAIL_REGEX)) || it.contains(Regex(SUBTITLE_REGEX))
                }
            }
    }

    fun scanDownloadDirectoryToMediaLibrary(downloadDir: String) =
        File(downloadDir)
            .walkTopDown()
            .filter { it.isFile }
            .map { it.absolutePath }
            .run {
                MediaScannerConnection.scanFile(context, this.toList().toTypedArray(), null, null)
            }

    @CheckResult
    fun moveFilesToSdcard(tempPath: File, sdcardUri: String): Result<List<String>> {
        val uriList = mutableListOf<String>()
        val destDir =
            Uri.parse(sdcardUri).run {
                DocumentsContract.buildDocumentUriUsingTree(
                    this,
                    DocumentsContract.getTreeDocumentId(this),
                )
            }
        val res =
            tempPath.runCatching {
                walkTopDown().forEach {
                    if (it.isDirectory) return@forEach
                    val mimeType =
                        MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.extension) ?: "*/*"

                    val destUri =
                        DocumentsContract.createDocument(
                            context.contentResolver,
                            destDir,
                            mimeType,
                            sanitizeFileName(it.name),
                        ) ?: return@forEach

                    val inputStream = it.inputStream()
                    val outputStream =
                        context.contentResolver.openOutputStream(destUri) ?: return@forEach
                    inputStream.copyTo(outputStream)
                    inputStream.closeQuietly()
                    outputStream.closeQuietly()
                    uriList.add(destUri.toString())
                }
                uriList
            }
        tempPath.deleteRecursively()
        return res
    }

    fun clearTempFiles(downloadDir: File): Int {
        var count = 0
        downloadDir.walkTopDown().forEach {
            if (it.isFile && !it.isHidden) {
                if (it.delete()) count++
            }
        }
        return count
    }

    fun deleteTempFilesByBaseName(baseName: String): Int {
        val safeName = baseName.trim()
        if (safeName.length < 3) return 0
        val tempDir = getExternalTempDir()
        var count = 0
        tempDir.walkTopDown().forEach {
            if (matchesTempBaseName(it.name, safeName)) {
                if (it.isDirectory) {
                    if (it.deleteRecursively()) count++
                } else if (shouldDeleteTempFile(it.name) && it.delete()) {
                    count++
                }
            }
        }
        return count
    }

    fun deleteTempFilesForTask(baseName: String, videoId: String?): Int {
        val safeId = videoId?.trim().orEmpty()
        var count = 0
        if (safeId.isNotEmpty()) {
            val idDir = getExternalTempDir().resolve(safeId)
            if (idDir.exists() && idDir.deleteRecursively()) {
                count++
            }
            return count
        }
        return deleteTempFilesByBaseName(baseName)
    }

    private fun matchesTempBaseName(name: String, baseName: String): Boolean {
        val prefixMatch = name.startsWith(baseName, ignoreCase = true)
        if (!prefixMatch) return false
        if (name.length == baseName.length) return true
        val next = name[baseName.length]
        return next == '.' || next == '_' || next == '-' || next == ' ' || next == '[' || next == '('
    }

    private fun shouldDeleteTempFile(name: String): Boolean {
        if (TEMP_SUFFIXES.any { suffix -> name.endsWith(suffix, ignoreCase = true) }) return true
        val lowerName = name.lowercase()
        return lowerName.contains(".part") ||
            lowerName.contains(".ytdl") ||
            lowerName.contains(".aria2")
    }

    fun Context.getConfigDirectory(): File = cacheDir

    fun Context.getConfigFile(suffix: String = "") = File(getConfigDirectory(), "config$suffix.txt")

    fun Context.getCookiesFile() = File(getConfigDirectory(), "cookies.txt")

    fun getExternalTempDir() =
        File(getExternalDownloadDirectory(), "tmp").apply {
            mkdirs()
            createEmptyFile(".nomedia")
        }

    fun getExternalTempDir(child: String?): File =
        getExternalTempDir().run {
            child?.takeIf { it.isNotBlank() }?.let { resolve(it).also { dir -> dir.mkdirs() } }
                ?: this
        }

    fun Context.getSdcardTempDir(child: String?): File =
        getExternalTempDir().run { child?.let { resolve(it) } ?: this }

    fun Context.getArchiveFile(): File = filesDir.createEmptyFile("archive.txt").getOrThrow()

    fun Context.getInternalTempDir() = File(filesDir, "tmp")

    internal fun getExternalDownloadDirectory() =
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "SealPlus")
            .also { it.mkdirs() }

    fun getDocsDirectory(): File =
        File(getExternalDownloadDirectory(), "docs").also { it.mkdirs() }

    internal fun getExternalPrivateDownloadDirectory() =
        File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            PRIVATE_DIRECTORY_SUFFIX,
        )

    fun getHiddenPrivateDirectory(): File =
        File(getExternalDownloadDirectory(), ".private").also {
            it.mkdirs()
            // .nomedia tells gallery apps not to index anything in this folder
            File(it, ".nomedia").apply { if (!exists()) createNewFile() }
        }

    fun File.createEmptyFile(fileName: String): Result<File> =
        this.runCatching {
            mkdirs()
            resolve(fileName).also { file ->
                if (!file.exists() && !file.createNewFile()) {
                    throw java.io.IOException("Failed to create file: ${file.absolutePath}")
                }
            }
        }.onFailure { it.printStackTrace() }

    fun writeContentToFile(content: String, file: File): File = file.apply { writeText(content) }

    fun isPrimaryStorageUri(treeUri: Uri): Boolean {
        val path = treeUri.path ?: return false
        return path.contains("primary:")
    }

    fun getRealPath(treeUri: Uri): String {
        val path: String = treeUri.path.toString()
        return if (path.contains("primary:")) {
            val last: String = path.split("primary:").last()
            Environment.getExternalStorageDirectory().absolutePath + "/$last"
        } else {
            Log.w(TAG, "Non-primary URI path: $path — caller should use DocumentFile API")
            context.makeToast(R.string.directory_not_supported)
            getExternalDownloadDirectory().absolutePath
        }
    }

    private const val TAG = "FileUtil"
}
