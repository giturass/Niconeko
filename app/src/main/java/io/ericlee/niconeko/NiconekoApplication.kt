package io.ericlee.niconeko

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import io.ericlee.niconeko.data.NetworkClient
import io.ericlee.niconeko.data.notifications.SystemNotifications
import java.io.File

class NiconekoApplication : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        SystemNotifications(this).createChannel()
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient { NetworkClient.imageClient }
        .memoryCache {
            MemoryCache.Builder(this)
                .maxSizePercent(0.20)
                .build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(File(cacheDir, "image_cache"))
                .maxSizeBytes(128L * 1024L * 1024L)
                .build()
        }
        .crossfade(150)
        .respectCacheHeaders(false)
        .build()
}
