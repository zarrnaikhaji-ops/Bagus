package com.linexcam.app

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.nio.ByteBuffer

/**
 * Software tone processing and gallery publishing for Linex Cam photo and Live modes.
 * The output is a normal gallery JPG plus a companion MP4; Android has no universal Apple Live Photo format.
 */
internal object LivePhotoProcessor {
    private const val TAG = "LinexLiveProcessor"

    fun toneAndSavePhoto(
        context: Context,
        source: File,
        displayName: String,
        filter: String,
        subDir: String = "LinexCam/Live"
    ): Uri? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while ((bounds.outWidth / sample.toLong()) * (bounds.outHeight / sample.toLong()) > 12_000_000L) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = BitmapFactory.decodeFile(source.absolutePath, options) ?: return null
        var orientedBitmap: Bitmap? = null
        try {
            // Process one row at a time to keep memory use reasonable on mid-range phones.
            val row = IntArray(bitmap.width)
            for (y in 0 until bitmap.height) {
                bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
                for (x in row.indices) {
                    val p = row[x]
                    val a = (p ushr 24) and 0xff
                    var r = ((p ushr 16) and 0xff) / 255f
                    var g = ((p ushr 8) and 0xff) / 255f
                    var b = (p and 0xff) / 255f

                    val selectedTone = filter.lowercase()
                    // iPhone Tone is a restrained software grade, not an AI model.
                    if (selectedTone == "iphone") {
                        r = toneCurve(r) + 0.012f
                        g = toneCurve(g) + 0.004f
                        b = toneCurve(b) - 0.010f
                    }
                    val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
                    var saturation = 1.0f
                    var contrast = 1.0f
                    when (selectedTone) {
                        "iphone" -> { saturation = 0.96f; contrast = 1.015f }
                        "clear" -> { saturation = 1.025f; contrast = 1.045f }
                        "cinematic" -> { saturation = 0.88f; contrast = 1.055f; b += (0.5f - luma) * 0.018f }
                        "vintage" -> { saturation = 0.78f; contrast = 0.94f; r += 0.025f; b -= 0.025f }
                        "warm" -> { saturation = 0.98f; r += 0.025f; b -= 0.025f }
                        "cool" -> { saturation = 0.96f; r -= 0.018f; b += 0.025f }
                        "soft" -> { saturation = 0.90f; contrast = 0.94f }
                    }
                    r = luma + (r - luma) * saturation
                    g = luma + (g - luma) * saturation
                    b = luma + (b - luma) * saturation
                    r = (r - 0.5f) * contrast + 0.5f
                    g = (g - 0.5f) * contrast + 0.5f
                    b = (b - 0.5f) * contrast + 0.5f
                    row[x] = (a shl 24) or (clamp8(r) shl 16) or (clamp8(g) shl 8) or clamp8(b)
                }
                bitmap.setPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            }

            val orientation = try {
                ExifInterface(source.absolutePath).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                )
            } catch (_: Exception) { ExifInterface.ORIENTATION_NORMAL }
            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f); matrix.postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(270f); matrix.postScale(-1f, 1f) }
            }
            val needsTransform = orientation != ExifInterface.ORIENTATION_NORMAL && orientation != ExifInterface.ORIENTATION_UNDEFINED
            val outputBitmap = if (needsTransform) {
                Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also { orientedBitmap = it }
            } else bitmap

            val uri = createGalleryUri(context, false, displayName, "image/jpeg", subDir) ?: return null
            try {
                context.contentResolver.openOutputStream(uri, "w")?.use { stream ->
                    if (!outputBitmap.compress(Bitmap.CompressFormat.JPEG, 94, stream)) throw IllegalStateException("JPEG encoding failed")
                } ?: throw IllegalStateException("Unable to open gallery output")
                publishUri(context, uri)
                return uri
            } catch (e: Exception) {
                context.contentResolver.delete(uri, null, null)
                Log.e(TAG, "Could not save toned photo", e)
                return null
            }
        } finally {
            orientedBitmap?.recycle()
            bitmap.recycle()
        }
    }

    private fun toneCurve(value: Float): Float {
        val x = value.coerceIn(0f, 1f)
        // Subtle shadow lift and highlight compression, avoiding an aggressive HDR look.
        val lifted = x + 0.018f * (1f - x) * (1f - x)
        return (lifted - 0.5f) * 1.015f + 0.5f
    }

    private fun clamp8(value: Float): Int = (value.coerceIn(0f, 1f) * 255f + 0.5f).toInt()

    fun trimVideo(source: File, startMs: Long, endMs: Long, output: File): Boolean {
        var extractor: MediaExtractor? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
            extractor = MediaExtractor().apply { setDataSource(source.absolutePath) }
            val trackMap = HashMap<Int, Int>()
            var rotation = 0
            var maxBuffer = 2 * 1024 * 1024
            muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("video/") && !mime.startsWith("audio/")) continue
                val outTrack = muxer.addTrack(format)
                trackMap[i] = outTrack
                if (mime.startsWith("video/") && format.containsKey(MediaFormat.KEY_ROTATION)) {
                    rotation = format.getInteger(MediaFormat.KEY_ROTATION)
                }
                if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                    maxBuffer = maxOf(maxBuffer, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                }
            }
            if (trackMap.isEmpty() || muxer == null) return false
            if (rotation in listOf(0, 90, 180, 270)) muxer.setOrientationHint(rotation)
            muxer.start()
            muxerStarted = true

            for (track in trackMap.keys) extractor.selectTrack(track)
            val startUs = startMs.coerceAtLeast(0L) * 1000L
            val endUs = endMs.coerceAtLeast(startMs + 100L) * 1000L
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            var buffer = ByteBuffer.allocateDirect(maxBuffer.coerceAtMost(16 * 1024 * 1024))
            val info = MediaCodec.BufferInfo()
            var firstPts = -1L
            var wrote = 0
            while (true) {
                val trackIndex = extractor.sampleTrackIndex
                if (trackIndex < 0) break
                val sampleTime = extractor.sampleTime
                if (sampleTime > endUs) break
                val outTrack = trackMap[trackIndex]
                if (outTrack != null) {
                    val size = extractor.sampleSize.toInt()
                    if (size > buffer.capacity()) buffer = ByteBuffer.allocateDirect(size + 1024)
                    buffer.clear()
                    val read = extractor.readSampleData(buffer, 0)
                    if (read > 0) {
                        if (firstPts < 0L) firstPts = sampleTime
                        info.set(0, read, (sampleTime - firstPts).coerceAtLeast(0L), extractor.sampleFlags)
                        buffer.position(0)
                        buffer.limit(read)
                        muxer.writeSampleData(outTrack, buffer, info)
                        wrote++
                    }
                }
                if (!extractor.advance()) break
            }
            muxer.stop()
            muxerStarted = false
            muxer.release()
            muxer = null
            return wrote > 0 && output.exists() && output.length() > 0
        } catch (e: Exception) {
            Log.e(TAG, "Video trim failed", e)
            return false
        } finally {
            try { if (muxerStarted) muxer?.stop() } catch (_: Exception) { }
            try { muxer?.release() } catch (_: Exception) { }
            try { extractor?.release() } catch (_: Exception) { }
        }
    }

    fun copyVideoToGallery(
        context: Context,
        source: File,
        displayName: String,
        subDir: String = "LinexCam"
    ): Uri? {
        val uri = createGalleryUri(context, true, displayName, "video/mp4", subDir) ?: return null
        try {
            context.contentResolver.openOutputStream(uri, "w")?.use { output -> source.inputStream().use { it.copyTo(output) } }
                ?: throw IllegalStateException("Unable to open video output")
            publishUri(context, uri)
            return uri
        } catch (e: Exception) {
            context.contentResolver.delete(uri, null, null)
            Log.e(TAG, "Could not save motion clip", e)
            return null
        }
    }

    private fun createGalleryUri(context: Context, isVideo: Boolean, name: String, mime: String, subDir: String): Uri? {
        val resolver = context.contentResolver
        val collection = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val root = if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$root/$subDir")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            } else {
                val root = if (isVideo) Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
                    else Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
                val folder = File(root, subDir)
                if (!folder.exists() && !folder.mkdirs()) return null
                put(MediaStore.MediaColumns.DATA, File(folder, name).absolutePath)
            }
        }
        return resolver.insert(collection, values)
    }

    private fun publishUri(context: Context, uri: Uri) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.contentResolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null)
        } else {
            val path = uriPath(context, uri)
            if (path != null) MediaScannerConnection.scanFile(context, arrayOf(path), null, null)
        }
    }

    private fun uriPath(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (_: Exception) { null }
    }
}
