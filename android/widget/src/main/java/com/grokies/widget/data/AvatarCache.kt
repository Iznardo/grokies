package com.grokies.widget.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import androidx.core.util.AtomicFile
import java.io.File
import kotlin.math.min

/**
 * Stores per-bot avatar images with bounded decoding, canonical-path containment checks,
 * and synchronized atomic writes. Official avatars from `ai.x.grok.bot` notifications and
 * user-picked photos live in separate directories so notifications never overwrite user choices.
 */
object AvatarCache {

    private const val TARGET_SIZE_PX = 256
    private const val MAX_DECODE_DIMENSION = 16_384
    private val SAFE_ID = Regex("[^A-Za-z0-9._-]")
    private val writeLock = Any()

    private fun avatarFile(context: Context, botId: String, dirName: String): File {
        val cleaned = botId.trim()
            .replace(SAFE_ID, "_")
            .trimStart('.')
            .take(64)
            .ifEmpty { "bot" }
        val dir = File(File(context.applicationContext.filesDir, "grokies"), dirName)
        val candidate = File(dir, "$cleaned.png")
        val canonicalDir = dir.canonicalPath + File.separator
        val canonicalFile = candidate.canonicalPath
        require(canonicalFile.startsWith(canonicalDir)) { "Invalid avatar path" }
        return candidate
    }

    private fun officialFile(context: Context, botId: String) = avatarFile(context, botId, "avatars")

    private fun customFile(context: Context, botId: String) = avatarFile(context, botId, "avatars_custom")

    /** Returns the user-picked photo if there is one, otherwise the captured official avatar. */
    fun load(context: Context, botId: String): Bitmap? =
        decode(customFile(context, botId)) ?: decode(officialFile(context, botId))

    fun hasCustom(context: Context, botId: String): Boolean =
        runCatching { customFile(context, botId).exists() }.getOrDefault(false)

    private fun decode(file: File): Bitmap? {
        if (!file.exists()) return null
        return runCatching {
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        }.getOrNull()
    }

    /** Saves the official avatar captured from a notification. */
    fun saveBitmap(context: Context, botId: String, source: Bitmap): Boolean =
        runCatching { write(officialFile(context, botId), source) }.getOrDefault(false)

    private fun write(target: File, source: Bitmap): Boolean {
        if (source.width <= 0 || source.height <= 0 || source.isRecycled) return false
        val scaled = scaleCenterCrop(source, TARGET_SIZE_PX) ?: return false
        return synchronized(writeLock) {
            target.parentFile?.mkdirs()
            val atomic = AtomicFile(target)
            val out = atomic.startWrite()
            try {
                scaled.compress(Bitmap.CompressFormat.PNG, 95, out)
                atomic.finishWrite(out)
                true
            } catch (_: Throwable) {
                atomic.failWrite(out)
                false
            } finally {
                if (scaled !== source && !scaled.isRecycled) {
                    scaled.recycle()
                }
            }
        }
    }

    /** Saves a photo picked by the user using two-pass bounded decoding to prevent OOM/DoS. */
    fun saveFromUri(context: Context, botId: String, uri: Uri): Boolean {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            } ?: return false

            val rawW = bounds.outWidth
            val rawH = bounds.outHeight
            if (rawW <= 0 || rawH <= 0 || rawW > MAX_DECODE_DIMENSION || rawH > MAX_DECODE_DIMENSION) {
                return false
            }

            var sampleSize = 1
            while (rawW / (sampleSize * 2) >= TARGET_SIZE_PX * 2 && rawH / (sampleSize * 2) >= TARGET_SIZE_PX * 2) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bitmap = context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return false

            try {
                write(customFile(context, botId), bitmap)
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        }.getOrDefault(false)
    }

    /** Drops the user-picked photo, falling back to the official avatar. */
    fun deleteCustom(context: Context, botId: String) {
        synchronized(writeLock) {
            runCatching { customFile(context, botId).delete() }
        }
    }

    private fun scaleCenterCrop(src: Bitmap, targetSize: Int): Bitmap? {
        val softwareSrc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && src.config == Bitmap.Config.HARDWARE) {
            src.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        } else {
            src
        }
        val size = min(softwareSrc.width, softwareSrc.height)
        if (size <= 0) {
            if (softwareSrc !== src) softwareSrc.recycle()
            return null
        }
        val x = (softwareSrc.width - size) / 2
        val y = (softwareSrc.height - size) / 2
        val square = Bitmap.createBitmap(softwareSrc, x, y, size, size)
        if (softwareSrc !== src && softwareSrc !== square) {
            softwareSrc.recycle()
        }
        if (size == targetSize) return square
        val resized = Bitmap.createScaledBitmap(square, targetSize, targetSize, true)
        if (resized !== square) square.recycle()
        return resized
    }
}
