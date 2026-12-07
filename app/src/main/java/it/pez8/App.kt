package it.pez8

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Resources
import android.os.Bundle
import android.graphics.Color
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

    // Quando il tema personalizzato è attivo, sovrascrive pez_custom_primary / pez_custom_on_primary
    // con il colore scelto dalla ruota. Così TUTTI i componenti Material3 (toggle, pulsanti, card,
    // barra di navigazione) leggono il colore personalizzato dall'Application context, non solo dall'Activity.
    override fun getResources(): Resources {
        val res = super.getResources()
        val prefs = getSharedPreferences("iptv", Context.MODE_PRIVATE)
        if (prefs.getBoolean("custom_accent", false) && prefs.getString("accent_key", null) == "custom") {
            return AccentResources(res, this)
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

// Wrapper risorse: sovrascrive pez_custom_primary / pez_custom_on_primary
// con il colore scelto dalla ruota. Letto dinamicamente dalle preferenze
// così il cambio colore si applica immediatamente senza dover ricreare l'Application.
class AccentResources(
    res: Resources,
    private val context: Context
) : Resources(res.assets, res.displayMetrics, res.configuration) {
    override fun getColor(id: Int): Int {
        return when (id) {
            R.color.pez_custom_primary -> getAccentColor()
            R.color.pez_custom_on_primary -> getAccentInkColor()
            else -> super.getColor(id)
        }
    }

    override fun getColor(id: Int, theme: Resources.Theme?): Int {
        return when (id) {
            R.color.pez_custom_primary -> getAccentColor()
            R.color.pez_custom_on_primary -> getAccentInkColor()
            else -> super.getColor(id, theme)
        }
    }

    private fun getAccentColor(): Int {
        val prefs = context.getSharedPreferences("iptv", Context.MODE_PRIVATE)
        return prefs.getInt("custom_accent_color", Color.BLACK)
    }

    private fun getAccentInkColor(): Int {
        val prefs = context.getSharedPreferences("iptv", Context.MODE_PRIVATE)
        return prefs.getInt("custom_accent_on_color", Color.WHITE)
    }
}
