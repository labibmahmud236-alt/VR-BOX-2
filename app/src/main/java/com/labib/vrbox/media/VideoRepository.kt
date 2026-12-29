package com.labib.vrbox.media

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import java.io.File

data class VideoItem(
    val id: Long,
    val uri: Uri,
    val name: String,
    val folder: String,
    val path: String?,
    val durationMs: Long,
    val sizeBytes: Long,
    val dateModifiedSec: Long,
    val width: Int,
    val height: Int
) {
    val durationText: String get() {
        val s = durationMs / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60)
        else "%d:%02d".format(s / 60, s % 60)
    }
}

data class FolderItem(val name: String, val path: String, val count: Int)

enum class VideoSort { NAME, DATE_NEW, DATE_OLD, DURATION, SIZE }

/**
 * Local video library via MediaStore (covers Downloads and every indexed
 * folder). With all-files access, direct file deletion also works, which
 * keeps the in-VR delete flow free of system dialogs.
 */
class VideoRepository(private val context: Context) {

    fun allVideos(): List<VideoItem> {
        val collection = if (Build.VERSION.SDK_INT >= 29)
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Video.Media.DATA,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DATE_MODIFIED,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT
        )
        val out = ArrayList<VideoItem>()
        try {
            context.contentResolver.query(
                collection, projection, null, null,
                MediaStore.Video.Media.DATE_MODIFIED + " DESC"
            )?.use { c ->
                val idI = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameI = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val bucketI = c.getColumnIndex(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
                val dataI = c.getColumnIndex(MediaStore.Video.Media.DATA)
                val durI = c.getColumnIndex(MediaStore.Video.Media.DURATION)
                val sizeI = c.getColumnIndex(MediaStore.Video.Media.SIZE)
                val dateI = c.getColumnIndex(MediaStore.Video.Media.DATE_MODIFIED)
                val wI = c.getColumnIndex(MediaStore.Video.Media.WIDTH)
                val hI = c.getColumnIndex(MediaStore.Video.Media.HEIGHT)
                while (c.moveToNext()) {
                    val id = c.getLong(idI)
                    out += VideoItem(
                        id = id,
                        uri = ContentUris.withAppendedId(collection, id),
                        name = c.getString(nameI) ?: "video",
                        folder = if (bucketI >= 0) c.getString(bucketI) ?: "Videos" else "Videos",
                        path = if (dataI >= 0) c.getString(dataI) else null,
                        durationMs = if (durI >= 0) c.getLong(durI) else 0,
                        sizeBytes = if (sizeI >= 0) c.getLong(sizeI) else 0,
                        dateModifiedSec = if (dateI >= 0) c.getLong(dateI) else 0,
                        width = if (wI >= 0) c.getInt(wI) else 0,
                        height = if (hI >= 0) c.getInt(hI) else 0
                    )
                }
            }
        } catch (e: SecurityException) {
            // No permission yet: empty library, setup screen explains.
        }
        // Downloads files that MediaStore has not indexed yet (all-files access only)
        if (hasAllFilesAccess()) {
            val known = out.mapNotNull { it.path }.toHashSet()
            val downloads = Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS)
            downloads?.listFiles()?.forEach { f ->
                if (f.isFile && f.extension.lowercase() in VIDEO_EXTS && f.absolutePath !in known) {
                    out += VideoItem(
                        id = -f.absolutePath.hashCode().toLong(),
                        uri = Uri.fromFile(f),
                        name = f.name, folder = "Download", path = f.absolutePath,
                        durationMs = probeDuration(f), sizeBytes = f.length(),
                        dateModifiedSec = f.lastModified() / 1000, width = 0, height = 0
                    )
                }
            }
        }
        return out
    }

    private fun probeDuration(f: File): Long = try {
        val r = android.media.MediaMetadataRetriever()
        r.setDataSource(f.absolutePath)
        val d = r.extractMetadata(
            android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
        r.release(); d
    } catch (_: Exception) { 0 }

    fun folders(videos: List<VideoItem>): List<FolderItem> =
        videos.groupBy { it.folder }
            .map { (name, list) -> FolderItem(name, name, list.size) }
            .sortedBy { it.name.lowercase() }

    fun thumbnail(item: VideoItem, w: Int = 320, h: Int = 180): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 29 && item.id > 0) {
            context.contentResolver.loadThumbnail(item.uri, Size(w, h), null)
        } else {
            @Suppress("DEPRECATION")
            MediaStore.Video.Thumbnails.getThumbnail(
                context.contentResolver, item.id,
                MediaStore.Video.Thumbnails.MINI_KIND, null)
        }
    } catch (_: Exception) { null }

    fun hasAllFilesAccess(): Boolean =
        Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()

    /**
     * Delete a video. Returns true if deleted with no system dialog
     * (all-files access or legacy storage). Returns false when the caller
     * must ask the system (MediaStore.createDeleteRequest on API 30+).
     */
    fun delete(item: VideoItem): Boolean {
        val path = item.path
        if (path != null && hasAllFilesAccess()) {
            val f = File(path)
            if (f.exists() && f.delete()) {
                if (item.id > 0) {
                    try { context.contentResolver.delete(item.uri, null, null) } catch (_: Exception) {}
                }
                return true
            }
        }
        return try {
            context.contentResolver.delete(item.uri, null, null) > 0
        } catch (_: Exception) { false }
    }

    companion object {
        val VIDEO_EXTS = setOf("mp4", "mkv", "webm", "mov", "avi", "3gp", "m4v", "ts")
        fun sort(videos: List<VideoItem>, sort: VideoSort): List<VideoItem> = when (sort) {
            VideoSort.NAME -> videos.sortedBy { it.name.lowercase() }
            VideoSort.DATE_NEW -> videos.sortedByDescending { it.dateModifiedSec }
            VideoSort.DATE_OLD -> videos.sortedBy { it.dateModifiedSec }
            VideoSort.DURATION -> videos.sortedByDescending { it.durationMs }
            VideoSort.SIZE -> videos.sortedByDescending { it.sizeBytes }
        }
    }
}
