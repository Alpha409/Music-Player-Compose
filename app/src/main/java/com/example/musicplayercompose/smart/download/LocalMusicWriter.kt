package com.example.musicplayercompose.smart.download

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.documentfile.provider.DocumentFile
import com.example.musicplayercompose.smart.core.StorageConfig
import com.example.musicplayercompose.smart.core.StorageDestination
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

data class SavedFile(val uri: String, val mediaStoreId: Long?, val displayName: String, val sizeBytes: Long)

enum class RemovalOutcome { TRASHED, DELETED, ALREADY_GONE, FAILED }

class StorageUnavailableException(message: String) : IOException(message)

/**
 * Local Music Integration (SRS 6.1): puts finished downloads where the existing MediaStore library sync finds
 * them, so they appear in the library with no extra wiring.
 *
 * - Android 10+: MediaStore insert into Music/Smart Downloads — scoped storage, no storage permission needed.
 * - Android 7–9: the app's own external Music folder, then a media scan (no permission needed either).
 * - A folder the user picked through the Storage Access Framework, when configured.
 */
@Singleton
class LocalMusicWriter @Inject constructor(@ApplicationContext private val context: Context) {

    private val resolver get() = context.contentResolver

    suspend fun save(
        source: File,
        prefix: ByteArray?,
        baseName: String,
        extension: String,
        mimeType: String,
        title: String,
        artist: String,
        album: String?,
        config: StorageConfig
    ): SavedFile = withContext(Dispatchers.IO) {
        val displayName = "${sanitize(baseName)}.$extension"
        val size = source.length() + (prefix?.size ?: 0)
        val treeUri = config.customTreeUri
        when {
            config.destination == StorageDestination.CUSTOM_FOLDER && treeUri != null ->
                saveToTree(Uri.parse(treeUri), source, prefix, displayName, mimeType, size)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                saveToMediaStore(source, prefix, displayName, mimeType, title, artist, album, size)
            else -> saveLegacy(source, prefix, displayName, mimeType, size)
        }
    }

    private fun copy(source: File, prefix: ByteArray?, out: OutputStream) {
        prefix?.let(out::write)
        FileInputStream(source).use { it.copyTo(out, 64 * 1024) }
        out.flush()
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun saveToMediaStore(
        source: File, prefix: ByteArray?, displayName: String, mimeType: String,
        title: String, artist: String, album: String?, size: Long
    ): SavedFile {
        // Android's MIME map classifies WebM as video even when the container only has audio.
        val webm = mimeType == "audio/webm"
        val collection = if (webm) MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val directory = if (webm) Environment.DIRECTORY_DOWNLOADS else Environment.DIRECTORY_MUSIC
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
            put(MediaStore.Audio.Media.RELATIVE_PATH, "$directory/$FOLDER_NAME")
            if (!webm) {
                put(MediaStore.Audio.Media.TITLE, title)
                put(MediaStore.Audio.Media.ARTIST, artist)
                album?.let { put(MediaStore.Audio.Media.ALBUM, it) }
                put(MediaStore.Audio.Media.IS_MUSIC, 1)
            }
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw StorageUnavailableException("Couldn't create the file in your Music folder")
        try {
            resolver.openOutputStream(uri)?.use { copy(source, prefix, it) } ?: throw IOException("Couldn't open the new file")
            resolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            // Never leave a half-written pending entry behind.
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        return SavedFile(uri.toString(), if (webm) null else ContentUris.parseId(uri), displayName, size)
    }

    private suspend fun saveLegacy(source: File, prefix: ByteArray?, displayName: String, mimeType: String, size: Long): SavedFile {
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: throw StorageUnavailableException("Shared storage isn't available"), FOLDER_NAME)
        if (!dir.exists() && !dir.mkdirs()) throw StorageUnavailableException("Couldn't create the download folder")
        val target = uniqueFile(dir, displayName)
        try {
            FileOutputStream(target).use { copy(source, prefix, it) }
        } catch (e: Exception) {
            target.delete()
            throw e
        }
        val scanned = scan(target.absolutePath, mimeType)
        return SavedFile(scanned?.toString() ?: Uri.fromFile(target).toString(), scanned?.let { ContentUris.parseId(it) }, target.name, size)
    }

    private fun saveToTree(tree: Uri, source: File, prefix: ByteArray?, displayName: String, mimeType: String, size: Long): SavedFile {
        val dir = DocumentFile.fromTreeUri(context, tree)
        if (dir == null || !dir.canWrite()) throw StorageUnavailableException("The chosen download folder is no longer accessible. Pick it again in Storage settings.")
        val doc = dir.createFile(mimeType, displayName.substringBeforeLast('.'))
            ?: throw StorageUnavailableException("Couldn't create the file in the chosen folder")
        try {
            resolver.openOutputStream(doc.uri)?.use { copy(source, prefix, it) } ?: throw IOException("Couldn't open the new file")
        } catch (e: Exception) {
            runCatching { doc.delete() }
            throw e
        }
        // The MediaStore id isn't known yet; the reconciler links it after the media scan.
        return SavedFile(doc.uri.toString(), null, doc.name ?: displayName, size)
    }

    private suspend fun scan(path: String, mimeType: String): Uri? = suspendCancellableCoroutine { cont ->
        MediaScannerConnection.scanFile(context, arrayOf(path), arrayOf(mimeType)) { _, uri -> if (cont.isActive) cont.resume(uri) }
    }

    /**
     * Removes a downloaded file. On Android 11+ MediaStore files the app created go to the system trash first
     * (restorable for ~30 days, SRS 8: cleanup should be recoverable).
     */
    suspend fun remove(uriString: String, trash: Boolean): RemovalOutcome = withContext(Dispatchers.IO) {
        val uri = Uri.parse(uriString)
        runCatching {
            when {
                uri.scheme == "file" -> {
                    val file = File(uri.path.orEmpty())
                    if (!file.exists()) RemovalOutcome.ALREADY_GONE
                    else if (file.delete()) RemovalOutcome.DELETED.also { scan(file.absolutePath, "audio/*") } else RemovalOutcome.FAILED
                }
                DocumentsContract.isDocumentUri(context, uri) && uri.authority != MediaStore.AUTHORITY ->
                    if (!exists(uriString)) RemovalOutcome.ALREADY_GONE
                    else if (DocumentsContract.deleteDocument(resolver, uri)) RemovalOutcome.DELETED else RemovalOutcome.FAILED
                trash && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                    val changed = resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, 1) }, null, null)
                    if (changed > 0) RemovalOutcome.TRASHED else RemovalOutcome.ALREADY_GONE
                }
                else -> if (resolver.delete(uri, null, null) > 0) RemovalOutcome.DELETED else RemovalOutcome.ALREADY_GONE
            }
        }.getOrElse { RemovalOutcome.FAILED }
    }

    /** Takes a trashed MediaStore file out of the trash. False when it can't be restored (already purged). */
    suspend fun restore(uriString: String): Boolean = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return@withContext false
        val uri = Uri.parse(uriString)
        if (uri.authority != MediaStore.AUTHORITY) return@withContext false
        runCatching {
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, 0) }, null, null) > 0
        }.getOrDefault(false)
    }

    /** Whether the file still exists, including trashed MediaStore entries. */
    suspend fun exists(uriString: String): Boolean = withContext(Dispatchers.IO) {
        val uri = Uri.parse(uriString)
        if (uri.scheme == "file") return@withContext File(uri.path.orEmpty()).exists()
        runCatching { resolver.openFileDescriptor(uri, "r")?.use { true } ?: false }.getOrDefault(false)
    }

    /** Free bytes on the shared storage volume downloads go to. */
    fun freeBytes(): Long = runCatching { StatFs(Environment.getExternalStorageDirectory().path).availableBytes }.getOrDefault(0L)

    fun totalBytes(): Long = runCatching { StatFs(Environment.getExternalStorageDirectory().path).totalBytes }.getOrDefault(0L)

    private fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        var n = 1
        while (candidate.exists()) {
            candidate = File(dir, "${name.substringBeforeLast('.')} ($n).${name.substringAfterLast('.')}")
            n++
        }
        return candidate
    }

    companion object {
        const val FOLDER_NAME = "Smart Downloads"
        private val illegal = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")

        fun sanitize(name: String): String =
            name.replace(illegal, " ").replace(Regex("\\s+"), " ").trim().trim('.').take(120).ifBlank { "Track" }
    }
}
