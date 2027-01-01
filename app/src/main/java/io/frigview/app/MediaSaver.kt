package io.frigview.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Each function returns what to tell the user, or null when a share sheet says enough. */
object MediaSaver {
    private const val NO_PHOTO = "Couldn't get a photo from Frigate"
    private const val NO_CLIP = "Couldn't get that clip from Frigate"

    suspend fun saveSnapshotToGallery(context: Context, site: SiteConfig, camera: String): String? =
        keep(context, photo(context, site, camera), NO_PHOTO, "image/jpeg")

    suspend fun saveClipToGallery(
        context: Context,
        site: SiteConfig,
        camera: String,
        startSec: Long,
        endSec: Long,
        includeAudio: Boolean = true,
    ): String? = keep(context, clip(context, site, camera, startSec, endSec, includeAudio), NO_CLIP, "video/mp4")

    suspend fun shareSnapshot(context: Context, site: SiteConfig, camera: String): String? =
        photo(context, site, camera).let { if (it == null) NO_PHOTO else send(context, it, "image/jpeg", "Share photo via") }

    suspend fun shareClip(
        context: Context,
        site: SiteConfig,
        camera: String,
        startSec: Long,
        endSec: Long,
        includeAudio: Boolean = true,
    ): String? =
        clip(context, site, camera, startSec, endSec, includeAudio)
            .let { if (it == null) NO_CLIP else send(context, it, "video/mp4", "Share clip via") }

    /** Shared copies have to outlive the share sheet, so they go once they are an hour old. */
    fun deleteOldCopies(context: Context) {
        val old = System.currentTimeMillis() - 3_600_000L
        val copies = sharedDir(context).listFiles().orEmpty().toList() +
            context.cacheDir.listFiles().orEmpty().filter { it.name.startsWith("frigview_") }
        copies.filter { it.isFile && it.lastModified() < old }.forEach { it.delete() }
    }

    private fun sharedDir(context: Context) = File(context.cacheDir, "shared").apply { mkdirs() }

    private fun newCopy(context: Context, site: SiteConfig, camera: String, ending: String): File {
        deleteOldCopies(context)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        return File(sharedDir(context), safeFileName("FrigView_${site.name}_$camera") + "_$stamp$ending")
    }

    private suspend fun photo(context: Context, site: SiteConfig, camera: String): File? = withContext(Dispatchers.IO) {
        val bytes = FrigateApi.fetchBytes(site, FrigateApi.latestSnapshotUrl(site, camera)) ?: return@withContext null
        val file = newCopy(context, site, camera, ".jpg")
        try {
            file.apply { writeBytes(bytes) }
        } catch (_: IOException) {
            file.delete()
            null
        }
    }

    /**
     * Downloads the Frigate MP4 clip for `[startSec, endSec]`, and when
     * `includeAudio == false`, losslessly strips all audio tracks using
     * Android's native `MediaExtractor` + `MediaMuxer` (zero re-encoding).
     */
    private suspend fun clip(
        context: Context,
        site: SiteConfig,
        camera: String,
        startSec: Long,
        endSec: Long,
        includeAudio: Boolean,
    ): File? = withContext(Dispatchers.IO) {
        val s = minOf(startSec, endSec)
        val e = maxOf(startSec, endSec).coerceAtLeast(s + 2)
        val dest = newCopy(context, site, camera, if (includeAudio) ".mp4" else "_noaudio.mp4")
        val download = if (includeAudio) dest else File(context.cacheDir, "frigview_${dest.name}")
        var ready = false
        try {
            ready = FrigateApi.download(site, FrigateApi.clipMp4Url(site, camera, s, e), download)
            if (ready && !includeAudio) {
                ready = false
                stripAudioTrack(download, dest)
                ready = true
            }
            dest.takeIf { ready }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Never hand over a clip with sound when the user asked for none.
            null
        } finally {
            if (!includeAudio) download.delete()
            if (!ready) dest.delete()
        }
    }

    private suspend fun keep(context: Context, file: File?, missing: String, mimeType: String): String? {
        if (file == null) return missing
        // Android 9 needs access to all storage for this, so there the user picks an app to keep it in.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return send(context, file, mimeType, "Choose where to keep it")
        return withContext(Dispatchers.IO) {
            try {
                addToGallery(context, file, mimeType)
            } catch (_: Exception) {
                "Couldn't save it. Check the free space on this phone."
            } finally {
                file.delete()
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun addToGallery(context: Context, file: File, mimeType: String): String {
        val video = mimeType.startsWith("video/")
        val folder = "${if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES}/FrigView"
        val gallery = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val resolver = context.contentResolver
        val entry = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(gallery, entry) ?: throw IOException("The gallery refused the file")
        try {
            val out = resolver.openOutputStream(uri) ?: throw IOException("The gallery gave nowhere to write")
            out.use { file.inputStream().use { input -> input.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            // Half a file would show up in the gallery as a broken one.
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        return "Saved to $folder"
    }

    private suspend fun send(context: Context, file: File, mimeType: String, title: String): String? = withContext(Dispatchers.Main) {
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            null
        } catch (_: RuntimeException) {
            "Couldn't open the share menu"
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
                val key = extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                info.flags = if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                muxer.writeSampleData(dstTrack, buffer, info)
                extractor.advance()
            }
            muxer.stop()
        } finally {
            runCatching { muxer.release() }
            runCatching { extractor.release() }
        }
    }
}
