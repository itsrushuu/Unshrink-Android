package com.deletewhenunzip.app.extract

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets

/**
 * Thrown when evidence of an interrupted shift is found.
 */
class InterruptedShiftException(message: String) : IOException(message)

private fun markerFile(sourceFile: File): File =
    File(sourceFile.parentFile, ".${sourceFile.name}.dwu-shift")

@Throws(IOException::class)
internal fun checkForInterruptedShift(sourceFile: File) {
    val marker = markerFile(sourceFile)
    if (!marker.exists()) return

    val recordedOriginalLength = marker.readText(StandardCharsets.UTF_8).trim().toLongOrNull()
    val stillFullLength = recordedOriginalLength != null && sourceFile.length() >= recordedOriginalLength

    if (recordedOriginalLength == null || stillFullLength) {
        throw InterruptedShiftException(
            "This archive was interrupted during a previous attempt and is corrupted. Please get a fresh copy."
        )
    }
    marker.delete()
}

/**
 * Physically moves [dropBytes] from the front of the file.
 * NITRO VERSION: 128MB massive buffer for ultra-speed sequential writes.
 */
internal fun shiftAndTruncateFront(sourceFile: File, channel: FileChannel, dropBytes: Long, scratch: ByteBuffer) {
    if (dropBytes <= 0) return
    val total = channel.size()

    val marker = markerFile(sourceFile)
    marker.writeText(total.toString(), StandardCharsets.UTF_8)

    var readPos = dropBytes
    var writePos = 0L
    while (readPos < total) {
        scratch.clear()
        val bytesRead = channel.read(scratch, readPos)
        if (bytesRead <= 0) break
        scratch.flip()
        readPos += bytesRead
        while (scratch.hasRemaining()) {
            writePos += channel.write(scratch, writePos)
        }
    }
    
    // Durable sync before truncation. Skipping metadata sync for raw speed.
    channel.force(false)
    channel.truncate(writePos)
    channel.force(false)

    marker.delete()
}

/**
 * NITRO SLIDING WINDOW (v10): Optimized for Linear I/O Scaling.
 * Prevents quadratic I/O blowup on large 8GB+ files.
 */
internal class SlidingSourceWindow(
    private val sourceFile: File,
    private val channel: FileChannel,
    totalBytes: Long,
    private val autoShift: Boolean = true,
    // 32MB read buffer: Balanced for mobile flash.
    private val readBufferSize: Int = 32 * 1024 * 1024,
    private val shiftThresholdFloor: Long = 512L * 1024 * 1024, // Min 512MB shift
    private val safetyMarginCeiling: Long = 128L * 1024 * 1024,
    private val safetyMarginFloor: Long = 1L * 1024 * 1024
) {
    private var physicalOffset = 0L
    private var droppedTotal = 0L
    private var sequentialReadHead = 0L
    
    private val readBuffer = ByteBuffer.allocateDirect(readBufferSize)
    // 128MB scratch buffer for massive disk bursts.
    private val shiftScratch = ByteBuffer.allocateDirect(128 * 1024 * 1024)

    /**
     * LINEAR SCALING MATH: 
     * We divide the archive into ~6 logical segments.
     * This keeps the total redundant write overhead fixed at roughly 3x the file size.
     */
    private val shiftThresholdBytes: Long = maxOf(shiftThresholdFloor, totalBytes / 6)
    
    private val safetyMarginBytes: Long =
        minOf(safetyMarginCeiling, maxOf(safetyMarginFloor, totalBytes / 100))

    val remainingOnDisk: Long get() = try { channel.size() - physicalOffset } catch (e: Exception) { 0L }

    fun seek(offset: Long, whence: Int): Long {
        val currentSize = try { channel.size() } catch (e: Exception) { 0L }
        val logicalSize = currentSize + droppedTotal
        
        val newLogicalPos = when (whence) {
            0 -> offset // SEEK_SET
            1 -> droppedTotal + physicalOffset + offset // SEEK_CUR
            2 -> logicalSize + offset // SEEK_END
            else -> return -1
        }
        
        if (newLogicalPos < droppedTotal) return -1
        
        physicalOffset = newLogicalPos - droppedTotal
        return newLogicalPos
    }

    fun pullNextChunk(): ByteBuffer? {
        readBuffer.clear()
        val n = try { channel.read(readBuffer, physicalOffset) } catch (e: Exception) { -1 }
        if (n <= 0) return null
        
        readBuffer.flip()
        val bytesRead = n.toLong()
        
        val logicalPos = droppedTotal + physicalOffset
        physicalOffset += bytesRead
        
        if (autoShift && logicalPos + bytesRead > sequentialReadHead) {
            sequentialReadHead = logicalPos + bytesRead
            checkShift()
        }
        
        return readBuffer
    }

    private fun checkShift() {
        if (!autoShift || physicalOffset < shiftThresholdBytes) return
        val totalOnDisk = try { channel.size() } catch (e: Exception) { 0L }
        if (totalOnDisk > (physicalOffset + safetyMarginBytes)) {
            val amountToDrop = physicalOffset
            shiftAndTruncateFront(sourceFile, channel, amountToDrop, shiftScratch)
            droppedTotal += amountToDrop
            physicalOffset = 0L
        }
    }
}
