package it.mio.iptv

import android.app.Activity
import android.app.Application
import android.os.Bundle
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import java.io.File

class App : Application(), ImageLoaderFactory {

    // Loghi e stemmi restano in cache sul telefono senza essere riverificati ogni pochi minuti,
    // con un tetto compatto di 12 MB su disco per non appesantire lo spazio occupato dall'app.
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .respectCacheHeaders(false)
        .crossfade(false)
        .allowRgb565(true)   // immagini senza trasparenza: meta' della memoria, scorrimento piu' fluido
        .memoryCache {
            coil.memory.MemoryCache.Builder(this).maxSizePercent(0.20).build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(File(cacheDir, "image_cache"))
                .maxSizeBytes(12L * 1024L * 1024L)
                .build()
        }
        .build()

    private var checked = false

    override fun onCreate() {
        super.onCreate()
        // Rimuove eventuali vecchi APK rimasti in cache da aggiornamenti precedenti
        try {
            File(cacheDir, "updates").deleteRecursively()
        } catch (_: Exception) {
        }
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                if (activity is MainActivity) {
                    // appena tornato dalle impostazioni del permesso: continua l'aggiornamento
                    if (Updater.resumePending(activity)) {
                        checked = true
                    } else if (!checked) {
                        checked = true
                        Updater.check(activity)
                    }
                }
            }
            override fun onActivityCreated(a: Activity, s: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, s: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }
}
