package io.frigview.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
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
        includeAudio: Boolean = true,
    ): Result<String> = withContext(Dispatchers.IO) {
        val finalFile = prepareClipFile(context, site, camera, startSec, endSec, includeAudio)
            ?: return@withContext Result.failure(IllegalStateException("Clip unavailable"))
        try {
            val audioTag = if (includeAudio) "" else "_noaudio"
            val name = "FrigView_${site.name}_${camera}_${stamp()}$audioTag.mp4"
            val cv = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/FrigView")
            }
            val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv)
                ?: return@withContext Result.failure(IllegalStateException("MediaStore insert failed"))
            context.contentResolver.openOutputStream(uri)?.use { out ->
                finalFile.inputStream().use { it.copyTo(out) }
            }
            Result.success(name)
        } finally {
            finalFile.delete()
        }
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
        includeAudio: Boolean = true,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val finalFile = prepareClipFile(context, site, camera, startSec, endSec, includeAudio)
            ?: return@withContext Result.failure(IllegalStateException("Clip unavailable"))
        val dir = File(context.cacheDir, "shared").apply { mkdirs() }
        val audioTag = if (includeAudio) "" else "_noaudio"
        val shareDest = File(dir, "FrigView_${camera}_${stamp()}$audioTag.mp4")
        finalFile.copyTo(shareDest, overwrite = true)
        finalFile.delete()
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", shareDest)
        withContext(Dispatchers.Main) {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "video/mp4"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, "Share clip via").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        Result.success(Unit)
    }

    /**
     * Downloads the Frigate MP4 clip for `[startSec, endSec]`, and when
     * `includeAudio == false`, losslessly strips all audio tracks using
     * Android's native `MediaExtractor` + `MediaMuxer` (zero re-encoding).
     */
    private suspend fun prepareClipFile(
        context: Context,
        site: SiteConfig,
        camera: String,
        startSec: Long,
        endSec: Long,
        includeAudio: Boolean,
    ): File? {
        val s = minOf(startSec, endSec)
        val e = maxOf(startSec, endSec).coerceAtLeast(s + 2)
        val tmpIn = File.createTempFile("frigview_in_", ".mp4", context.cacheDir)
        if (!FrigateApi.download(site, FrigateApi.clipMp4Url(site, camera, s, e), tmpIn)) {
            tmpIn.delete()
            return null
        }
        if (includeAudio) return tmpIn

        val tmpOut = File.createTempFile("frigview_muted_", ".mp4", context.cacheDir)
        return try {
            stripAudioTrack(tmpIn, tmpOut)
            tmpIn.delete()
            tmpOut
        } catch (_: Throwable) {
            // Never hand over a clip with sound when the user asked for none.
            tmpOut.delete()
            tmpIn.delete()
            null
        }
    }

    private fun stripAudioTrack(inputFile: File, outputFile: File) {
        val extractor = MediaExtractor()
        extractor.setDataSource(inputFile.absolutePath)
        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            var videoTrack = -1
            var maxInputSize = 512 * 1024
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) {
                    videoTrack = i
                    if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        maxInputSize = fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceAtLeast(256 * 1024)
                    }
                    break
                }
            }
            if (videoTrack < 0) error("No video track found")
            extractor.selectTrack(videoTrack)
            val dstTrack = muxer.addTrack(extractor.getTrackFormat(videoTrack))
            muxer.start()

            val buffer = ByteBuffer.allocate(maxInputSize)
            val info = MediaCodec.BufferInfo()
            while (true) {
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                info.offset = 0
                info.size = size
                info.presentationTimeUs = extractor.sampleTime
                info.flags = extractor.sampleFlags
                muxer.writeSampleData(dstTrack, buffer, info)
                extractor.advance()
            }
            muxer.stop()
        } finally {
            runCatching { muxer.release() }
            runCatching { extractor.release() }
        }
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
