package it.pez8

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Resources
import android.graphics.Color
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

    // Quando il tema personalizzato è attivo, sovrascrive pez_accent / pez_on_accent
    // con il colore scelto dalla ruota. Così TUTTI i componenti Material3 (toggle,
    // pulsanti, card, barra di navigazione) leggono il colore personalizzato dall'Application
    // context, esattamente come su Echo.
    override fun getResources(): Resources {
        val res = super.getResources()
        val prefs = getSharedPreferences("iptv", Context.MODE_PRIVATE)
        if (prefs.getBoolean("custom_theme", false)) {
            return AccentResources(res, prefs)
        }
        return res
    }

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

// Wrapper risorse: sovrascrive pez_accent / pez_on_accent con il colore scelto.
// Letto dinamicamente dalle preferenze così il cambio colore si applica immediatamente.
class AccentResources(
    res: Resources,
    private val prefs: SharedPreferences
) : Resources(res.assets, res.displayMetrics, res.configuration) {

    override fun getColor(id: Int): Int {
        return when (id) {
            R.color.pez_accent -> getAccentColor()
            R.color.pez_on_accent -> getAccentInkColor()
            else -> super.getColor(id)
        }
    }

    override fun getColor(id: Int, theme: Resources.Theme?): Int {
        return when (id) {
            R.color.pez_accent -> getAccentColor()
            R.color.pez_on_accent -> getAccentInkColor()
            else -> super.getColor(id, theme)
        }
    }

    private fun getAccentColor(): Int =
        prefs.getInt("color", 0xFF1D4ED8) // pez_accent default: Material 3 blue

    private fun getAccentInkColor(): Int {
        val accent = getAccentColor()
        val y = (0.299 * Color.red(accent) + 0.587 * Color.green(accent) + 0.114 * Color.blue(accent)) / 255
        return if (y > 0.5) Color.BLACK else Color.WHITE
    }
}
