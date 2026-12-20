@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Downsampled Background Bitmap Decoder & Memory-Bounded LRU Cache.
 *
 * Eliminates UI-thread `BitmapFactory.decodeFile` / `decodeByteArray` stalls and OOM spikes
 * when rendering evidence history thumbnails, wake-up previews, and health captures:
 * 1. Computes power-of-two `inSampleSize` from `inJustDecodeBounds` before allocating pixel memory.
 * 2. Caches decoded thumbnails in a bounded `LruCache` (capped at 1/10th JVM max memory or 16 MB).
 * 3. Coalesces concurrent decode requests for the same file path + target dimensions.
 * 4. Verifies `ImageView.tag` via `WeakReference` before binding on the main thread so views
 *    recycled or detached during rapid navigation never display mismatched bitmaps or leak.
 */
object ImageDecodeOptimizer {

    private const val TAG_PREFIX = "sr_img_opt:"
    private const val DEFAULT_THUMB_MAX_PX = 320

    private val decodeThreadSeq = AtomicInteger(1)
    private val decodeExecutor = ThreadPoolExecutor(
        2,
        2,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue()
    ) { r ->
        Thread(r, "StrictBitmapDecode-${decodeThreadSeq.getAndIncrement()}").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }.apply {
        allowCoreThreadTimeOut(true)
    }
    private val mainHandler: Handler? = runCatching {
        Looper.getMainLooper()?.let { Handler(it) }
    }.getOrNull()

    private fun postToMain(block: () -> Unit) {
        val handler = mainHandler
        if (handler != null) {
            handler.post(block)
        } else {
            block()
        }
    }

    private val maxCacheKb: Int = runCatching {
        val maxMemKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
        (maxMemKb / 12).coerceIn(3 * 1024, 12 * 1024)
    }.getOrDefault(6 * 1024)

    private val bitmapCache: LruCache<String, Bitmap>? = runCatching {
        object : LruCache<String, Bitmap>(maxCacheKb) {
            override fun sizeOf(key: String, value: Bitmap): Int {
                return (value.allocationByteCount / 1024).coerceAtLeast(1)
            }
        }
    }.getOrNull()

    private val inFlightCallbacks = ConcurrentHashMap<String, CopyOnWriteArrayList<(Bitmap?) -> Unit>>()

    init {
        runCatching {
            ResourceAwareTaskCoordinator.registerMemoryTrimListener("image_decode_optimizer") { level ->
                when (level) {
                    ResourceAwareTaskCoordinator.MemoryPressureLevel.MODERATE -> trimCache(0.5f)
                    ResourceAwareTaskCoordinator.MemoryPressureLevel.LOW,
                    ResourceAwareTaskCoordinator.MemoryPressureLevel.CRITICAL -> clearCache()
                    ResourceAwareTaskCoordinator.MemoryPressureLevel.NORMAL -> Unit
                }
            }
        }
    }

    /**
     * Pure JVM-testable power-of-two sample size calculator.
     */
    fun calculateInSampleSize(
        rawWidth: Int,
        rawHeight: Int,
        reqWidth: Int,
        reqHeight: Int
    ): Int {
        if (rawWidth <= 0 || rawHeight <= 0) return 1
        val targetW = reqWidth.coerceAtLeast(1)
        val targetH = reqHeight.coerceAtLeast(1)
        var inSampleSize = 1
        if (rawHeight > targetH || rawWidth > targetW) {
            val halfHeight = rawHeight / 2
            val halfWidth = rawWidth / 2
            while ((halfHeight / inSampleSize) >= targetH && (halfWidth / inSampleSize) >= targetW) {
                inSampleSize *= 2
            }
        }
        return inSampleSize.coerceAtLeast(1)
    }

    fun cacheKey(sourceId: String, reqWidth: Int, reqHeight: Int, rgb565: Boolean = true): String =
        "$sourceId@${reqWidth}x${reqHeight}:${if (rgb565) "565" else "8888"}"

    fun getCached(key: String): Bitmap? {
        val bmp = synchronized(this) { bitmapCache?.get(key) }
        return if (bmp != null && !bmp.isRecycled) bmp else null
    }

    private fun putCached(key: String, bitmap: Bitmap) {
        if (bitmap.isRecycled) return
        synchronized(this) {
            bitmapCache?.put(key, bitmap)
        }
    }

    /**
     * Synchronously decodes a downsampled bitmap (MUST be called on a background thread;
     * use [loadFileThumbnailAsync] from UI code).
     */
    fun decodeDownsampledFileBlocking(
        file: File,
        reqWidth: Int = DEFAULT_THUMB_MAX_PX,
        reqHeight: Int = DEFAULT_THUMB_MAX_PX,
        preferRgb565: Boolean = true
    ): Bitmap? {
        if (!file.isFile || file.length() <= 0L) return null
        val key = cacheKey("${file.absolutePath}:${file.lastModified()}", reqWidth, reqHeight, preferRgb565)
        getCached(key)?.let { return it }

        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val sample = calculateInSampleSize(bounds.outWidth, bounds.outHeight, reqWidth, reqHeight)
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = if (preferRgb565) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
            if (decoded != null) {
                putCached(key, decoded)
            }
            decoded
        }.getOrNull()
    }

    /**
     * Synchronously decodes a bitmap capped at [maxDim] x [maxDim] with ARGB_8888 for
     * ML/vision inference without inserting it into the UI thumbnail LRU cache.
     */
    fun decodeSampledForInferenceBlocking(file: File, maxDim: Int = 640): Bitmap? {
        if (!file.isFile || file.length() <= 0L) return null
        val safeMaxDim = maxDim.coerceAtLeast(64)
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val rawW = bounds.outWidth
            val rawH = bounds.outHeight
            if (rawW <= 0 || rawH <= 0) return@runCatching null

            var sample = calculateInSampleSize(rawW, rawH, safeMaxDim, safeMaxDim)
            while ((rawW / sample) > safeMaxDim && (rawH / sample) > safeMaxDim &&
                ((rawW / (sample * 2)) >= safeMaxDim || (rawH / (sample * 2)) >= safeMaxDim)
            ) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return@runCatching null
            if (decoded.width > safeMaxDim || decoded.height > safeMaxDim) {
                val scale = minOf(
                    safeMaxDim.toFloat() / decoded.width.toFloat(),
                    safeMaxDim.toFloat() / decoded.height.toFloat()
                )
                val targetW = (decoded.width * scale).toInt().coerceAtLeast(1)
                val targetH = (decoded.height * scale).toInt().coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
                if (scaled !== decoded) {
                    decoded.recycle()
                }
                scaled
            } else {
                decoded
            }
        }.getOrNull()
    }

    fun decodeDownsampledBytesBlocking(
        sourceId: String,
        bytes: ByteArray,
        reqWidth: Int = DEFAULT_THUMB_MAX_PX,
        reqHeight: Int = DEFAULT_THUMB_MAX_PX,
        preferRgb565: Boolean = true
    ): Bitmap? {
        if (bytes.isEmpty()) return null
        val key = cacheKey("$sourceId:${bytes.size}", reqWidth, reqHeight, preferRgb565)
        getCached(key)?.let { return it }

        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val sample = calculateInSampleSize(bounds.outWidth, bounds.outHeight, reqWidth, reqHeight)
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = if (preferRgb565) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
            if (decoded != null) {
                putCached(key, decoded)
            }
            decoded
        }.getOrNull()
    }

    /**
     * Asynchronously loads a downsampled file bitmap off the main thread with in-flight
     * deduplication and WeakReference ImageView binding.
     */
    fun loadFileIntoImageViewAsync(
        file: File,
        targetView: ImageView,
        reqWidth: Int = DEFAULT_THUMB_MAX_PX,
        reqHeight: Int = DEFAULT_THUMB_MAX_PX,
        onLoaded: ((Bitmap?) -> Unit)? = null
    ) {
        val key = cacheKey("${file.absolutePath}:${file.lastModified()}", reqWidth, reqHeight, true)
        val viewTag = "$TAG_PREFIX$key"
        targetView.tag = viewTag

        getCached(key)?.let { cached ->
            targetView.setImageBitmap(cached)
            onLoaded?.invoke(cached)
            return
        }

        val weakView = WeakReference(targetView)
        loadFileThumbnailAsync(file, reqWidth, reqHeight) { bmp ->
            val currentView = weakView.get()
            if (currentView != null && currentView.tag == viewTag && bmp != null && !bmp.isRecycled) {
                currentView.setImageBitmap(bmp)
            }
            onLoaded?.invoke(bmp)
        }
    }

    fun loadFileThumbnailAsync(
        file: File,
        reqWidth: Int = DEFAULT_THUMB_MAX_PX,
        reqHeight: Int = DEFAULT_THUMB_MAX_PX,
        onComplete: (Bitmap?) -> Unit
    ) {
        val key = cacheKey("${file.absolutePath}:${file.lastModified()}", reqWidth, reqHeight, true)
        getCached(key)?.let { cached ->
            postToMain { onComplete(cached) }
            return
        }

        var isFirstCaller = false
        val list = inFlightCallbacks.compute(key) { _, existing ->
            if (existing == null) {
                isFirstCaller = true
                CopyOnWriteArrayList<(Bitmap?) -> Unit>().apply { add(onComplete) }
            } else {
                existing.add(onComplete)
                existing
            }
        }!!

        if (!isFirstCaller && list.size > 1) return

        decodeExecutor.execute {
            val decoded = decodeDownsampledFileBlocking(file, reqWidth, reqHeight, preferRgb565 = true)
            val callbacks = inFlightCallbacks.remove(key)?.toList().orEmpty()
            postToMain {
                for (cb in callbacks) {
                    runCatching { cb(decoded) }
                }
            }
        }
    }

    fun trimCache(fractionToKeep: Float = 0.5f) {
        val clamped = fractionToKeep.coerceIn(0f, 1f)
        synchronized(this) {
            val cache = bitmapCache ?: return
            if (clamped <= 0f) {
                cache.evictAll()
            } else {
                val targetKb = (cache.size() * clamped).toInt().coerceAtLeast(0)
                cache.trimToSize(targetKb)
            }
        }
    }

    fun clearCache() {
        synchronized(this) {
            bitmapCache?.evictAll()
        }
    }
}
