package com.ruuvi.station.app.ui.components

import android.app.Application
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.unit.IntSize
import androidx.test.core.app.ApplicationProvider
import coil.ImageLoader
import coil.imageLoader
import coil.memory.MemoryCache
import coil.request.SuccessResult
import coil.size.Precision
import coil.size.Scale
import coil.size.Size
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SensorBackgroundImageRequestTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    private val context: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun `background request fills the view with an inexact software bitmap`() {
        val request = backgroundImageRequest(context, "model", IntSize(1440, 3120))

        assertEquals(Precision.INEXACT, request.precision)
        assertEquals(Scale.FILL, request.scale)
        assertFalse(request.allowHardware)
        assertEquals(Size(1440, 3120), runBlocking { request.sizeResolver.size() })
    }

    @Test
    fun `a photo smaller than the view is decoded at its own size, not enlarged`() {
        val photo = temporaryFolder.newFile("small.png")
        Bitmap.createBitmap(80, 60, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.rgb(240, 160, 80))
            photo.outputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val loader = ImageLoader.Builder(context).memoryCache(null).diskCache(null).build()

        // Coil starts requests on the main thread, so run it elsewhere and keep the looper going.
        val load = CoroutineScope(Dispatchers.IO).async {
            loader.execute(backgroundImageRequest(context, Uri.fromFile(photo), IntSize(1440, 3120)))
        }
        val deadline = System.currentTimeMillis() + 10_000
        while (!load.isCompleted && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue("load did not finish", load.isCompleted)
        val result = runBlocking { load.await() }

        assertTrue("load failed: $result", result is SuccessResult)
        val bitmap = ((result as SuccessResult).drawable as BitmapDrawable).bitmap
        assertEquals(80, bitmap.width)
        assertEquals(60, bitmap.height)
    }

    @Test
    fun `a background loaded before is available at once from the memory cache`() {
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val key = cache(bitmap, "cached-background-test")

        assertNull(cachedBackground(context, "cached model", SensorBackgroundOverlay.Dashboard))
        rememberBackground("cached model", SensorBackgroundOverlay.Dashboard, key, bitmap)
        assertSame(bitmap, cachedBackground(context, "cached model", SensorBackgroundOverlay.Dashboard))
    }

    @Test
    fun `no cached background without a model, a key, or a bitmap still in memory`() {
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        assertNull(cachedBackground(context, null, SensorBackgroundOverlay.Dashboard))

        rememberBackground("model without key", SensorBackgroundOverlay.Dashboard, null, bitmap)
        assertNull(cachedBackground(context, "model without key", SensorBackgroundOverlay.Dashboard))

        rememberBackground(
            "evicted model",
            SensorBackgroundOverlay.Dashboard,
            MemoryCache.Key("evicted-background-test"),
            bitmap,
        )
        assertNull(cachedBackground(context, "evicted model", SensorBackgroundOverlay.Dashboard))
    }

    @Test
    fun `the dashboard card and the sensor details screen each use their own last bitmap`() {
        val small = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val key = cache(small, "per-overlay-background-test")
        rememberBackground("shared photo", SensorBackgroundOverlay.Dashboard, key, small)

        assertSame(small, cachedBackground(context, "shared photo", SensorBackgroundOverlay.Dashboard))
        // The sensor details screen has not loaded this photo itself, so it waits for its load
        // instead of drawing the dashboard card's smaller bitmap enlarged.
        assertNull(cachedBackground(context, "shared photo", SensorBackgroundOverlay.SensorDetails))
    }

    @Test
    fun `a smaller bitmap that replaced the cache entry is not used`() {
        val loaded = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val key = cache(loaded, "replaced-by-smaller-test")
        rememberBackground("photo", SensorBackgroundOverlay.SensorDetails, key, loaded)

        // Another load of the same image (e.g. a preview) stores its own size under the same key.
        cache(Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888), "replaced-by-smaller-test")

        assertNull(cachedBackground(context, "photo", SensorBackgroundOverlay.SensorDetails))
    }

    @Test
    fun `a hardware bitmap that replaced the cache entry is not used`() {
        // An AsyncImage of the same image may cache a hardware bitmap under the same key.
        // Robolectric cannot create hardware bitmaps, so the check is tested on its own.
        assertFalse(canDrawCachedBackground(Bitmap.Config.HARDWARE, 8, 8, 8, 8))
        assertTrue(canDrawCachedBackground(Bitmap.Config.ARGB_8888, 8, 8, 8, 8))
        assertTrue(canDrawCachedBackground(Bitmap.Config.RGB_565, 16, 16, 8, 8))
        assertFalse(canDrawCachedBackground(Bitmap.Config.ARGB_8888, 8, 16, 16, 16))
    }

    private fun cache(bitmap: Bitmap, key: String): MemoryCache.Key =
        MemoryCache.Key(key).also { context.imageLoader.memoryCache!![it] = MemoryCache.Value(bitmap) }
}
