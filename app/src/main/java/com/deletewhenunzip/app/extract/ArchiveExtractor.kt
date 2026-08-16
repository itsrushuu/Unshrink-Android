package com.deletewhenunzip.app.extract

import android.content.Context
import android.net.Uri
import android.util.Log
import me.zhanghai.android.libarchive.Archive
import me.zhanghai.android.libarchive.ArchiveEntry
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets

data class ExtractProgress(
    val currentEntryName: String,
    val sourceRemainingBytes: Long,
    val sourceTotalBytes: Long,
    val filesExtracted: Int,
)

sealed class ExtractResult {
    data class Success(val filesExtracted: Int) : ExtractResult()
    data object Cancelled : ExtractResult()
    data class Failure(val message: String) : ExtractResult()
}

private class ExtractionCancelledException : IOException("Cancelled")

/**
 * Ultra-Speed Extraction Engine (Nitro v11).
 * Optimized for 20GB+ Game ROMs with Pipelined I/O and Responsive Cancellation.
 */
class ArchiveExtractor(private val context: Context) {

    // Optimized 32MB Direct Buffer for Peak Throughput
    private val writeBuffer = ByteBuffer.allocateDirect(32 * 1024 * 1024)

    fun extract(
        sourceUri: Uri,
        outputFolder: File,
        password: String?,
        deleteSourceOnSuccess: Boolean = true,
        isCancelled: () -> Boolean = { false },
        onProgress: (ExtractProgress) -> Unit,
    ): ExtractResult {
        return try {
            val sourceFile = if (sourceUri.scheme == "file") {
                File(sourceUri.path ?: throw IOException("Invalid file path"))
            } else {
                val resolved = getRealPathFromContentUri(sourceUri)
                if (resolved != null) File(resolved) else {
                    val pfd = context.contentResolver.openFileDescriptor(sourceUri, "r")
                        ?: throw IOException("Could not open source")
                    File("/proc/self/fd/${pfd.fd}")
                }
            }

            checkForInterruptedShift(sourceFile)

            if (!outputFolder.exists()) outputFolder.mkdirs()
            val canonicalOutputBase = outputFolder.canonicalPath + File.separator

            var filesExtracted = 0
            var lastProgressUpdate = 0L
            
            val createdDirs = HashSet<String>().apply { add(outputFolder.path) }

            RandomAccessFile(sourceFile, "rw").use { raf ->
                val extractStartNs = System.nanoTime()
                val totalBytes = sourceFile.length()
                val channel: FileChannel = raf.channel
                
                val window = SlidingSourceWindow(sourceFile, channel, totalBytes = totalBytes, autoShift = true)
                
                val archive = Archive.readNew()
                try {
                    Archive.readSupportFilterAll(archive)
                    Archive.readSupportFormatAll(archive)
                    Archive.readSupportFormatZipStreamable(archive)

                    if (!password.isNullOrEmpty()) {
                        Archive.readAddPassphrase(archive, password.toByteArray(StandardCharsets.UTF_8))
                    }

                    Archive.readSetCallbackData(archive, window)
                    
                    Archive.readSetReadCallback<SlidingSourceWindow>(archive) { _, _ ->
                        if (isCancelled()) null else window.pullNextChunk()
                    }
                    
                    Archive.readSetSeekCallback<SlidingSourceWindow>(archive) { _, _, offset, whence ->
                        window.seek(offset, whence)
                    }
                    
                    Archive.readOpen1(archive)

                    var entry = Archive.readNextHeader(archive)
                    while (entry != 0L) {
                        if (isCancelled()) throw ExtractionCancelledException()

                        val name = ArchiveEntry.pathnameUtf8(entry)
                            ?: ArchiveEntry.pathname(entry)?.let { String(it, StandardCharsets.UTF_8) }
                            ?: "unnamed"
                        
                        val isDirectory = (ArchiveEntry.filetype(entry) and ArchiveEntry.AE_IFMT) == ArchiveEntry.AE_IFDIR
                        
                        val destFile = File(outputFolder, name)
                        if (!destFile.canonicalPath.startsWith(canonicalOutputBase) && destFile.canonicalPath != outputFolder.canonicalPath) {
                            entry = Archive.readNextHeader(archive)
                            continue
                        }

                        if (isDirectory) {
                            if (createdDirs.add(destFile.path)) destFile.mkdirs()
                            Archive.readDataSkip(archive)
                        } else {
                            destFile.parentFile?.let { parent ->
                                if (createdDirs.add(parent.path)) parent.mkdirs()
                            }
                            
                            FileOutputStream(destFile).use { fos ->
                                val outChannel = fos.channel
                                while (true) {
                                    if (isCancelled()) throw ExtractionCancelledException()
                                    
                                    writeBuffer.clear()
                                    try {
                                        Archive.readData(archive, writeBuffer)
                                    } catch (e: Exception) { break }
                                    
                                    writeBuffer.flip()
                                    if (!writeBuffer.hasRemaining()) break
                                    
                                    while (writeBuffer.hasRemaining()) {
                                        outChannel.write(writeBuffer)
                                    }

                                    val now = System.currentTimeMillis()
                                    if (now - lastProgressUpdate > 300) {
                                        onProgress(ExtractProgress(name, window.remainingOnDisk, totalBytes, filesExtracted))
                                        lastProgressUpdate = now
                                    }
                                }
                            }
                            filesExtracted++
                        }
                        
                        entry = Archive.readNextHeader(archive)
                    }
                    Archive.readClose(archive)

                    val totalMs = (System.nanoTime() - extractStartNs) / 1_000_000
                    val throughputMBps = if (totalMs > 0) (totalBytes.toDouble() / (1024 * 1024)) / (totalMs / 1000.0) else 0.0
                    Log.d("ExtractTiming", "v11_throughput=%.1fMB/s".format(throughputMBps))
                } finally {
                    Archive.free(archive)
                }
            }

            if (deleteSourceOnSuccess && sourceFile.exists()) {
                if (!sourceFile.delete()) try { context.contentResolver.delete(sourceUri, null, null) } catch (e: Exception) {}
            }
            
            ExtractResult.Success(filesExtracted)
        } catch (e: ExtractionCancelledException) {
            ExtractResult.Cancelled
        } catch (e: Exception) {
            ExtractResult.Failure(e.message ?: "Extraction failed.")
        }
    }

    private fun getRealPathFromContentUri(contentUri: Uri): String? {
        val projection = arrayOf(android.provider.MediaStore.MediaColumns.DATA)
        return try {
            context.contentResolver.query(contentUri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (e: Exception) { null }
    }
}
