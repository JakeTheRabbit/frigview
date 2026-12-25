package io.frigview.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object MediaSaver {
    private fun stamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    suspend fun saveSnapshotToGallery(context: Context, site: SiteConfig, camera: String): Result<String> =
        withContext(Dispatchers.IO) {
            val bytes = FrigateApi.fetchBytes(site, FrigateApi.latestSnapshotUrl(site, camera))
                ?: return@withContext Result.failure(IllegalStateException("Snapshot unavailable"))
            val name = "FrigView_${site.name}_${camera}_${stamp()}.jpg"
            val cv = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/FrigView")
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)
                ?: return@withContext Result.failure(IllegalStateException("MediaStore insert failed"))
            context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            Result.success(name)
        }

    suspend fun saveClipToGallery(
        context: Context,
        site: SiteConfig,
        camera: String,
        startSec: Long,
        endSec: Long,
    ): Result<String> = withContext(Dispatchers.IO) {
        val bytes = FrigateApi.fetchBytes(site, FrigateApi.clipMp4Url(site, camera, startSec, endSec))
            ?: return@withContext Result.failure(IllegalStateException("Clip unavailable"))
        val name = "FrigView_${site.name}_${camera}_${stamp()}.mp4"
        val cv = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/FrigView")
        }
        val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv)
            ?: return@withContext Result.failure(IllegalStateException("MediaStore insert failed"))
        context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
        Result.success(name)
    }

    suspend fun shareSnapshot(context: Context, site: SiteConfig, camera: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            val bytes = FrigateApi.fetchBytes(site, FrigateApi.latestSnapshotUrl(site, camera))
                ?: return@withContext Result.failure(IllegalStateException("Snapshot unavailable"))
            shareFileBytes(context, "FrigView_${camera}_${stamp()}.jpg", "image/jpeg", bytes)
            Result.success(Unit)
        }

    suspend fun shareClip(
        context: Context,
        site: SiteConfig,
        camera: String,
        startSec: Long,
        endSec: Long,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val bytes = FrigateApi.fetchBytes(site, FrigateApi.clipMp4Url(site, camera, startSec, endSec))
            ?: return@withContext Result.failure(IllegalStateException("Clip unavailable"))
        shareFileBytes(context, "FrigView_${camera}_${stamp()}.mp4", "video/mp4", bytes)
        Result.success(Unit)
    }

    private suspend fun shareFileBytes(context: Context, fileName: String, mimeType: String, bytes: ByteArray) {
        val dir = File(context.cacheDir, "shared").apply { mkdirs() }
        val file = File(dir, fileName)
        file.writeBytes(bytes)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        withContext(Dispatchers.Main) {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, "Share via").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
