package com.deletewhenunzip.app.extract

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import me.zhanghai.android.libarchive.Archive
import me.zhanghai.android.libarchive.ArchiveEntry
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

/** One entry as listed from an archive, without anything having been written to disk. */
data class ArchiveEntryInfo(
    val path: String,
    val isDirectory: Boolean,
    val size: Long,
    val depth: Int = path.trim('/').count { it == '/' },
)

data class EntryCheckResult(
    val path: String,
    val ok: Boolean,
    val error: String?,
)

data class IntegrityReport(
    val totalEntries: Int,
    val checkedEntries: List<EntryCheckResult>,
    val stoppedEarly: Boolean,
) {
    val corrupt: List<EntryCheckResult> get() = checkedEntries.filter { !it.ok }
    val isFullyValid: Boolean get() = !stoppedEarly && corrupt.isEmpty() && checkedEntries.size == totalEntries
}

sealed class InspectResult {
    data class Success(val entries: List<ArchiveEntryInfo>) : InspectResult()
    data object PasswordRequired : InspectResult()
    data class Failure(val message: String) : InspectResult()
}

/** Minimal forward-and-seekable reader passed as libarchive's read-callback data. Mirrors
 *  the same pattern [SlidingSourceWindow] uses elsewhere in this app -- kept separate
 *  (rather than reused) because inspection is read-only and must never trigger a
 *  shift/truncate. Seek support matters here: 7z (and some other formats) keep their
 *  index at the end of the file and need to seek backward to read it. */
private class PlainReader(private val channel: java.nio.channels.FileChannel, bufferSize: Int) {
    private val buffer = ByteBuffer.allocateDirect(bufferSize)
    private var position = 0L

    fun pullNextChunk(): ByteBuffer? {
        buffer.clear()
        val n = try { channel.read(buffer, position) } catch (e: Exception) { -1 }
        if (n <= 0) return null
        buffer.flip()
        position += n
        return buffer
    }

    fun seek(offset: Long, whence: Int): Long {
        val size = try { channel.size() } catch (e: Exception) { 0L }
        val newPos = when (whence) {
            0 -> offset       // SEEK_SET
            1 -> position + offset // SEEK_CUR
            2 -> size + offset      // SEEK_END
            else -> return -1
        }
        if (newPos < 0) return -1
        position = newPos
        return newPos
    }
}

/**
 * Read-only counterpart to ArchiveExtractor: opens an archive purely for inspection --
 * listing contents, pulling out a single chosen file, or validating every entry's data --
 * without ever writing to (or shrinking) the source file.
 */
class ArchiveInspector(private val context: Context) {

    private var openedPfd: ParcelFileDescriptor? = null

    /** Releases the currently-held file descriptor, if any. Call when done with this
     *  inspector instance (e.g. from a ViewModel's onCleared()). */
    fun close() {
        openedPfd?.close()
        openedPfd = null
    }

    private fun openSourceFile(sourceUri: Uri): File {
        openedPfd?.close()
        openedPfd = null
        return if (sourceUri.scheme == "file") {
            File(sourceUri.path ?: throw IOException("Invalid file path"))
        } else {
            val pfd = context.contentResolver.openFileDescriptor(sourceUri, "r")
                ?: throw IOException("Could not open source")
            openedPfd = pfd
            File("/proc/self/fd/${pfd.fd}")
        }
    }

    private fun newReadArchive(password: String?): Long {
        val archive = Archive.readNew()
        Archive.readSupportFilterAll(archive)
        Archive.readSupportFormatAll(archive)
        Archive.readSupportFormatZipStreamable(archive)
        if (!password.isNullOrEmpty()) {
            Archive.readAddPassphrase(archive, password.toByteArray(StandardCharsets.UTF_8))
        }
        return archive
    }

    /** Lists every entry (files and folders) without extracting any data. Read-only,
     *  makes no changes to the source file whatsoever. */
    fun listEntries(sourceUri: Uri, password: String? = null): InspectResult {
        val sourceFile = try { openSourceFile(sourceUri) } catch (e: Exception) {
            return InspectResult.Failure(e.message ?: "Could not open archive")
        }
        RandomAccessFile(sourceFile, "r").use { raf ->
            val channel = raf.channel
            val reader = PlainReader(channel, 4 * 1024 * 1024)
            val archive = newReadArchive(password)
            try {
                Archive.readSetCallbackData(archive, reader)
                Archive.readSetReadCallback<PlainReader>(archive) { _, _ ->
                    reader.pullNextChunk()
                }
                Archive.readSetSeekCallback<PlainReader>(archive) { _, _, offset, whence ->
                    reader.seek(offset, whence)
                }
                Archive.readOpen1(archive)

                val entries = mutableListOf<ArchiveEntryInfo>()
                var entry = Archive.readNextHeader(archive)
                while (entry != 0L) {
                    val name = ArchiveEntry.pathnameUtf8(entry)
                        ?: ArchiveEntry.pathname(entry)?.let { String(it, StandardCharsets.UTF_8) }
                        ?: "unnamed"
                    val isDirectory = (ArchiveEntry.filetype(entry) and ArchiveEntry.AE_IFMT) == ArchiveEntry.AE_IFDIR
                    val size = try { ArchiveEntry.size(entry) } catch (e: Exception) { 0L }
                    entries.add(ArchiveEntryInfo(name, isDirectory, size))
                    Archive.readDataSkip(archive)
                    entry = Archive.readNextHeader(archive)
                }
                Archive.readClose(archive)
                return InspectResult.Success(entries)
            } catch (e: Exception) {
                val msg = e.message?.lowercase() ?: ""
                return if (msg.contains("passphrase") || msg.contains("password") || msg.contains("encrypt")) {
                    InspectResult.PasswordRequired
                } else {
                    InspectResult.Failure(e.message ?: "Could not read archive contents")
                }
            } finally {
                Archive.free(archive)
            }
        }
    }

    /** Extracts exactly one entry (by path, as returned from [listEntries]) to [destFile].
     *  Everything else in the archive is skipped, unread. */
    fun extractSingleEntry(
        sourceUri: Uri,
        entryPath: String,
        destFile: File,
        password: String? = null,
    ): Boolean {
        val sourceFile = openSourceFile(sourceUri)
        RandomAccessFile(sourceFile, "r").use { raf ->
            val channel = raf.channel
            val reader = PlainReader(channel, 4 * 1024 * 1024)
            val archive = newReadArchive(password)
            try {
                Archive.readSetCallbackData(archive, reader)
                Archive.readSetReadCallback<PlainReader>(archive) { _, _ ->
                    reader.pullNextChunk()
                }
                Archive.readSetSeekCallback<PlainReader>(archive) { _, _, offset, whence ->
                    reader.seek(offset, whence)
                }
                Archive.readOpen1(archive)

                var entry = Archive.readNextHeader(archive)
                while (entry != 0L) {
                    val name = ArchiveEntry.pathnameUtf8(entry)
                        ?: ArchiveEntry.pathname(entry)?.let { String(it, StandardCharsets.UTF_8) }
                        ?: "unnamed"
                    if (name == entryPath) {
                        destFile.parentFile?.mkdirs()
                        ParcelFileDescriptor.open(
                            destFile,
                            ParcelFileDescriptor.MODE_CREATE or
                                ParcelFileDescriptor.MODE_TRUNCATE or
                                ParcelFileDescriptor.MODE_READ_WRITE,
                        ).use { pfd -> Archive.readDataIntoFd(archive, pfd.fd) }
                        Archive.readClose(archive)
                        return true
                    }
                    Archive.readDataSkip(archive)
                    entry = Archive.readNextHeader(archive)
                }
                Archive.readClose(archive)
                return false
            } finally {
                Archive.free(archive)
            }
        }
    }

    /** Reads every entry's data payload fully (forcing libarchive to validate checksums
     *  where the format supports it, e.g. Zip CRC32) without writing anything to disk.
     *  Best-effort: if a corrupt entry breaks the underlying stream (common for solid
     *  7z/rar archives, where entries aren't independently seekable), remaining entries
     *  are reported as not-checked rather than silently skipped. */
    fun checkIntegrity(
        sourceUri: Uri,
        password: String? = null,
        isCancelled: () -> Boolean = { false },
        onProgress: (checked: Int, total: Int, currentName: String) -> Unit = { _, _, _ -> },
    ): IntegrityReport {
        // First pass: just get the entry count/names so progress has a denominator.
        val listed = listEntries(sourceUri, password)
        val expectedTotal = (listed as? InspectResult.Success)?.entries?.count { !it.isDirectory } ?: 0

        val sourceFile = openSourceFile(sourceUri)
        val results = mutableListOf<EntryCheckResult>()
        var stoppedEarly = false

        RandomAccessFile(sourceFile, "r").use { raf ->
            val channel = raf.channel
            val discardBuffer = ByteBuffer.allocateDirect(4 * 1024 * 1024)
            val reader = PlainReader(channel, 4 * 1024 * 1024)
            val archive = newReadArchive(password)
            try {
                Archive.readSetCallbackData(archive, reader)
                Archive.readSetReadCallback<PlainReader>(archive) { _, _ ->
                    reader.pullNextChunk()
                }
                Archive.readSetSeekCallback<PlainReader>(archive) { _, _, offset, whence ->
                    reader.seek(offset, whence)
                }
                Archive.readOpen1(archive)

                var entry = Archive.readNextHeader(archive)
                while (entry != 0L) {
                    if (isCancelled()) { stoppedEarly = true; break }
                    val name = ArchiveEntry.pathnameUtf8(entry)
                        ?: ArchiveEntry.pathname(entry)?.let { String(it, StandardCharsets.UTF_8) }
                        ?: "unnamed"
                    val isDirectory = (ArchiveEntry.filetype(entry) and ArchiveEntry.AE_IFMT) == ArchiveEntry.AE_IFDIR

                    if (!isDirectory) {
                        onProgress(results.size, expectedTotal, name)
                        var ok = true
                        var errorMsg: String? = null
                        try {
                            while (true) {
                                discardBuffer.clear()
                                Archive.readData(archive, discardBuffer)
                                discardBuffer.flip()
                                if (!discardBuffer.hasRemaining()) break
                            }
                        } catch (e: Exception) {
                            ok = false
                            errorMsg = e.message ?: "Checksum/data error"
                        }
                        results.add(EntryCheckResult(name, ok, errorMsg))
                    }

                    entry = try {
                        Archive.readNextHeader(archive)
                    } catch (e: Exception) {
                        stoppedEarly = true
                        0L
                    }
                }
                Archive.readClose(archive)
            } catch (e: Exception) {
                stoppedEarly = true
            } finally {
                Archive.free(archive)
            }
        }

        return IntegrityReport(
            totalEntries = maxOf(expectedTotal, results.size),
            checkedEntries = results,
            stoppedEarly = stoppedEarly,
        )
    }
}
