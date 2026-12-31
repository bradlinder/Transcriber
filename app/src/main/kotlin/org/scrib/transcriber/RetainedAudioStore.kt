package org.scrib.transcriber

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

object RetainedAudioStore {

    private const val LOG_TAG = "RetainedAudioStore"
    internal const val DIR_NAME = "retained_audio"
    const val DEFAULT_MAX_FILES = 10
    const val DEFAULT_MAX_BYTES = 250L * 1024L * 1024L

    sealed class AudioSource {
        data class LocalFile(val file: File) : AudioSource()
        data class ContentUri(val uri: Uri) : AudioSource()
    }

    fun dir(context: Context): File = File(context.applicationContext.filesDir, DIR_NAME)

    fun retainFromUri(
        context: Context,
        uri: Uri,
        fileName: String,
        key: String,
        maxFiles: Int = DEFAULT_MAX_FILES,
        maxTotalBytes: Long = DEFAULT_MAX_BYTES
    ): String? {
        val targetDir = dir(context)
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            return null
        }
        val safeKey = key.replace(Regex("""[^A-Za-z0-9._-]"""), "_").ifBlank { "audio" }
        val ext = fileName.substringAfterLast('.', "")
            .lowercase()
            .replace(Regex("""[^a-z0-9]"""), "")
            .take(8)
            .ifBlank { "audio" }
        val dest = File(targetDir, "$safeKey.$ext")
        val temp = File(targetDir, "${dest.name}.${System.nanoTime()}.tmp")
        return try {
            val input = when (uri.scheme) {
                "file" -> uri.path?.let { File(it).takeIf { f -> f.isFile }?.inputStream() }
                else -> context.applicationContext.contentResolver.openInputStream(uri)
            } ?: return null
            input.use { src ->
                FileOutputStream(temp).use { out ->
                    src.copyTo(out, bufferSize = 64 * 1024)
                    out.flush()
                }
            }
            if (temp.length() <= 0L) {
                temp.delete()
                return null
            }
            try {
                Files.move(
                    temp.toPath(),
                    dest.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    temp.toPath(),
                    dest.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
            pruneDirectory(
                directory = targetDir,
                maxFiles = maxFiles,
                maxTotalBytes = maxTotalBytes,
                protectedPaths = setOf(dest.absolutePath)
            )
            dest.absolutePath
        } catch (t: Throwable) {
            temp.delete()
            Log.w(LOG_TAG, "Couldn't retain source audio for $fileName", t)
            null
        }
    }

    fun resolveReadableAudio(
        context: Context,
        retainedAudioPath: String?,
        sourceUri: Uri?
    ): AudioSource? {
        if (!retainedAudioPath.isNullOrBlank()) {
            val file = File(retainedAudioPath)
            if (file.isFile && file.canRead() && file.length() > 0L) {
                return AudioSource.LocalFile(file)
            }
        }
        if (sourceUri != null) {
            val readable = if (sourceUri.scheme == "file") {
                val f = sourceUri.path?.let { File(it) }
                f != null && f.isFile && f.canRead() && f.length() > 0L
            } else {
                runCatching {
                    context.applicationContext.contentResolver
                        .openFileDescriptor(sourceUri, "r")
                        ?.use { true } ?: false
                }.getOrDefault(false)
            }
            if (readable) {
                return AudioSource.ContentUri(sourceUri)
            }
        }
        return null
    }

    fun openFileDescriptor(context: Context, source: AudioSource): ParcelFileDescriptor? =
        when (source) {
            is AudioSource.LocalFile -> runCatching {
                ParcelFileDescriptor.open(source.file, ParcelFileDescriptor.MODE_READ_ONLY)
            }.getOrNull()
            is AudioSource.ContentUri -> runCatching {
                if (source.uri.scheme == "file") {
                    source.uri.path?.let {
                        ParcelFileDescriptor.open(File(it), ParcelFileDescriptor.MODE_READ_ONLY)
                    }
                } else {
                    context.applicationContext.contentResolver.openFileDescriptor(source.uri, "r")
                }
            }.getOrNull()
        }

    internal fun isPathInsideDirectory(candidatePath: String, directory: File): Boolean {
        return runCatching {
            val root = directory.canonicalPath
            val rootPrefix = if (root.endsWith(File.separator)) root else root + File.separator
            File(candidatePath).canonicalPath.startsWith(rootPrefix)
        }.getOrDefault(false)
    }

    fun deleteIfManaged(context: Context, path: String?) {
        if (path.isNullOrBlank()) return
        runCatching {
            if (isPathInsideDirectory(path, dir(context))) {
                val target = File(path)
                if (target.isFile) {
                    target.delete()
                }
            }
        }
    }

    fun totalBytes(context: Context): Long {
        val targetDir = dir(context)
        if (!targetDir.isDirectory) return 0L
        return targetDir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".tmp") }
            ?.sumOf { it.length() }
            ?: 0L
    }

    fun clearAll(context: Context) {
        val targetDir = dir(context)
        if (!targetDir.isDirectory) return
        targetDir.listFiles()?.forEach { file ->
            if (file.isFile) {
                runCatching { file.delete() }
            }
        }
    }

    internal fun pruneDirectory(
        directory: File,
        maxFiles: Int = DEFAULT_MAX_FILES,
        maxTotalBytes: Long = DEFAULT_MAX_BYTES,
        protectedPaths: Set<String> = emptySet()
    ): Int {
        if (!directory.isDirectory) return 0
        val protectedCanonical = protectedPaths.mapNotNull {
            runCatching { File(it).canonicalPath }.getOrNull()
        }.toSet()

        val files = directory.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".tmp") }
            ?.sortedWith(compareBy<File> { it.lastModified() }.thenBy { it.name })
            ?.toMutableList()
            ?: return 0

        var remainingBytes = files.sumOf { it.length() }
        var deleted = 0

        val iterator = files.iterator()
        while (iterator.hasNext() && (files.size > maxFiles || remainingBytes > maxTotalBytes)) {
            val candidate = iterator.next()
            val canonical = runCatching { candidate.canonicalPath }.getOrNull()
            if (canonical != null && canonical in protectedCanonical) {
                continue
            }
            val len = candidate.length()
            if (candidate.delete()) {
                remainingBytes -= len
                iterator.remove()
                deleted++
            }
        }
        return deleted
    }
}
