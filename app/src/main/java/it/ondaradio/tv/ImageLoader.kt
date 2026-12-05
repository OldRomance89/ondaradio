package it.ondaradio.tv

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.widget.ImageView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.Collections

/**
 * Caricatore minimo per i loghi delle stazioni: solo HTTPS, massimo 1 MB per immagine,
 * dimensioni controllate prima della decodifica, cache in memoria.
 */
object ImageLoader {
    private const val MAX_BYTES = 1_000_000
    private const val MAX_DIMENSION = 4096
    private const val TARGET_PX = 160

    private val cache = object : LruCache<String, Bitmap>(cacheSizeKb()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }
    private val failed: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val permits = Semaphore(4)

    private fun cacheSizeKb(): Int =
        (Runtime.getRuntime().maxMemory() / 1024 / 16).toInt().coerceIn(4 * 1024, 32 * 1024)

    /** [onResult] viene chiamato sul thread principale con true se il logo è visibile. */
    fun load(scope: CoroutineScope, target: ImageView, url: String?, onResult: (Boolean) -> Unit) {
        target.setTag(R.id.tag_image_url, url)
        target.setImageDrawable(null)

        if (url == null || !Safety.isHttpsUrl(url) || failed.contains(url)) {
            onResult(false)
            return
        }
        cache.get(url)?.let {
            target.setImageBitmap(it)
            onResult(true)
            return
        }
        onResult(false)

        scope.launch {
            val bitmap = withContext(Dispatchers.IO) { permits.withPermit { fetch(url) } }
            // La card potrebbe essere stata riciclata per un'altra stazione nel frattempo.
            if (target.getTag(R.id.tag_image_url) != url || bitmap == null) return@launch
            target.setImageBitmap(bitmap)
            onResult(true)
        }
    }

    private fun fetch(url: String): Bitmap? {
        cache.get(url)?.let { return it }
        val bitmap = try {
            val bytes = Http.getBytes(url, MAX_BYTES, "image/*")
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w <= 0 || h <= 0 || w > MAX_DIMENSION || h > MAX_DIMENSION) {
                null
            } else {
                var sample = 1
                while (w / (sample * 2) >= TARGET_PX && h / (sample * 2) >= TARGET_PX) sample *= 2
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            }
        } catch (e: Exception) {
            null
        }
        if (bitmap != null) cache.put(url, bitmap) else failed.add(url)
        return bitmap
    }
}
