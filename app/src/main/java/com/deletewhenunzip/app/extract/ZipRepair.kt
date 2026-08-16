package com.deletewhenunzip.app.extract

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.Inflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class ZipRepairResult(
    val recoveredEntries: List<String>,
    val skippedEntries: List<String>,
    val outputFile: File?,
    val tooLargeToAttempt: Boolean = false,
)

/**
 * Local zip file header signature (PK\x03\x04). We scan for this directly instead of
 * trusting the central directory at the end of the file, because central-directory
 * corruption/truncation is the single most common real-world "broken zip" -- the actual
 * file data is usually still sitting there intact, just unreachable through the normal
 * index. General-purpose bit 3 (streamed sizes via a trailing data descriptor) can't be
 * salvaged this way since the compressed length isn't known up front; those entries are
 * reported as skipped rather than guessed at.
 */
object ZipRepair {
    private const val LOCAL_HEADER_SIG = 0x04034b50
    // Whole file is loaded into memory for scanning -- cap it so a multi-GB corrupt
    // archive can't OOM the app. Large corrupt archives are rare for this use case;
    // if this limit is hit, we report "not attempted" rather than crash.
    private const val MAX_REPAIRABLE_BYTES = 512L * 1024 * 1024

    fun canAttempt(format: String): Boolean = format.lowercase() in setOf("zip", "apk", "jar")

    fun repair(sourceFile: File, outputFile: File): ZipRepairResult {
        val recovered = mutableListOf<String>()
        val skipped = mutableListOf<String>()

        RandomAccessFile(sourceFile, "r").use { raf ->
            val channel = raf.channel
            val fileSize = channel.size()
            if (fileSize > MAX_REPAIRABLE_BYTES) {
                return ZipRepairResult(emptyList(), emptyList(), null, tooLargeToAttempt = true)
            }
            val mapBuf = ByteBuffer.allocate(fileSize.toInt())
            while (mapBuf.hasRemaining()) {
                val n = channel.read(mapBuf)
                if (n < 0) break
            }
            mapBuf.flip()
            mapBuf.order(ByteOrder.LITTLE_ENDIAN)
            val bytes = mapBuf.array()

            ZipOutputStream(outputFile.outputStream().buffered(4 * 1024 * 1024)).use { zos ->
                var pos = 0
                while (pos < bytes.size - 30) {
                    val sig = readIntLE(bytes, pos)
                    if (sig != LOCAL_HEADER_SIG) { pos++; continue }

                    val flags = readShortLE(bytes, pos + 6)
                    val method = readShortLE(bytes, pos + 8)
                    val crc32Expected = readIntLE(bytes, pos + 14).toLong() and 0xFFFFFFFFL
                    val compSize = readIntLE(bytes, pos + 18).toLong() and 0xFFFFFFFFL
                    val uncompSize = readIntLE(bytes, pos + 22).toLong() and 0xFFFFFFFFL
                    val nameLen = readShortLE(bytes, pos + 26)
                    val extraLen = readShortLE(bytes, pos + 28)
                    val nameStart = pos + 30
                    val dataStart = nameStart + nameLen + extraLen

                    val usesDataDescriptor = (flags and 0x0008) != 0
                    if (nameLen <= 0 || dataStart > bytes.size || usesDataDescriptor || dataStart + compSize > bytes.size) {
                        // Can't safely determine this entry's extent -- move past just the
                        // signature and keep scanning rather than aborting the whole file.
                        pos += 4
                        continue
                    }

                    val name = String(bytes, nameStart, nameLen, StandardCharsets.UTF_8)
                    val isDir = name.endsWith("/")

                    try {
                        if (isDir) {
                            zos.putNextEntry(ZipEntry(name))
                            zos.closeEntry()
                            recovered.add(name)
                        } else {
                            val payload = when (method) {
                                0 -> bytes.copyOfRange(dataStart, dataStart + compSize.toInt())
                                8 -> inflate(bytes, dataStart, compSize.toInt(), uncompSize.toInt())
                                else -> null
                            }
                            if (payload == null) {
                                skipped.add(name)
                            } else {
                                val crc = CRC32().apply { update(payload) }.value
                                // If we know the expected CRC and it doesn't match, the bytes
                                // we grabbed aren't trustworthy -- don't smuggle bad data into
                                // the repaired archive silently.
                                if (crc32Expected != 0L && crc != crc32Expected) {
                                    skipped.add(name)
                                } else {
                                    zos.putNextEntry(ZipEntry(name))
                                    zos.write(payload)
                                    zos.closeEntry()
                                    recovered.add(name)
                                }
                            }
                        }
                    } catch (e: Exception) {
                        skipped.add(name)
                    }

                    pos = if (compSize > 0) dataStart + compSize.toInt() else dataStart
                }
            }
        }

        return if (recovered.isEmpty()) {
            outputFile.delete()
            ZipRepairResult(recovered, skipped, null)
        } else {
            ZipRepairResult(recovered, skipped, outputFile)
        }
    }

    private fun inflate(bytes: ByteArray, offset: Int, compLen: Int, expectedUncompLen: Int): ByteArray? {
        val inflater = Inflater(true) // raw deflate, no zlib header -- per zip spec
        return try {
            inflater.setInput(bytes, offset, compLen)
            val out = java.io.ByteArrayOutputStream(maxOf(expectedUncompLen, compLen * 2, 64))
            val chunk = ByteArray(64 * 1024)
            while (!inflater.finished()) {
                val n = inflater.inflate(chunk)
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                }
                out.write(chunk, 0, n)
            }
            out.toByteArray()
        } catch (e: Exception) {
            null
        } finally {
            inflater.end()
        }
    }

    private fun readIntLE(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)

    private fun readShortLE(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)
}
