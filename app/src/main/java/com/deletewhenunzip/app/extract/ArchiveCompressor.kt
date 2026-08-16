package com.deletewhenunzip.app.extract

import android.os.ParcelFileDescriptor
import android.util.Log
import me.zhanghai.android.libarchive.Archive
import me.zhanghai.android.libarchive.ArchiveEntry
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private class CompressionCancelledException : Exception("Cancelled")

/**
 * Universal Compression Engine (Optimized v9).
 * Fixed: Restored high-speed Java ZIP for maximum Android compatibility and speed.
 */
class ArchiveCompressor {

    private var totalBytesToProcess = 0L
    private var bytesProcessed = 0L
    private var filesWritten = 0
    private var lastProgressUpdateNs = 0L
    
    // Nitro Buffers
    private val zipBuffer = ByteArray(16 * 1024 * 1024)
    private val libArchiveBuffer = ByteBuffer.allocateDirect(16 * 1024 * 1024)

    var lastError: Throwable? = null
        private set

    fun compress(
        files: List<File>,
        outputFile: File,
        format: String,
        isCancelled: () -> Boolean = { false },
        onProgress: (ExtractProgress) -> Unit
    ): Boolean {
        val startNs = System.nanoTime()
        totalBytesToProcess = calculateTotalSize(files)
        bytesProcessed = 0L
        filesWritten = 0
        lastProgressUpdateNs = 0L
        lastError = null

        val tempFile = File(outputFile.parentFile, "${outputFile.name}.part")
        tempFile.delete() 

        val success = try {
            when (format.lowercase()) {
                "7z", "tar" -> compressLibArchive(files, tempFile, format, isCancelled, onProgress)
                else -> compressZipJava(files, tempFile, isCancelled, onProgress)
            }
            true
        } catch (e: CompressionCancelledException) {
            false
        } catch (e: Exception) {
            lastError = e
            false
        }

        val totalMs = (System.nanoTime() - startNs) / 1_000_000
        val throughputMBps = if (totalMs > 0) (bytesProcessed.toDouble() / (1024 * 1024)) / (totalMs / 1000.0) else 0.0
        Log.d("CompressTiming", "format=$format throughput=%.1fMB/s".format(throughputMBps))

        if (success) {
            if (outputFile.exists()) outputFile.delete()
            val renamed = tempFile.renameTo(outputFile)
            if (!renamed) {
                lastError = java.io.IOException("Could not move finished archive into place")
                tempFile.delete()
            }
            return renamed
        }

        tempFile.delete()
        return false
    }

    private fun shouldEmitProgress(): Boolean {
        val now = System.nanoTime()
        if (now - lastProgressUpdateNs < 250_000_000L) return false 
        lastProgressUpdateNs = now
        return true
    }

    private fun compressZipJava(
        files: List<File>,
        tempFile: File,
        isCancelled: () -> Boolean,
        onProgress: (ExtractProgress) -> Unit
    ) {
        ZipOutputStream(BufferedOutputStream(FileOutputStream(tempFile), 16 * 1024 * 1024)).use { zos ->
            zos.setLevel(1) // Level 1 = Lightning Speed
            files.forEach { file ->
                addToZip(zos, file, "", isCancelled) { name ->
                    onProgress(ExtractProgress(name, totalBytesToProcess - bytesProcessed, totalBytesToProcess, filesWritten))
                }
            }
        }
    }

    private fun compressLibArchive(
        files: List<File>,
        tempFile: File,
        format: String,
        isCancelled: () -> Boolean,
        onProgress: (ExtractProgress) -> Unit
    ) {
        val archive = Archive.writeNew()
        try {
            when (format.lowercase()) {
                "7z" -> {
                    Archive.writeSetFormat7zip(archive)
                    // Plain LZMA at libarchive's default (unconfigured) settings is
                    // single-threaded and CPU-heavy -- libarchive's 7z writer has no
                    // multi-threading support at all (see libarchive/libarchive#2808,
                    // still open). zstd as the in-container compression method is
                    // still a standard, valid .7z file, but is algorithmically much
                    // faster than default LZMA even single-threaded, and DOES support
                    // a real "threads" option elsewhere in libarchive -- try it with a
                    // safe fallback chain since I can't verify on-device whether the
                    // threads option is honored in this specific (7z-container) context
                    // versus only for standalone zstd streams.
                    val optionAttempts = listOf(
                        "7zip:compression=zstd,compression-level=3,threads=0",
                        "7zip:compression=zstd,compression-level=3",
                        "7zip:compression-level=1"
                    )
                    for (opts in optionAttempts) {
                        try {
                            Archive.writeSetOptions(archive, opts.toByteArray(StandardCharsets.UTF_8))
                            break
                        } catch (e: Exception) {
                            // This exact option combination isn't supported by this
                            // libarchive build -- fall through and try the next,
                            // least-aggressive option. Falling all the way through
                            // just leaves the writer at its (slow but always valid)
                            // default LZMA behavior.
                        }
                    }
                }
                "tar" -> Archive.writeSetFormatPaxRestricted(archive)
            }

            ParcelFileDescriptor.open(
                tempFile,
                ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE
            ).use { pfd ->
                Archive.writeOpenFd(archive, pfd.fd)
                files.forEach { file ->
                    addFileToLibArchive(archive, file, "", isCancelled) { name ->
                        onProgress(ExtractProgress(name, totalBytesToProcess - bytesProcessed, totalBytesToProcess, filesWritten))
                    }
                }
                // writeClose() is a single blocking native call with no cancellation
                // hook -- if the writer buffered internally, the real compression work
                // can happen here, uninterruptibly. Say so honestly rather than let
                // Cancel silently appear to do nothing.
                onProgress(ExtractProgress("Finalizing archive (cannot cancel during this step)", 0, totalBytesToProcess, filesWritten))
                Archive.writeClose(archive)
            }
        } finally {
            Archive.free(archive)
        }
    }

    private fun addFileToLibArchive(
        archive: Long,
        file: File,
        parentPath: String,
        isCancelled: () -> Boolean,
        onUpdate: (String) -> Unit
    ) {
        if (isCancelled()) throw CompressionCancelledException()
        val entryName = if (parentPath.isEmpty()) file.name else "$parentPath/${file.name}"

        val entry = ArchiveEntry.new2(archive)
        try {
            ArchiveEntry.setPathname(entry, entryName.toByteArray(StandardCharsets.UTF_8))
            ArchiveEntry.setFiletype(entry, if (file.isDirectory) ArchiveEntry.AE_IFDIR else ArchiveEntry.AE_IFREG)
            ArchiveEntry.setSize(entry, if (file.isFile) file.length() else 0L)
            ArchiveEntry.setPerm(entry, 0x1ED)

            Archive.writeHeader(archive, entry)

            if (file.isFile) {
                FileInputStream(file).use { fis ->
                    val channel = fis.channel
                    while (true) {
                        if (isCancelled()) throw CompressionCancelledException()
                        libArchiveBuffer.clear()
                        val read = channel.read(libArchiveBuffer)
                        if (read <= 0) break
                        libArchiveBuffer.flip()
                        Archive.writeData(archive, libArchiveBuffer)
                        bytesProcessed += read
                        if (shouldEmitProgress()) onUpdate(file.name)
                    }
                }
                filesWritten++
                onUpdate(file.name)
            } else if (file.isDirectory) {
                file.listFiles()?.forEach { child ->
                    addFileToLibArchive(archive, child, entryName, isCancelled, onUpdate)
                }
            }
        } finally {
            ArchiveEntry.free(entry)
        }
    }

    private fun addToZip(zos: ZipOutputStream, file: File, parentPath: String, isCancelled: () -> Boolean, onUpdate: (String) -> Unit) {
        if (isCancelled()) throw CompressionCancelledException()
        val entryName = if (parentPath.isEmpty()) file.name else "$parentPath/${file.name}"
        if (file.isDirectory) {
            zos.putNextEntry(ZipEntry("$entryName/"))
            zos.closeEntry()
            file.listFiles()?.forEach { child -> addToZip(zos, child, entryName, isCancelled, onUpdate) }
        } else {
            zos.putNextEntry(ZipEntry(entryName))
            FileInputStream(file).use { fis ->
                var len: Int
                while (fis.read(zipBuffer).also { len = it } > 0) {
                    if (isCancelled()) throw CompressionCancelledException()
                    zos.write(zipBuffer, 0, len)
                    bytesProcessed += len
                    if (shouldEmitProgress()) onUpdate(file.name)
                }
            }
            zos.closeEntry()
            filesWritten++
            onUpdate(file.name)
        }
    }

    private fun calculateTotalSize(files: List<File>): Long {
        var total = 0L
        files.forEach { file ->
            if (file.isDirectory) total += calculateTotalSize(file.listFiles()?.toList() ?: emptyList())
            else total += file.length()
        }
        return total
    }
}
