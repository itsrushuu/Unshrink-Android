package com.deletewhenunzip.app.data

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

data class StorageStats(
    val totalBytes: Long,
    val availableBytes: Long,
    val usedBytes: Long,
    val usedPercentage: Float
)

data class FileItem(
    val file: File,
    val isDirectory: Boolean,
    val size: Long,
    val lastModified: Long
)

enum class FileCategory { ALL, IMAGES, VIDEOS, APK, ARCHIVES, LARGE, RECENT, DOCUMENTS, OTHERS }

data class TrackedFiles(
    val categories: Map<FileCategory, List<FileItem>>
)

object ArchiveFormats {
    val extensions = setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "iso", "apk", "bin", "cue", "img", "7zip")
    fun isArchive(name: String): Boolean {
        val ext = name.substringAfterLast(".", "").lowercase()
        return extensions.contains(ext)
    }
}

class StorageProvider(private val context: Context) {

    fun getInternalStorageStats(): StorageStats {
        val path = Environment.getExternalStorageDirectory()
        val stat = StatFs(path.path)
        val blockSize = stat.blockSizeLong
        val totalBlocks = stat.blockCountLong
        val availableBlocks = stat.availableBlocksLong

        val total = totalBlocks * blockSize
        val available = availableBlocks * blockSize
        val used = total - available
        val percentage = if (total > 0) used.toFloat() / total.toFloat() else 0f

        return StorageStats(total, available, used, percentage)
    }

    fun listFiles(directory: File, showHidden: Boolean = true): List<FileItem> {
        val rawEntries = try {
            directory.listFiles()
        } catch (e: Exception) {
            Log.w("StorageProvider", "listFiles() threw for ${directory.absolutePath}: ${e.message}")
            null
        }
        if (rawEntries == null) {
            // Genuinely couldn't access the directory (permission issue, not a real
            // directory, I/O error) -- distinct from "directory is actually empty",
            // but File.listFiles() collapses both to null, so at least log it.
            Log.w("StorageProvider", "listFiles() returned null for ${directory.absolutePath} -- likely an access issue, not necessarily an empty folder")
            return emptyList()
        }
        return rawEntries
            .filter { showHidden || !it.name.startsWith(".") }
            .mapNotNull { file ->
                // Previously one file throwing here (e.g. a screenshot mid-write by
                // another app, or deleted in a race between listing and stat-ing it)
                // silently emptied the WHOLE folder's results. Now only that one
                // entry is skipped and the rest of the folder still shows correctly.
                try {
                    toFileItem(file)
                } catch (e: Exception) {
                    Log.w("StorageProvider", "Skipping unreadable entry ${file.name}: ${e.message}")
                    null
                }
            }
            .sortedWith(
                compareByDescending<FileItem> { it.isDirectory }
                    .thenBy { it.file.name.lowercase() }
            )
    }

    private fun toFileItem(file: File) = FileItem(
        file = file,
        isDirectory = file.isDirectory,
        size = if (file.isFile) file.length() else 0L,
        lastModified = file.lastModified()
    )

    /**
     * OPTIMIZED HYBRID SCANNER:
     * 1. Uses MediaStore for 90% of files (Instant).
     * 2. Targeted deep walk for common "un-indexed" folders like Downloads.
     * 3. Skips deep Android/data system folders which cause massive slowdowns.
     */
    fun trackAllFiles(): TrackedFiles {
        val categories = mutableMapOf<FileCategory, MutableList<FileItem>>()
        FileCategory.entries.forEach { categories[it] = mutableListOf() }
        
        val oneWeekAgo = System.currentTimeMillis() - (7 * 24 * 60 * 60 * 1000L)
        val largeThreshold = 100 * 1024 * 1024L
        val foundPaths = mutableSetOf<String>()

        // Step 1: MediaStore Query (Fast & Indexed)
        queryMediaStore(categories, foundPaths, oneWeekAgo, largeThreshold)

        // Step 2: Targeted Deep Walk (Focused on user folders)
        // We only deep-walk folders where users usually put archives/ROMs.
        val targetFolders = listOf(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
            File(Environment.getExternalStorageDirectory(), "Games"),
            File(Environment.getExternalStorageDirectory(), "ROMs")
        )

        targetFolders.forEach { folder ->
            if (folder.exists()) {
                folder.walkTopDown()
                    .maxDepth(10)
                    .onEnter { !it.name.startsWith(".") && it.name != "Android" }
                    .asSequence()
                    .filter { it.isFile }
                    .forEach { file ->
                        if (foundPaths.add(file.absolutePath)) {
                            categorizeFile(toFileItem(file), categories, oneWeekAgo, largeThreshold)
                        }
                    }
            }
        }

        return TrackedFiles(categories.mapValues { it.value.sortedByDescending { f -> f.lastModified } })
    }

    /** Same rules as the walk below, exposed for callers that already know exactly
     *  what changed (a paste, rename, new file) and want to patch the cached index
     *  directly instead of paying for a full device rescan. */
    fun categoriesFor(item: FileItem): Set<FileCategory> {
        if (item.isDirectory) return emptySet()
        val oneWeekAgo = System.currentTimeMillis() - (7 * 24 * 60 * 60 * 1000L)
        val largeThreshold = 100 * 1024 * 1024L
        val name = item.file.name.lowercase()
        val result = mutableSetOf<FileCategory>()
        if (item.lastModified > oneWeekAgo) result.add(FileCategory.RECENT)
        if (item.size > largeThreshold) result.add(FileCategory.LARGE)
        when {
            name.endsWith(".jpg") || name.endsWith(".png") || name.endsWith(".webp") || name.endsWith(".jpeg") -> result.add(FileCategory.IMAGES)
            name.endsWith(".mp4") || name.endsWith(".mkv") || name.endsWith(".avi") -> result.add(FileCategory.VIDEOS)
            name.endsWith(".apk") -> result.add(FileCategory.APK)
            ArchiveFormats.isArchive(name) -> result.add(FileCategory.ARCHIVES)
            name.endsWith(".pdf") || name.endsWith(".doc") || name.endsWith(".docx") || name.endsWith(".txt") -> result.add(FileCategory.DOCUMENTS)
            else -> result.add(FileCategory.OTHERS)
        }
        return result
    }

    private fun categorizeFile(item: FileItem, categories: MutableMap<FileCategory, MutableList<FileItem>>, oneWeekAgo: Long, largeThreshold: Long) {
        val name = item.file.name.lowercase()
        if (item.lastModified > oneWeekAgo) categories[FileCategory.RECENT]?.add(item)
        if (item.size > largeThreshold) categories[FileCategory.LARGE]?.add(item)

        when {
            name.endsWith(".jpg") || name.endsWith(".png") || name.endsWith(".webp") || name.endsWith(".jpeg") -> categories[FileCategory.IMAGES]?.add(item)
            name.endsWith(".mp4") || name.endsWith(".mkv") || name.endsWith(".avi") -> categories[FileCategory.VIDEOS]?.add(item)
            name.endsWith(".apk") -> categories[FileCategory.APK]?.add(item)
            ArchiveFormats.isArchive(name) -> categories[FileCategory.ARCHIVES]?.add(item)
            name.endsWith(".pdf") || name.endsWith(".doc") || name.endsWith(".docx") || name.endsWith(".txt") -> categories[FileCategory.DOCUMENTS]?.add(item)
            else -> categories[FileCategory.OTHERS]?.add(item)
        }
    }

    private fun queryMediaStore(categories: MutableMap<FileCategory, MutableList<FileItem>>, foundPaths: MutableSet<String>, oneWeekAgo: Long, largeThreshold: Long) {
        val uri = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED)
        context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
            val dataIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATA)
            val sizeIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val dateIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
            while (cursor.moveToNext()) {
                val path = cursor.getString(dataIdx) ?: continue
                if (foundPaths.add(path)) {
                    val file = File(path)
                    val item = FileItem(file, false, cursor.getLong(sizeIdx), cursor.getLong(dateIdx) * 1000L)
                    categorizeFile(item, categories, oneWeekAgo, largeThreshold)
                }
            }
        }
    }

    @Throws(IOException::class)
    fun copyFile(source: File, dest: File) {
        if (source.isDirectory) {
            if (!dest.exists()) dest.mkdirs()
            source.list()?.forEach { child -> copyFile(File(source, child), File(dest, child)) }
        } else {
            FileInputStream(source).use { input ->
                FileOutputStream(dest).use { output ->
                    input.channel.transferTo(0, input.channel.size(), output.channel)
                }
            }
        }
    }

    fun moveFile(source: File, dest: File): Boolean {
        return if (source.renameTo(dest)) true
        else {
            try {
                copyFile(source, dest)
                source.deleteRecursively()
                true
            } catch (e: Exception) { false }
        }
    }

    fun getMimeType(file: File): String {
        val extension = file.extension.lowercase()
        return android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
    }
}
