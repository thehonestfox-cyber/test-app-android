package it.mio.iptv

import android.app.PictureInPictureParams
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.DialogInterface
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.Rational
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLivePlaybackSpeedControl
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.LocalMediaDrmCallback
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistParserFactory
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistTracker
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.CollapsingToolbarLayout
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.android.material.radiobutton.MaterialRadioButton
import com.google.android.material.tabs.TabLayout
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import okhttp3.ConnectionPool
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.CookieHandler
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import com.google.android.material.R as MR

/** Punti di focus di una riga dell'admin, da sinistra a destra (serve per navigare bene col telecomando). */
private class FocusRow(val items: List<View>)

// Contenitore che mantiene il rapporto 16:9 (come il player di YouTube)
private class Ratio(ctx: Context) : FrameLayout(ctx) {
    var ratio = true
    var maxH = Int.MAX_VALUE
    override fun onMeasure(w: Int, h: Int) {
        if (ratio) {
            val width = MeasureSpec.getSize(w)
            super.onMeasure(
                MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(minOf(width * 9 / 16, maxH), MeasureSpec.EXACTLY)
            )
        } else super.onMeasure(w, h)
    }
}

@OptIn(UnstableApi::class)
class MainActivity : AppCompatActivity() {

    // Vecchio indirizzo predefinito (usato solo per ripulire le installazioni precedenti: nessuna playlist di default)
    private val legacyDefaultPlaylist =
        "https://gist.githubusercontent.com/alemagno1994alex-glitch/c285620b3b4c62b806b8037c0eaa6a6e/raw/iptv.m3u"
    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    private data class PlaylistEntry(val name: String, val url: String)

    private sealed class CompletaSource(val id: String, val name: String, val subtitle: String, val iconRes: Int) {
        object AllMerged :
            CompletaSource("auto:all", "Tutti i canali italiani", "Unione di tutte le playlist e tutti i server", R.drawable.ic_tv)
        class UserPlaylist(val entry: PlaylistEntry, sub: String) :
            CompletaSource("pl:${entry.url}", entry.name, sub, R.drawable.ic_sec_library)
        class Vegeta(sub: String) :
            CompletaSource("auto:vegeta", "Vegeta TV (tutti i server)", sub, R.drawable.ic_sec_library)
        class Mandra(sub: String) :
            CompletaSource("auto:mandra", "MandraKodi", sub, R.drawable.ic_tv)
        class VegetaServer(val server: VegetaPlaylists.ServerInfo, sub: String) :
            CompletaSource("vegeta:${server.index}:${server.url}", server.name, sub, R.drawable.ic_sec_library)
    }

    private val prefs by lazy { getSharedPreferences("iptv", MODE_PRIVATE) }
    private val cache = ConcurrentHashMap<String, List<Channel>>()
    private val fetchedAt = ConcurrentHashMap<String, Long>()
    private val ui = Handler(Looper.getMainLooper())

    private lateinit var root: FrameLayout
    private lateinit var screenTransition: ScreenTransition
    private lateinit var player: ExoPlayer
    private lateinit var playerView: PlayerView
    private lateinit var playerBox: Ratio
    private lateinit var controls: FrameLayout
    private lateinit var titleView: TextView
    private lateinit var playBtn: ImageButton
    private lateinit var fsBtn: ImageButton
    private lateinit var pipBtn: ImageButton
    private lateinit var sourceBtn: TextView
    private lateinit var spinner: CircularProgressIndicator

    private lateinit var homeView: View
    private lateinit var homeContent: LinearLayout
    private lateinit var homeCards: LinearLayout
    private var lastSystemInsets: androidx.core.graphics.Insets = androidx.core.graphics.Insets.NONE
    private lateinit var completaHubView: View
    private lateinit var completaHubList: LinearLayout
    private lateinit var userView: LinearLayout
    private lateinit var userTopBar: MaterialToolbar
    private lateinit var userContent: LinearLayout
    private lateinit var adminView: View
    private lateinit var listPanel: LinearLayout
    private lateinit var rightColumn: LinearLayout
    private lateinit var infoRow: LinearLayout
    private lateinit var adminTopTitle: TextView
    private lateinit var adminTopDivider: View
    private lateinit var adminHeroBox: LinearLayout
    private lateinit var adminHeroIcon: ImageView
    private lateinit var adminHeroTitle: TextView
    private lateinit var adminNavFade: View
    private lateinit var adminScroll: androidx.core.widget.NestedScrollView
    private var scrollToCat = -1
    private lateinit var nowTitle: TextView
    private lateinit var nowSub: TextView
    private lateinit var errorText: TextView
    private lateinit var nowLogo: ImageView
    private lateinit var listStatus: TextView
    private lateinit var chipBar: FrameLayout
    private lateinit var chipScroll: HorizontalScrollView
    private lateinit var chipGroup: com.google.android.material.button.MaterialButtonGroup
    private lateinit var chipList: RecyclerView
    private lateinit var chipAdapter: CategoryChipAdapter
    private var chipsKey: List<String>? = null
    private lateinit var channelList: RecyclerView
    private lateinit var liveScroll: ScrollView
    private lateinit var liveBar: MaterialToolbar
    private lateinit var liveBox: LinearLayout
    private val liveCards = mutableListOf<Pair<MaterialCardView, String>>()
    private lateinit var searchField: TextInputLayout
    private lateinit var channelAdapter: ChannelAdapter
    private lateinit var adminList: LinearLayout
    private lateinit var fab: ExtendedFloatingActionButton

    private var currentView: View? = null
    private var eventDetailView: View? = null
    private var eventDetailChannel: Channel? = null
    private var currentChannel: Channel? = null
    private var allChannels = listOf<Channel>()
    private var categories = listOf<String>()
    private var selectedCategory: String? = null
    private var query = ""
    @Volatile private var currentUrl = ""
    private var triedHls = false
    private var firstPlayError: PlaybackException? = null   // errore del primo tentativo (prima del riprovo come HLS)
    @Volatile private var playGen = 0
    @Volatile private var startSeq = 0
    private val fallbackQueue = ArrayDeque<String>()
    private var fullscreen = false
    private var userLive = false             // la sezione aperta è di tipo "eventi live": niente player, schermo intero alla scelta
    private var userSection: String? = null   // sezione aperta dall'utente (null = Completa)
    private var completaSource: CompletaSource? = null   // singola playlist/fonte aperta dentro Completa
    private var fromCompletaHub = false                  // vero se aperta dalla schermata di scelta playlist di Completa
    private var adminEditing: String? = null  // sezione di cui l'admin sta gestendo le categorie (null = elenco sezioni)
    private val adminSection get() = adminEditing ?: Sections.DEFAULT_ID
    private var inPip = false
    private var loadGen = 0
    private var adminTab = 0
    private var nightApplied = 0              // modalità chiaro/scuro con cui sono costruite le schermate
    private val collapsedCats = mutableSetOf<String>()   // categorie chiuse (sezione/nome) nella gestione admin
    private var lastLand: Boolean? = null

    // ---------- Avvio ----------

    override fun onCreate(savedInstanceState: Bundle?) {
        AppCompatDelegate.setDefaultNightMode(themeMode())
        super.onCreate(savedInstanceState)
        nightApplied = nightNow()
        applyColorOverlays()
        window.setBackgroundDrawable(ColorDrawable(c(android.R.attr.colorBackground)))
        Logos.init(this)
        // Migrazione una tantum: rimuove la vecchia playlist predefinita eventualmente salvata da versioni precedenti
        if (!prefs.getBoolean("migrated_no_default_pl", false)) {
            val cur = loadPlaylistEntries()
            if (cur.removeAll { it.url == legacyDefaultPlaylist }) {
                savePlaylistEntries(cur)
                cache.remove(legacyDefaultPlaylist)
                fetchedAt.remove(legacyDefaultPlaylist)
                try { cacheFile(legacyDefaultPlaylist).delete() } catch (_: Exception) {}
            }
            prefs.edit().putBoolean("migrated_no_default_pl", true).apply()
        }
        // Migrazione una tantum: passa a ExoPlayer + FFmpeg audio con HLS (.m3u8) predefinito su Xtream
        if (!prefs.getBoolean("migrated_exo_only_v1", false)) {
            prefs.edit()
                .remove("vlc_engine")
                .putString("xtream_fmt", "hls")
                .putBoolean("migrated_exo_only_v1", true)
                .apply()
        }

        root = FrameLayout(this).apply { setBackgroundColor(c(android.R.attr.colorBackground)) }
        screenTransition = ScreenTransition(root)
        // Edge-to-edge reale: root gestisce gli inset manualmente, così a schermo intero lo sfondo diventa
        // nero puro ovunque (anche nella striscia del foro fotocamera/cutout laterale) senza bande bianche!
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            lastSystemInsets = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            applyCurrentInsets()
            insets
        }
        syncSystemBarsChrome()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    fullscreen -> setFullscreen(false)
                    eventDetailView != null && currentView === eventDetailView -> closeEventDetail()
                    ::adminView.isInitialized && currentView === adminView && adminTab == 2 && adminEditing != null -> {
                        adminEditing = null
                        refreshAdmin(keepScroll = false)
                    }
                    ::userView.isInitialized && currentView === userView -> leaveUser()
                    ::homeView.isInitialized && currentView !== homeView -> goHome()
                    else -> finish()
                }
            }
        })

        SportsDb.init(applicationContext)
        LiveFixtures.init(applicationContext)
        setupPlayer()
        buildHome()
        buildCompletaHub()
        buildUser()
        buildAdmin()
        // Se l'activity viene ricreata (es. cambio tema deciso dal sistema) torni dove eri:
        // nelle Impostazioni (con la sezione che stavi modificando) o nella sezione che guardavi.
        val saved = savedInstanceState
        when {
            saved != null && saved.getBoolean("admin") -> {
                adminTab = saved.getInt("adminTab", 1).coerceIn(0, 4)
                adminEditing = saved.getString("adminEditing")
                showAdmin(resetEditing = false, dir = NavDir.NONE)
            }
            saved != null && saved.getBoolean("completaHub") -> showCompletaHub(dir = NavDir.NONE)
            saved != null && saved.getBoolean("user") -> {
                val sec = saved.getString("userSection")
                val srcId = saved.getString("completaSourceId")
                val src = if (sec == null && srcId != null) activeCompletaSources().firstOrNull { it.id == srcId } else null
                showUser(sec, source = src, fromHub = saved.getBoolean("fromCompletaHub", false), dir = NavDir.NONE)
            }
            else -> show(homeView, NavDir.NONE)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("admin", ::adminView.isInitialized && currentView === adminView)
        outState.putInt("adminTab", adminTab)
        outState.putString("adminEditing", adminEditing)
        outState.putBoolean("completaHub", ::completaHubView.isInitialized && currentView === completaHubView)
        outState.putBoolean("user", ::userView.isInitialized && currentView === userView)
        outState.putString("userSection", userSection)
        outState.putString("completaSourceId", completaSource?.id)
        outState.putBoolean("fromCompletaHub", fromCompletaHub)
    }

    // Tasto play/pausa che si trasforma da un'icona all'altra (animazione di 250 ms)
    private var playShown: Boolean? = null

    private fun setPlayIcon(playing: Boolean) {
        val prev = playShown
        if (prev == playing) return
        playShown = playing
        // prima visualizzazione in pausa: resta l'icona statica del play, senza animazione
        if (prev == null && !playing) return
        val d = ContextCompat.getDrawable(this, if (playing) R.drawable.avd_play_to_pause else R.drawable.avd_pause_to_play)
        playBtn.setImageDrawable(d)
        (d as? android.graphics.drawable.Animatable)?.start()
    }

    private fun nightNow() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK

    private fun fadedNavBarOn() = prefs.getBoolean("faded_nav_bar", true)
    private fun bgGradientOn() = prefs.getBoolean("bg_gradient", true)
    private fun customAccentOn() = prefs.getBoolean("custom_accent", false)
    private fun customAccentKey(): String = prefs.getString("accent_key", "blue") ?: "blue"

    // Allinea gli inset di sistema: nella Home lo sfondo con sfumatura arriva fino in cima dietro l'orologio/status bar
    // (esattamente come in Echo Expressive), mentre il contenuto interno rispetta status bar e navigation bar.
    private fun applyCurrentInsets() {
        if (!::root.isInitialized) return
        val b = lastSystemInsets
        val onHome = !fullscreen && ::homeView.isInitialized && currentView === homeView
        val onEventDetail = !fullscreen && eventDetailView != null && currentView === eventDetailView
        val onUser = !fullscreen && ::userView.isInitialized && currentView === userView
        when {
            fullscreen -> {
                root.setPadding(0, 0, 0, 0)
                if (::userView.isInitialized) {
                    userView.setPadding(0, 0, 0, 0)
                }
            }
            onHome -> {
                root.setPadding(0, 0, 0, 0)
                if (::homeContent.isInitialized) {
                    updateHomeContentPadding(homeContent)
                }
            }
            onEventDetail -> {
                root.setPadding(0, 0, 0, 0)
                applyEventDetailInsets()
            }
            onUser -> {
                root.setPadding(0, 0, 0, 0)
                userView.setPadding(b.left, b.top, b.right, b.bottom)
            }
            else -> {
                root.setPadding(b.left, b.top, b.right, b.bottom)
            }
        }
    }

    // Allinea colori di finestra, status bar (orologio/icone) e navigation bar sia all'avvio sia in fullscreen:
    // - Nel tema chiaro l'orologio e le icone diventano scuri (isAppearanceLightStatusBars = true) così si leggono sempre!
    // - Nella Home e nel dettaglio evento la status bar è trasparente così la sfumatura con grana sale fino al bordo superiore come in Echo!
    // - Durante lo streaming fullscreen forza sfondo nero puro anche nell'area del cutout/fotocamera (zero riga bianca).
    @Suppress("DEPRECATION")
    private fun syncSystemBarsChrome() {
        val night = nightNow() == Configuration.UI_MODE_NIGHT_YES
        val bg = if (fullscreen) Color.BLACK else c(android.R.attr.colorBackground)
        val onHome = !fullscreen && ::homeView.isInitialized && currentView === homeView
        val onEventDetail = !fullscreen && eventDetailView != null && currentView === eventDetailView
        val onUser = !fullscreen && ::userView.isInitialized && currentView === userView
        val statusBg = when {
            fullscreen -> Color.BLACK
            onHome || onEventDetail || onUser -> Color.TRANSPARENT
            ::adminView.isInitialized && currentView === adminView -> bg
            else -> c(MR.attr.colorSurfaceContainerLowest)
        }
        window.setBackgroundDrawable(ColorDrawable(bg))
        if (::root.isInitialized) root.setBackgroundColor(bg)
        if (::userView.isInitialized) {
            userView.background = if (!fullscreen && bgGradientOn()) {
                EchoHomeGradient.create(this@MainActivity, bg, focusColor(this@MainActivity))
            } else {
                ColorDrawable(bg)
            }
        }
        window.statusBarColor = statusBg
        window.navigationBarColor = if (!fullscreen && (onHome || onEventDetail || onUser || fadedNavBarOn())) Color.TRANSPARENT else bg
        applyCurrentInsets()
        if (Build.VERSION.SDK_INT >= 29) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        WindowInsetsControllerCompat(window, window.decorView).apply {
            if (fullscreen) {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
                hide(WindowInsetsCompat.Type.systemBars())
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                show(WindowInsetsCompat.Type.systemBars())
                isAppearanceLightStatusBars = !night
                isAppearanceLightNavigationBars = !night
            }
        }
    }

    /**
     * Applica il tema chiaro/scuro senza ricreare l'activity (molto più veloce):
     * riapplica lo stile, ricostruisce le schermate con i nuovi colori e tiene lo stesso player.
     */
    private fun applyThemeInPlace() {
        nightApplied = nightNow()
        theme.applyStyle(R.style.Theme_IPTV, true)
        applyColorOverlays()
        // Da leggere PRIMA di ricostruire: dopo buildHome/buildUser/buildAdmin le schermate sono oggetti nuovi
        // (confrontarle dopo faceva sempre cadere nel "else" e riportava alla home).
        screenTransition.cancelAll()
        val wasAdmin = currentView === adminView
        val prevAdminScrollY = if (wasAdmin && ::adminScroll.isInitialized) adminScroll.scrollY else 0
        val wasCompletaHub = currentView === completaHubView
        val wasEventDetail = eventDetailView != null && currentView === eventDetailView
        val prevEventChannel = eventDetailChannel
        val wasUser = currentView === userView || wasEventDetail
        val section = userSection
        val playing = currentChannel
        val curCompletaSource = completaSource
        val curFromHub = fromCompletaHub
        (playerBox.parent as? ViewGroup)?.removeView(playerBox)   // il player resta lo stesso
        eventDetailView = null
        buildHome()
        buildCompletaHub()
        buildUser()
        buildAdmin()
        lastLand = null
        when {
            wasAdmin -> {
                applyAdminLayout()
                refreshAdmin(keepScroll = true)
                show(adminView, NavDir.NONE)
                adminScroll.post {
                    adminScroll.scrollTo(0, prevAdminScrollY)
                    syncAdminCollapse(prevAdminScrollY)
                }
            }
            wasCompletaHub -> showCompletaHub(dir = NavDir.NONE)
            // sezione/lista che stavi guardando: stessa sezione, stesso canale in riproduzione (il player non si ferma)
            wasUser -> {
                showUser(section, playing, curCompletaSource, curFromHub, dir = NavDir.NONE)
                if (wasEventDetail && prevEventChannel != null) {
                    showEventDetail(prevEventChannel, dir = NavDir.NONE)
                }
            }
            else -> {
                refreshHome()
                show(homeView, NavDir.NONE)
            }
        }
        syncSystemBarsChrome()
    }

    // Tema dell'app: "system" (come il telefono), "light" o "dark"
    private fun themeMode() = when (prefs.getString("theme", "system")) {
        "light" -> AppCompatDelegate.MODE_NIGHT_NO
        "dark" -> AppCompatDelegate.MODE_NIGHT_YES
        else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
    }

    // Nero AMOLED (nel tema scuro)
    private fun pitchBlackOn() = prefs.getBoolean("pitch_black", false)

    private fun applyColorOverlays() {
        if (customAccentOn()) {
            val styleRes = when (customAccentKey()) {
                "lavender" -> R.style.PezAccentLavender
                "emerald" -> R.style.PezAccentEmerald
                "amber" -> R.style.PezAccentAmber
                "rose" -> R.style.PezAccentRose
                "teal" -> R.style.PezAccentTeal
                else -> R.style.PezAccentBlue
            }
            theme.applyStyle(styleRes, true)
        }
        if (pitchBlackOn() && nightNow() == Configuration.UI_MODE_NIGHT_YES) {
            theme.applyStyle(R.style.PezPitchBlack, true)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Cambio chiaro/scuro (anche dal sistema): senza ricreare l'activity
        if (nightNow() != nightApplied) {
            applyThemeInPlace()
            return
        }
        syncSystemBarsChrome()
        ViewCompat.requestApplyInsets(root)
        if (::userView.isInitialized && currentView === userView) applyUserLayout()
        if (::adminView.isInitialized && currentView === adminView) applyAdminLayout()
    }

    // ---------- Utility UI ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun lp(h: Int, w: Float = 0f) = LinearLayout.LayoutParams(MATCH, h, w)
    private fun c(attr: Int) = MaterialColors.getColor(this, attr, Color.MAGENTA)
    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

    private fun tv(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(medium(typeface))
    }

    // M3: titoli ed etichette usano il peso 500 (Medium); sotto Android 9 non esiste e si ripiega sul grassetto
    private fun medium(base: Typeface?): Typeface =
        if (Build.VERSION.SDK_INT >= 28) Typeface.create(base, 500, false)
        else Typeface.create(base, Typeface.BOLD)

    private fun selectable(): Drawable? {
        val tv = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
        return ContextCompat.getDrawable(this, tv.resourceId)
    }

    // Ripple che resta dentro i bordi della vista (quello "borderless" si allarga a tutto lo schermo)
    private fun selectableBounded(): Drawable? {
        val tv = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
        return ContextCompat.getDrawable(this, tv.resourceId)
    }

    private fun iconBtn(res: Int, tint: Int, pad: Int, bg: Int?, onClick: () -> Unit) =
        ImageButton(this).apply {
            setImageResource(res)
            imageTintList = ColorStateList.valueOf(tint)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(pad, pad, pad, pad)
            background = if (bg != null) GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(bg)
            } else selectable()
            // anello visibile quando il focus arriva dal telecomando
            foreground = focusRingDrawable(
                focusColor(context), dp(3), true, fill = true
            )
            isFocusable = true
            setOnClickListener { onClick() }
        }

    private fun hideVideoSurfaces() {
        if (::playerView.isInitialized) playerView.visibility = View.INVISIBLE
    }

    private fun restoreVideoSurfaces() {
        if (::playerView.isInitialized) playerView.visibility = View.VISIBLE
    }

    private fun show(v: View, dir: NavDir = NavDir.NONE) {
        val outgoing = currentView
        currentView = v
        updatePip()
        syncSystemBarsChrome()
        val animateUserSurface = dir != NavDir.NONE && (outgoing === userView || (v === userView && currentChannel == null))
        screenTransition.transition(
            outgoing = outgoing,
            incoming = v,
            dir = dir,
            onBeforeExit = { if (animateUserSurface) hideVideoSurfaces() },
            onEnd = { if (currentView === userView) restoreVideoSurfaces() }
        )
    }

    private fun field(hint: String): TextInputLayout {
        val til = TextInputLayout(this)
        til.hint = hint
        til.addView(TextInputEditText(til.context).apply {
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        })
        return til
    }

    private fun confirmDelete(msg: String, ok: () -> Unit) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Eliminare?")
            .setMessage(msg)
            .setPositiveButton("Elimina") { _, _ -> ok() }
            .setNegativeButton("Annulla", null)
            .show()
    }

    // Card Material 3 usata per le righe di canali e playlist
    private fun itemCard(
        title: String, sub: String?, selected: Boolean,
        onClick: (() -> Unit)?, onEdit: (() -> Unit)? = null,
        onShare: (() -> Unit)? = null, shareActive: Boolean = false,
        onDelete: (() -> Unit)?
    ): View {
        // sfondo selezionato = secondary container: il testo sopra è "on secondary container" (abbinamento M3)
        val onMain = c(if (selected) MR.attr.colorOnSecondaryContainer else MR.attr.colorOnSurface)
        val onSub = c(if (selected) MR.attr.colorOnSecondaryContainer else MR.attr.colorOnSurfaceVariant)
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(tv(title, 16f, onMain, true).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
            if (sub != null) addView(tv(sub, 14f, onSub).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        val shareBtn = onShare?.let { f ->
            iconBtn(
                R.drawable.ic_share,
                if (shareActive && !selected) c(androidx.appcompat.R.attr.colorPrimary) else onSub, dp(12), null
            ) { f() }.apply { contentDescription = "Condividi a tutti" }
        }
        val editBtn = onEdit?.let { f ->
            iconBtn(R.drawable.ic_edit, onSub, dp(12), null) { f() }.apply { contentDescription = "Modifica" }
        }
        val delBtn = onDelete?.let { f ->
            iconBtn(R.drawable.ic_delete, onSub, dp(12), null) { f() }.apply { contentDescription = "Elimina" }
        }
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(8), dp(12))
            addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
            if (shareBtn != null) addView(shareBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
            if (editBtn != null) addView(editBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
            if (delBtn != null) addView(delBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        val card = MaterialCardView(this).apply {
            radius = dp(12).toFloat()
            cardElevation = 0f
            setCardBackgroundColor(
                if (selected) c(R.attr.pezSelection) else c(MR.attr.colorSurfaceVariant)
            )
            if (onClick != null) {
                isClickable = true
                isFocusable = true
                enableFocusRing()
                setOnClickListener { onClick() }
            }
            addView(row)
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) }
        }
        // per il telecomando: la riga (card + matita + cestino) è una fila di punti di focus collegati
        card.tag = FocusRow(listOfNotNull(if (onClick != null) card else null, shareBtn, editBtn, delBtn))
        return card
    }

    // Un rettangolo per riga a tutta larghezza (colore unico, pez_tile), con l'animazione alla pressione
    // anche quando si entra; distanza tra i rettangoli 8dp (griglia M3)
    private fun homeCard(icon: Int, title: String, sub: String, onClick: () -> Unit): View =
        HomeTile(this, icon, title, sub, ContextCompat.getColor(this, R.color.pez_tile), onClick).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) }
        }

    // ---------- Home: sezioni / Completa / Impostazioni ----------

    private fun updateHomeContentPadding(content: LinearLayout) {
        val b = lastSystemInsets
        val horizontal = resources.getDimensionPixelSize(R.dimen.echo_home_gutter)
        val vertical = resources.getDimensionPixelSize(R.dimen.echo_home_vertical_padding)
        val top = resources.getDimensionPixelSize(R.dimen.echo_home_top_padding)
        content.setPadding(b.left + horizontal, b.top + top, b.right + horizontal, b.bottom + vertical)
    }

    private fun buildHome() {
        val gutter = resources.getDimensionPixelSize(R.dimen.echo_home_gutter)
        val headerGap = resources.getDimensionPixelSize(R.dimen.echo_home_header_gap)
        val header = layoutInflater.inflate(R.layout.item_main_header, null)
        fun bindHeaderAction(id: Int, onClick: () -> Unit) = header.findViewById<MaterialCardView>(id).apply {
            val normalStroke = c(MR.attr.colorOutline)
            val focusStroke = focusColor(context)
            onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
                strokeColor = if (hasFocus) focusStroke else normalStroke
                strokeWidth = if (hasFocus) dp(3) else dp(1)
            }
            setOnClickListener { onClick() }
        }

        bindHeaderAction(R.id.homeLibraryCard) { openCompleta() }
        bindHeaderAction(R.id.homeSettingsCard) { showMenu() }

        val cards = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        homeCards = cards

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipToPadding = false
            updateHomeContentPadding(this)
            addView(header, LinearLayout.LayoutParams(MATCH, WRAP).apply {
                setMargins(-gutter, 0, -gutter, headerGap)
            })
            addView(cards, LinearLayout.LayoutParams(MATCH, WRAP, 1f))
        }
        homeContent = content

        val bgColor = c(android.R.attr.colorBackground)
        val glow = getColor(R.color.echo_home_glow)
        val homeScroll = ScrollView(this).apply {
            scrollbar()
            isFillViewport = true
            clipToPadding = false
            addView(content, ViewGroup.LayoutParams(MATCH, WRAP))
        }

        // Linea superiore sottile che appare gradualmente solo quando si scorre verso il basso (come appBarOutline in Echo)
        val topOutline = FrameLayout(this).apply {
            alpha = 0f
            setBackgroundColor(ContextCompat.getColor(context, R.color.pez_menu_sheet))
            setPadding(0, lastSystemInsets.top, 0, 0)
            addView(View(context).apply {
                setBackgroundColor(c(MR.attr.colorOutlineVariant))
            }, FrameLayout.LayoutParams(MATCH, dp(1)))
        }
        val fadeDist = dp(48).toFloat().coerceAtLeast(1f)
        homeScroll.viewTreeObserver.addOnScrollChangedListener {
            val offset = (homeScroll.scrollY.coerceAtLeast(0).toFloat() / fadeDist).coerceAtMost(1f)
            topOutline.alpha = (offset - 0.5f).coerceAtLeast(0f)
            topOutline.setPadding(0, lastSystemInsets.top, 0, 0)
        }

        homeView = FrameLayout(this).apply {
            background = if (bgGradientOn()) {
                EchoHomeGradient.create(this@MainActivity, bgColor, glow)
            } else {
                ColorDrawable(bgColor)
            }
            addView(homeScroll, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(topOutline, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP))
        }
        refreshHome()
    }

    // Le card della home: le sezioni create dall'admin, poi Completa e Impostazioni
    // Precarica gli stemmi degli eventi delle sezioni live e scarica le partite dei campionati automatici,
    // così è già tutto pronto quando le apri
    // Eventi gia' calcolati per ogni sezione live (id sezione -> categoria -> eventi): all'avvio si preparano
    // in background, cosi' aprendo "Eventi" le card ci sono subito, senza attese
    private val warmEvents = ConcurrentHashMap<String, Map<String, List<Channel>>>()
    private val warming = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var lastWarmNet = 0L
    @Volatile private var lastFxAt = 0L

    // Partite da disco (subito) oppure aggiornate da rete (al massimo ogni 3 minuti)
    private fun fixturesNow(refresh: Boolean): Map<String, List<Fixture>> {
        val now = System.currentTimeMillis()
        return if (refresh && now - lastFxAt > 3 * 60_000L) {
            LiveFixtures.refresh().also { lastFxAt = System.currentTimeMillis() }
        } else LiveFixtures.current()
    }

    private fun warmCompute(fx: Map<String, List<Fixture>>, playlist: List<Channel>) {
        Sections.load(prefs).filter { it.isLive }.forEach { sec ->
            val autos = Featured.load(prefs, sec.id).filter { LiveFixtures.isAuto(it.name) }
            if (autos.isEmpty()) return@forEach
            val ev = autos.associate { c -> c.name to LiveFixtures.autoEvents(c.name, fx, playlist) }
            warmEvents[sec.id] = ev
            SportsDb.prefetch(ev.values.flatten())
        }
    }

    private val prefetching = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun prefetchLive() {
        if (!prefetching.compareAndSet(false, true)) return
        bg {
          try {
            Thread.sleep(800)   // prima la home e i suoi primi fotogrammi, poi il lavoro in background
            val cats = Sections.load(prefs).filter { it.isLive }.flatMap { sec -> Featured.load(prefs, sec.id) }
            val chans = cats.filter { !LiveFixtures.isAuto(it.name) }.flatMap { it.channels }
            if (chans.isNotEmpty()) SportsDb.prefetch(chans)
            val hasAuto = cats.any { LiveFixtures.isAuto(it.name) }
            // Precarica subito in RAM su thread background le cache disco di Vegeta/Mandra (anche senza sezioni auto),
            // così `fastFallbacksForName` ha sempre tutti i server pronti all'istante senza mai toccare il disco sul thread UI!
            if (vegetaAutoOn()) VegetaPlaylists.cached(cacheDir)
            if (mandraAutoOn()) MandraStreams.cached(cacheDir)
            // 1) subito, senza rete: playlist italiane Vegeta TV, catalogo automatico Mandra, playlist e partite gia' salvate
            if (hasAuto && warming.compareAndSet(false, true)) {
                try {
                    val local = ArrayList<List<Channel>>()
                    loadPlaylists().mapNotNullTo(local) { cachedPlaylist(it) }
                    if (vegetaAutoOn()) {
                        val vc = VegetaPlaylists.cached(cacheDir)
                        if (vc.isNotEmpty()) local.add(vc)
                    }
                    if (mandraAutoOn()) local.add(MandraStreams.cached(cacheDir))
                    warmCompute(LiveFixtures.current(), if (local.isEmpty()) emptyList() else sortedAll(local))
                } finally {
                    warming.set(false)
                }
            }
            // 2) aggiornamento da rete (al massimo ogni 3 minuti), dopo i primi fotogrammi della home;
            //    scarica anche le playlist, cosi' "Completa" si apre gia' pronta
            val now = System.currentTimeMillis()
            if (now - lastWarmNet < 3 * 60_000L) return@bg
            lastWarmNet = now
            val fx = if (hasAuto) fixturesNow(true) else null
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                loadPlaylistChannels { playlist, _, final ->
                    if (final && fx != null) bg { warmCompute(fx, playlist) }
                }
            }
          } finally {
            prefetching.set(false)
          }
        }
    }

    // Lavoro in background che non può mai chiudere l'app: un errore di rete/lettura viene ignorato
    private fun bg(block: () -> Unit) {
        Thread {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                block()
            } catch (_: Throwable) {
            }
        }.start()
    }

    // Esegue sul thread UI solo se la schermata esiste ancora; un errore nell'aggiornamento non chiude l'app
    private fun uiSafe(block: () -> Unit) = runOnUiThread {
        if (isFinishing || isDestroyed) return@runOnUiThread
        try {
            block()
        } catch (e: Exception) {
            android.util.Log.e("PEZ8", "aggiornamento interfaccia", e)
        }
    }

    private val bgFactory = java.util.concurrent.ThreadFactory { r ->
        Thread {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            r.run()
        }
    }

    private fun refreshHome() {
        // sezioni condivise dall'admin: le scarica (al massimo ogni 3 minuti) e aggiorna la home
        SharedSections.syncIfDue(prefs) {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                refreshHome()
                if (::adminView.isInitialized && currentView === adminView && adminEditing == null) refreshAdmin()
            }
        }
        prefetchLive()
        homeCards.removeAllViews()
        val secs = Sections.load(prefs)
        secs.forEach { sec ->
            homeCards.addView(
                homeCard(
                    Sections.iconRes(sec.icon), sec.name,
                    sec.description
                ) { showUser(sec.id) }
            )
        }
        val completaSources = activeCompletaSources().filter { it !is CompletaSource.AllMerged }
        val completaSub = when (completaSources.size) {
            0 -> "Nessuna playlist attiva"
            1 -> completaSources[0].name
            else -> "${completaSources.size} server/playlist disponibili"
        }
        homeCards.addView(homeCard(R.drawable.ic_tv, "Completa", completaSub) { openCompleta() })
    }

    // ---------- Completa: scelta playlist (stile "Explore all categories", 1 pulsante grande per riga) ----------

    private fun activeCompletaSources(): List<CompletaSource> {
        val out = ArrayList<CompletaSource>()
        val entries = loadPlaylistEntries()
        val vegetaOn = vegetaAutoOn()
        val mandraOn = mandraAutoOn()
        if ((entries.size + (if (vegetaOn) 1 else 0) + (if (mandraOn) 1 else 0)) >= 2) {
            out.add(CompletaSource.AllMerged)
        }
        entries.forEach { entry ->
            val cachedCount = cache[entry.url]?.size
            val sub = if (cachedCount != null) "$cachedCount canali italiani" else "Playlist M3U (solo canali italiani)"
            out.add(CompletaSource.UserPlaylist(entry, sub))
        }
        if (vegetaOn) {
            val vServers = VegetaPlaylists.cachedServers(cacheDir)
            val vChCount = VegetaPlaylists.cached(cacheDir).size
            val activeCount = vServers.count { it.working }
            val vSub = if (vServers.isNotEmpty() && vChCount > 0) {
                "$activeCount/${vServers.size} server · $vChCount canali italiani"
            } else {
                "Tutti i server Vegeta TV · solo canali italiani"
            }
            out.add(CompletaSource.Vegeta(vSub))
            // Aggiunge anche ogni singolo server di Vegeta TV come voce sfogliabile
            vServers.forEach { srv ->
                val flagLabel = srv.flags.ifBlank { "\uD83C\uDDEE\uD83C\uDDF9" }
                val countLabel = if (srv.channelCount > 0) " · ${srv.channelCount} canali IT" else ""
                val connLabel = formatConnBadge(srv.activeCons, srv.maxCons)
                out.add(CompletaSource.VegetaServer(srv, "$flagLabel$countLabel$connLabel"))
            }
        }
        if (mandraOn) {
            out.add(CompletaSource.Mandra("Catalogo canali italiani automatico"))
        }
        return out
    }

    private fun openCompleta() {
        val sources = activeCompletaSources()
        when {
            sources.size >= 2 -> showCompletaHub()
            sources.size == 1 -> showUser(null, source = sources[0], fromHub = false)
            else -> showUser(null, source = null, fromHub = false)
        }
    }

    private fun buildCompletaHub() {
        val bar = MaterialToolbar(this).apply {
            title = "Completa"
            setBackgroundColor(Color.TRANSPARENT)
            setNavigationIcon(R.drawable.ic_back)
            setNavigationIconTint(c(MR.attr.colorOnSurface))
            setTitleTextColor(c(MR.attr.colorOnSurface))
            setNavigationOnClickListener { goHome() }
        }

        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        completaHubList = list

        val heading = tv("Le tue playlist", 20f, c(MR.attr.colorOnSurface), true).apply {
            setPadding(dp(4), 0, dp(4), dp(14))
        }

        // Riquadro arrotondato che racchiude l'intestazione e i pulsanti grandi (1 per riga)
        val containerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(28).toFloat()
                setColor(c(MR.attr.colorSurfaceContainer))
            }
            clipToOutline = true
            setPadding(dp(16), dp(20), dp(16), dp(20))
            addView(heading, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(list, LinearLayout.LayoutParams(MATCH, WRAP))
        }

        val pageContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(24))
            addView(containerCard, LinearLayout.LayoutParams(MATCH, WRAP))
        }

        val scroll = ScrollView(this).apply {
            scrollbar()
            isFillViewport = true
            addView(pageContent)
        }

        completaHubView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(c(android.R.attr.colorBackground))
            addView(bar, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(scroll, lp(0, 1f))
        }
    }

    private fun populateCompletaHub(sources: List<CompletaSource>) {
        completaHubList.removeAllViews()
        val night = nightNow() == Configuration.UI_MODE_NIGHT_YES
        val palette = if (night) listOf(
            Color.rgb(62, 41, 59) to Color.rgb(143, 99, 137),
            Color.rgb(37, 51, 73) to Color.rgb(81, 109, 157),
            Color.rgb(39, 58, 36) to Color.rgb(85, 124, 78),
            Color.rgb(49, 41, 71) to Color.rgb(110, 94, 159),
            Color.rgb(68, 42, 48) to Color.rgb(143, 84, 97),
            Color.rgb(32, 58, 55) to Color.rgb(65, 122, 115)
        ) else listOf(
            Color.rgb(227, 193, 220) to Color.rgb(91, 109, 154),
            Color.rgb(189, 203, 234) to Color.rgb(75, 99, 150),
            Color.rgb(205, 229, 185) to Color.rgb(79, 116, 68),
            Color.rgb(204, 187, 233) to Color.rgb(98, 81, 148),
            Color.rgb(229, 191, 197) to Color.rgb(139, 78, 90),
            Color.rgb(188, 229, 223) to Color.rgb(59, 116, 109)
        )
        val textCol = if (night) Color.rgb(243, 237, 247) else Color.rgb(28, 27, 31)
        val subCol = if (night) Color.rgb(202, 196, 208) else Color.rgb(73, 69, 79)
        val iconCol = Color.WHITE
        val chevronCol = if (night) Color.rgb(203, 196, 208) else Color.rgb(58, 56, 64)

        sources.forEachIndexed { idx, src ->
            val (fill, badge) = palette[idx % palette.size]
            val btn = ExploreBannerTile(
                this,
                iconRes = src.iconRes,
                title = src.name,
                sub = src.subtitle,
                fillColor = fill,
                badgeColor = badge,
                textColor = textCol,
                subColor = subCol,
                iconColor = iconCol,
                chevronColor = chevronCol
            ) {
                showUser(null, source = src, fromHub = true, dir = NavDir.FORWARD)
            }
            completaHubList.addView(
                btn,
                LinearLayout.LayoutParams(MATCH, WRAP).apply {
                    if (idx > 0) topMargin = dp(12)
                }
            )
        }
    }

    private fun showCompletaHub(dir: NavDir = NavDir.FORWARD) {
        val sources = activeCompletaSources()
        if (sources.size < 2) {
            if (sources.size == 1) showUser(null, source = sources[0], fromHub = false, dir = dir)
            else showUser(null, source = null, fromHub = false, dir = dir)
            return
        }
        populateCompletaHub(sources)
        show(completaHubView, dir)
        if (vegetaAutoOn() && VegetaPlaylists.cachedServers(cacheDir).isEmpty() && !VegetaPlaylists.isFresh()) {
            bg {
                try { VegetaPlaylists.refresh(cacheDir) } catch (_: Exception) {}
                uiSafe {
                    if (::completaHubView.isInitialized && currentView === completaHubView) {
                        populateCompletaHub(activeCompletaSources())
                    }
                }
            }
        }
    }

    // ---------- Menu (pulsante in alto a destra della home) ----------

    // Menu PEZ8 con misure da dialog_settings.xml ed EchoBottomSheetStyle dell’APK Echo Expressive:
    // - MaterialButtonGroup.Connected con spacing="-4dp" e SideBarButton (animazione morph Material3Expressive al tocco!)
    // - Apertura con peekHeight = 512dp; quando espansa a tutto schermo, lo swipe verso il basso torna sempre a 512dp senza chiudersi.
    private fun showMenu() {
        val dialog = com.google.android.material.bottomsheet.BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.dialog_settings, null)

        fun openCategory(tab: Int) {
            dialog.dismiss()
            adminTab = tab
            showAdmin()
        }

        view.findViewById<View>(R.id.menuCloseButton).apply {
            ring(24)
            setOnClickListener { dialog.dismiss() }
        }

        view.findViewById<ImageView>(R.id.menuLogoImage).apply {
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, outline: android.graphics.Outline) {
                    outline.setOval(0, 0, v.width, v.height)
                }
            }
            clipToOutline = true
        }

        val shortcuts = view.findViewById<View>(R.id.menuFloatingShortcuts)
        view.findViewById<View>(R.id.menuPlaylistShortcut).ring(20).setOnClickListener { openCategory(3) }
        view.findViewById<View>(R.id.menuAppearanceShortcut).ring(20).setOnClickListener { openCategory(1) }

        // Gruppo 1: Impostazioni
        view.findViewById<View>(R.id.menuPlayer).setOnClickListener { openCategory(0) }
        view.findViewById<View>(R.id.menuLookAndFeel).setOnClickListener { openCategory(1) }
        view.findViewById<View>(R.id.menuOther).setOnClickListener { openCategory(2) }

        // Riga divisa 1: Sezioni + ingranaggio
        view.findViewById<View>(R.id.menuSections).setOnClickListener { openCategory(2) }
        view.findViewById<View>(R.id.menuAddSection).setOnClickListener {
            dialog.dismiss()
            adminTab = 2
            showAdmin()
            ui.post { sectionDialog(null) }
        }

        // Riga divisa 2: Playlist + pulsante "+"
        view.findViewById<View>(R.id.menuPlaylists).setOnClickListener { openCategory(3) }
        view.findViewById<View>(R.id.menuAddPlaylist).setOnClickListener {
            dialog.dismiss()
            adminTab = 3
            showAdmin()
            ui.post { addPlaylistDialog() }
        }

        // Gruppo 2: Informazioni
        view.findViewById<View>(R.id.menuLanguage).setOnClickListener {
            dialog.dismiss()
            toast("Lingua attiva: Italiano")
        }
        view.findViewById<View>(R.id.menuGuide).setOnClickListener {
            dialog.dismiss()
            showGuideDialog()
        }

        val pkg = try { packageManager.getPackageInfo(packageName, 0) } catch (_: Exception) { null }
        val verName = pkg?.versionName ?: "1.0"
        val buildNum = pkg?.longVersionCode ?: 0L

        view.findViewById<com.google.android.material.button.MaterialButton>(R.id.menuUpdates).apply {
            text = if (buildNum > 0L) "Aggiornamenti · build $buildNum" else "Aggiornamenti"
            setOnClickListener {
                dialog.dismiss()
                toast("Controllo aggiornamenti…")
                Updater.check(this@MainActivity, manual = true)
            }
        }
        view.findViewById<View>(R.id.menuAbout).setOnClickListener {
            openCategory(4)
        }

        view.findViewById<TextView>(R.id.menuVersion).apply {
            text = if (buildNum > 0L) "v$verName ($buildNum)" else "v$verName"
            setOnClickListener {
                toast("PEZ8 v$verName · build $buildNum")
            }
        }

        dialog.setContentView(view)
        dialog.setOnShowListener {
            dialog.setCanceledOnTouchOutside(true)
            dialog.window?.let { w ->
                WindowInsetsControllerCompat(w, w.decorView).isAppearanceLightStatusBars = false
            }
            val sheet = dialog.findViewById<FrameLayout>(MR.id.design_bottom_sheet) ?: return@setOnShowListener
            sheet.layoutParams = sheet.layoutParams.apply { height = ViewGroup.LayoutParams.MATCH_PARENT }
            fun pinShortcutsToVisibleBottom() {
                val parent = sheet.parent as? View ?: return
                if (parent.height == 0 || view.height == 0) return
                val nav = ViewCompat.getRootWindowInsets(parent)
                    ?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: lastSystemInsets.bottom
                val visibleBottom = parent.height - nav - sheet.top - view.top
                shortcuts.translationY = (visibleBottom - view.height).coerceAtMost(0).toFloat()
            }
            view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> pinShortcutsToVisibleBottom() }
            dialog.behavior.apply {
                // EchoBottomSheetStyle usa esattamente peekHeight = 512dp (e su TV 90% dello schermo).
                // Quando è espanso a tutto schermo (STATE_EXPANDED), disattiviamo isHideable così uno swipe
                // verso il basso riporta SEMPRE il menu alla dimensione d'apertura (512dp) senza chiuderlo.
                isFitToContents = true
                skipCollapsed = false
                peekHeight = if (isTelevision()) (resources.displayMetrics.heightPixels * 0.90f).toInt() else dp(512)
                isHideable = true
                state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_COLLAPSED
                addBottomSheetCallback(object : com.google.android.material.bottomsheet.BottomSheetBehavior.BottomSheetCallback() {
                    override fun onStateChanged(bottomSheet: View, newState: Int) {
                        pinShortcutsToVisibleBottom()
                        when (newState) {
                            com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED -> {
                                isHideable = false
                            }
                            com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_COLLAPSED -> {
                                isHideable = true
                                dialog.setCanceledOnTouchOutside(true)
                            }
                            else -> {}
                        }
                    }
                    override fun onSlide(bottomSheet: View, slideOffset: Float) {
                        pinShortcutsToVisibleBottom()
                    }
                })
            }
            view.post { pinShortcutsToVisibleBottom() }
        }
        dialog.show()
    }

    private fun showGuideDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Guida rapida")
            .setMessage(
                "• Home: tocca una sezione per guardare canali o eventi live, oppure apri Completa per sfogliare le playlist.\n\n" +
                "• Menu Impostazioni (in alto a destra): scorri verso l'alto per espanderlo a tutto schermo.\n\n" +
                "• Aspetto e stile: scegli il tema, un colore personalizzato, il nero profondo AMOLED e la barra sfumata.\n\n" +
                "• Playlist e Sezioni: usa il tasto + per aggiungere subito una playlist M3U o creare sezioni personalizzate."
            )
            .setPositiveButton("Chiudi", null)
            .show()
    }

    // Android TV / box con telecomando
    private fun isTelevision(): Boolean {
        val pm = packageManager
        return pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
            (resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
    }

    private fun stopUserSession() {
        // uscendo da "Completa"/sezione: i caricamenti e i filtri ancora in corso non devono toccare l'interfaccia
        loadGen++
        liveBuildGen++
        filterGen++
        playGen++
        cancelStreamRecovery()
        fallbackQueue.clear()
        ui.removeCallbacks(filterRun)
        ui.removeCallbacks(hideRun)
        channelList.stopScroll()
        currentUrl = ""   // un errore in ritardo non deve far ripartire il canale mentre si cambia schermata
        stopActivePlayer()   // libera subito decoder e connessione del canale lasciato
        if (fullscreen) setFullscreen(false)
        currentChannel = null
        updateStreamControls()
    }

    private fun leaveUser() {
        if (userSection == null && fromCompletaHub && activeCompletaSources().size >= 2) {
            stopUserSession()
            completaSource = null
            fromCompletaHub = false
            showCompletaHub(dir = NavDir.BACK)
        } else {
            goHome(dir = NavDir.BACK)
        }
    }

    private fun goHome(dir: NavDir = NavDir.BACK) {
        stopUserSession()
        completaSource = null
        fromCompletaHub = false
        refreshHome()
        show(homeView, dir)
    }

    // ---------- Player in stile YouTube ----------

    // CookieJar leggero in RAM per sessioni HLS/TS (ripulito al cambio canale)
    private val playerCookies = ConcurrentHashMap<String, MutableList<Cookie>>()
    private val playerCookieJar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            if (cookies.isEmpty()) return
            val host = url.host.lowercase(Locale.ROOT)
            val list = playerCookies.getOrPut(host) { Collections.synchronizedList(ArrayList()) }
            synchronized(list) {
                for (c in cookies) {
                    list.removeAll { it.name == c.name && it.path == c.path }
                    if (c.expiresAt > System.currentTimeMillis()) list.add(c)
                }
            }
        }
        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val host = url.host.lowercase(Locale.ROOT)
            val now = System.currentTimeMillis()
            val out = ArrayList<Cookie>()
            for ((k, list) in playerCookies) {
                if (host == k || host.endsWith(".$k")) {
                    synchronized(list) {
                        val it = list.iterator()
                        while (it.hasNext()) {
                            val c = it.next()
                            if (c.expiresAt <= now) it.remove()
                            else if (c.matches(url)) out.add(c)
                        }
                    }
                }
            }
            return out
        }
    }

    // Rinnovo silenzioso dei token 302 Xtream HLS (solo HLS puro, zero fallback/splice TS):
    // - Rinnova di nascosto il token su root sia per la playlist .m3u8 sia per i segmenti .ts/.aac/.m4s
    //   quando il server risponde 401/403/404/410/5xx (es. kick max_connections).
    // - Mappa solo sullo STESSO segmento esatto (mai hlsLatestSegmentUrl su un altro segmento, che
    //   causava scatti/lag di PTS e crash MediaCodec dopo qualche minuto).
    @Volatile private var hlsRootUrl: String = ""
    @Volatile private var hlsInitialRedirectUrl: String = ""
    @Volatile private var hlsActiveRedirectUrl: String = ""
    @Volatile private var hlsInitialBasePrefix: String = ""
    @Volatile private var hlsActiveBasePrefix: String = ""
    @Volatile private var hlsActiveEdgeAuthority: String = ""
    @Volatile private var hlsMaxSeenMediaSeq: Long = -1L
    @Volatile private var hlsMaxDeliveredMediaSeq: Long = -1L
    @Volatile private var hlsLastValidM3u8: String = ""
    @Volatile private var hlsLastValidM3u8At: Long = 0L
    @Volatile private var hlsLastRenewAt: Long = 0L
    @Volatile private var hlsPendingDiscontinuitySeq: Long = -1L
    private val hlsRenewLock = Any()
    private val hlsSegBySeq = ConcurrentHashMap<Long, String>()
    private val hlsSegByName = ConcurrentHashMap<String, String>()
    private val hlsSeqByUrl = ConcurrentHashMap<String, Long>()
    private val hlsDeliveredSegNames: MutableSet<String> =
        Collections.synchronizedSet(object : LinkedHashSet<String>() {
            override fun add(element: String): Boolean {
                val added = super.add(element)
                while (size > 96) {
                    val it = iterator()
                    if (it.hasNext()) {
                        it.next()
                        it.remove()
                    } else break
                }
                return added
            }
        })

    // Diagnostica flusso in tempo reale ("Statistiche flusso" in Impostazioni › Generali)
    @Volatile private var statsRebufCount: Int = 0
    @Volatile private var statsDropCount: Int = 0
    @Volatile private var statsTokenRenews: Int = 0
    @Volatile private var statsBitrateKbps: Long = 0L
    @Volatile private var statsVideoSize: String = ""
    @Volatile private var statsLastEvent: String = "OK"
    private lateinit var statsView: TextView

    private val m3u8UriAttrRe = Regex("""URI="([^"]+)"""")
    private val m3u8MediaSeqRe = Regex("""#EXT-X-MEDIA-SEQUENCE:(\d+)""")
    private val trailingDigitsRe = Regex("""(\d+)(?=\.[A-Za-z0-9]+$)""")

    private fun dirPrefix(u: HttpUrl): String {
        val s = u.newBuilder().query(null).fragment(null).build().toString()
        val slash = s.lastIndexOf('/')
        return if (slash > 8) s.substring(0, slash + 1) else "$s/"
    }

    private fun segFileName(urlStr: String): String =
        urlStr.substringBefore('?').substringBefore('#').substringAfterLast('/')

    private fun segTailNumber(urlStr: String): Long? =
        trailingDigitsRe.find(segFileName(urlStr))?.groupValues?.get(1)?.toLongOrNull()

    private fun readM3u8Text(resp: Response): String {
        val bytes = resp.body?.bytes() ?: return ""
        return if (resp.header("Content-Encoding").equals("gzip", ignoreCase = true)) {
            try {
                GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes().toString(Charsets.UTF_8) }
            } catch (_: Exception) {
                bytes.toString(Charsets.UTF_8)
            }
        } else {
            bytes.toString(Charsets.UTF_8)
        }
    }

    private fun edgeAuthority(u: HttpUrl): String = "${u.host.lowercase(Locale.ROOT)}:${u.port}"

    private fun isPerSegmentMetaTag(trimmed: String): Boolean =
        trimmed.startsWith("#EXTINF", ignoreCase = true) ||
            trimmed.startsWith("#EXT-X-BYTERANGE", ignoreCase = true) ||
            trimmed.startsWith("#EXT-X-PROGRAM-DATE-TIME", ignoreCase = true) ||
            trimmed.startsWith("#EXT-X-DISCONTINUITY", ignoreCase = true)

    /**
     * Assolutizza gli URL relativi e protegge la continuità temporale sui pannelli Xtream multi-nodo:
     * - Se un rinnovo 302 atterra su un nodo sfasato indietro di 1-2 segmenti (stessi segmenti già scaricati),
     *   taglia in testa i segmenti già consegnati a ExoPlayer (zero replay degli stessi 5 secondi!) oppure,
     *   se l'intera finestra del nuovo nodo è ancora dietro, restituisce l'ultima playlist valida finché
     *   il nuovo nodo non raggiunge il punto corrente (assorbito dai 16-22s di buffer in RAM).
     * - Se il rinnovo cambia nodo edge (host:port diverso), inserisce lo standard `#EXT-X-DISCONTINUITY`
     *   sul primo nuovo segmento così il decoder riallinea i timestamp PTS senza scatti né salti.
     */
    private fun absolutizeAndIndexM3u8(
        body: String,
        baseUrl: HttpUrl,
        switchedEdgeNode: Boolean = false,
        afterTokenRenew: Boolean = false
    ): String {
        val mediaSeqMatch = m3u8MediaSeqRe.find(body)
        val baseMediaSeq = mediaSeqMatch?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val isMediaPlaylist = body.contains("#EXTINF", ignoreCase = true)
        if (!isMediaPlaylist) {
            val sb = StringBuilder(body.length + 128)
            for (rawLine in body.lineSequence()) {
                val line = rawLine.trimEnd('\r')
                val t = line.trim()
                when {
                    t.isEmpty() -> {}
                    t.startsWith("#") -> {
                        if (t.contains("URI=\"")) {
                            sb.append(
                                m3u8UriAttrRe.replace(line) { m ->
                                    val rel = m.groupValues[1]
                                    val abs = baseUrl.resolve(rel)?.toString() ?: rel
                                    "URI=\"$abs\""
                                }
                            )
                        } else sb.append(line)
                    }
                    else -> sb.append(baseUrl.resolve(t)?.toString() ?: t)
                }
                sb.append('\n')
            }
            return sb.toString()
        }

        class SegEntry(val seq: Long, val metaLines: List<String>, val absUrl: String, val fileName: String)

        val headerLines = ArrayList<String>()
        val footerLines = ArrayList<String>()
        val pendingMeta = ArrayList<String>()
        val entries = ArrayList<SegEntry>()
        var curSeq = baseMediaSeq

        for (rawLine in body.lineSequence()) {
            val line = rawLine.trimEnd('\r')
            val t = line.trim()
            if (t.isEmpty()) continue
            if (t.startsWith("#")) {
                val rewritten = if (t.contains("URI=\"")) {
                    m3u8UriAttrRe.replace(line) { m ->
                        val rel = m.groupValues[1]
                        val abs = baseUrl.resolve(rel)?.toString() ?: rel
                        "URI=\"$abs\""
                    }
                } else line
                when {
                    t.startsWith("#EXT-X-MEDIA-SEQUENCE", ignoreCase = true) -> {} // scritto con valore aggiornato
                    isPerSegmentMetaTag(t) -> pendingMeta.add(rewritten)
                    entries.isEmpty() && pendingMeta.isEmpty() -> headerLines.add(rewritten)
                    t.startsWith("#EXT-X-ENDLIST", ignoreCase = true) -> footerLines.add(rewritten)
                    else -> pendingMeta.add(rewritten)
                }
            } else {
                val abs = baseUrl.resolve(t)?.toString() ?: t
                val fn = segFileName(abs)
                entries.add(SegEntry(curSeq, ArrayList(pendingMeta), abs, fn))
                pendingMeta.clear()
                curSeq++
            }
        }
        footerLines.addAll(pendingMeta)

        // Indicizza sempre tutti i segmenti del nuovo token (serve anche a resolveRenewedSegmentUrl)
        for (e in entries) {
            hlsSegBySeq[e.seq] = e.absUrl
            hlsSeqByUrl[e.absUrl] = e.seq
            if (e.fileName.isNotEmpty()) hlsSegByName[e.fileName] = e.absUrl
        }
        if (hlsSegBySeq.size > 120) {
            val cutoff = curSeq - 60L
            val itSeq = hlsSegBySeq.keys.iterator()
            while (itSeq.hasNext()) if (itSeq.next() < cutoff) itSeq.remove()
            val itUrl = hlsSeqByUrl.entries.iterator()
            while (itUrl.hasNext()) if (itUrl.next().value < cutoff) itUrl.remove()
            if (hlsSegByName.size > 160) hlsSegByName.clear()
        }

        if (entries.isEmpty()) return body

        // Se un rinnovo ci ha spostato su un nodo leggermente indietro (anche dietro lo stesso reverse proxy!):
        // 1) se TUTTA la playlist è dietro all'ultima sequenza già vista o già scaricata (entro 10 segmenti),
        //    mantieni in attesa l'ultima playlist valida finché il nodo non raggiunge il punto corrente
        //    (assorbito dai ~20s di buffer in RAM: così 2+ dispositivi restano collegati insieme con rebuf:0 drop:0!)
        val prevMaxSeq = hlsMaxSeenMediaSeq
        val maxDelivSeq = hlsMaxDeliveredMediaSeq
        val lastEntrySeq = entries.last().seq
        val smallBackwardStep = prevMaxSeq >= 0L && lastEntrySeq < prevMaxSeq && (prevMaxSeq - lastEntrySeq) <= 10L
        val allBehindDelivered = maxDelivSeq >= 0L && lastEntrySeq <= maxDelivSeq && (maxDelivSeq - lastEntrySeq) <= 10L
        val allAlreadyDelivered = entries.all { it.fileName.isNotEmpty() && it.fileName in hlsDeliveredSegNames }
        if ((smallBackwardStep || allBehindDelivered || allAlreadyDelivered) && hlsLastValidM3u8.isNotEmpty()) {
            return hlsLastValidM3u8
        }

        // 2) Taglia dalla testa i segmenti già scaricati SOLO se c'è un vero cambio di nodo edge
        //    (NON inserire mai #EXT-X-DISCONTINUITY su normali rinnovi dello stesso flusso perché
        //    resetta TsExtractor/MediaCodec a metà GOP e blocca il video lasciando andare l'audio!)
        var startIdx = 0
        if (switchedEdgeNode) {
            while (startIdx < entries.size - 1) {
                val e = entries[startIdx]
                val alreadySeen = (e.fileName.isNotEmpty() && e.fileName in hlsDeliveredSegNames) ||
                    (maxDelivSeq >= 0L && e.seq <= maxDelivSeq && (maxDelivSeq - e.seq) <= 10L)
                if (alreadySeen) startIdx++ else break
            }
            hlsPendingDiscontinuitySeq = entries[startIdx].seq
        }

        val kept = if (startIdx > 0) entries.subList(startIdx, entries.size) else entries
        val effectiveMediaSeq = kept.first().seq
        if (kept.last().seq > hlsMaxSeenMediaSeq || (prevMaxSeq - kept.last().seq) > 8L) {
            hlsMaxSeenMediaSeq = kept.last().seq
        }

        val discSeq = hlsPendingDiscontinuitySeq
        val sb = StringBuilder(body.length + 256)
        var mediaSeqEmitted = false
        for (h in headerLines) {
            sb.append(h).append('\n')
            if (h.startsWith("#EXT-X-TARGETDURATION", ignoreCase = true) && !mediaSeqEmitted) {
                sb.append("#EXT-X-MEDIA-SEQUENCE:").append(effectiveMediaSeq).append('\n')
                mediaSeqEmitted = true
            }
        }
        if (!mediaSeqEmitted) {
            sb.append("#EXT-X-MEDIA-SEQUENCE:").append(effectiveMediaSeq).append('\n')
        }
        var discPresentInWindow = false
        for (e in kept) {
            val hasDisc = e.metaLines.any { it.trim().startsWith("#EXT-X-DISCONTINUITY", ignoreCase = true) }
            if (e.seq == discSeq) {
                discPresentInWindow = true
                if (!hasDisc) sb.append("#EXT-X-DISCONTINUITY\n")
            }
            for (m in e.metaLines) sb.append(m).append('\n')
            sb.append(e.absUrl).append('\n')
        }
        if (discSeq >= 0L && !discPresentInWindow && effectiveMediaSeq > discSeq) {
            hlsPendingDiscontinuitySeq = -1L
        }
        for (f in footerLines) sb.append(f).append('\n')
        val out = sb.toString()
        hlsLastValidM3u8 = out
        return out
    }

    private fun buildM3u8Response(orig: Response, rewritten: String): Response =
        orig.newBuilder()
            .removeHeader("Content-Encoding")
            .removeHeader("Content-Length")
            .body(rewritten.toResponseBody("application/vnd.apple.mpegurl; charset=utf-8".toMediaType()))
            .build()

    private fun isRecoverableHttpStatus(code: Int): Boolean =
        code == 401 || code == 403 || code == 404 || code == 410 ||
            code == 429 || code == 500 || code == 502 || code == 503 || code == 504

    // Rinnova il token sulla root HLS usando un client gemello senza interceptor (evita ricorsione),
    // con cooldown anti-storm (min 2.5s tra un rinnovo e l'altro per non saturare la linea in un loop
    // tipo tok:374!) e verifica generazione attiva (interrompe subito se l'utente ha cambiato canale).
    private fun renewHlsSessionSync(templateReq: Request, root: String, triggerReason: String): String? {
        if (hlsRootUrl != root) return null
        synchronized(hlsRenewLock) {
            if (hlsRootUrl != root) return null
            val now = SystemClock.elapsedRealtime()
            // Se un altro thread (es. playlist + segmento in parallelo) ha appena rinnovato la sessione,
            // riusa direttamente l'ultima playlist fresca senza fare un nuovo 302 sul server!
            if (now - hlsLastRenewAt < 2_500L && hlsLastValidM3u8.isNotEmpty() && now - hlsLastValidM3u8At < 4_000L) {
                return hlsLastValidM3u8
            }
            hlsLastRenewAt = now
            val rootHttpUrl = root.toHttpUrlOrNull() ?: return null
            val reqRoot = templateReq.newBuilder()
                .url(rootHttpUrl)
                .removeHeader("Range")
                .build()
            val fresh = try {
                rawPlayerOkHttp.newCall(reqRoot).execute()
            } catch (_: IOException) {
                return null
            }
            fresh.use { r ->
                if (hlsRootUrl != root) return null
                if (!r.isSuccessful) {
                    statsLastEvent = "Rinnovo fallito HTTP ${r.code}"
                    return null
                }
                val text = readM3u8Text(r)
                if (!text.contains("#EXTM3U")) {
                    statsLastEvent = "Rinnovo non M3U8"
                    return null
                }
                val freshUrl = r.request.url
                // Se riautenticando su root siamo su una master playlist, seguiamo anche la prima variante
                val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList()
                if (lines.isNotEmpty() && lines.first().substringBefore('?').lowercase(Locale.ROOT).endsWith(".m3u8")) {
                    val variantHttpUrl = freshUrl.resolve(lines.first())
                    if (variantHttpUrl != null && hlsRootUrl == root) {
                        val vr = try {
                            rawPlayerOkHttp.newCall(reqRoot.newBuilder().url(variantHttpUrl).build()).execute()
                        } catch (_: IOException) {
                            null
                        }
                        vr?.use { vResp ->
                            if (hlsRootUrl != root) return null
                            if (vResp.isSuccessful) {
                                val vText = readM3u8Text(vResp)
                                if (vText.contains("#EXTM3U")) {
                                    val vFinal = vResp.request.url
                                    val newEdge = edgeAuthority(vFinal)
                                    val prevEdge = hlsActiveEdgeAuthority
                                    val switched = prevEdge.isNotEmpty() && prevEdge != newEdge
                                    hlsActiveEdgeAuthority = newEdge
                                    hlsActiveRedirectUrl = vFinal.toString()
                                    hlsActiveBasePrefix = dirPrefix(vFinal)
                                    val out = absolutizeAndIndexM3u8(
                                        vText, vFinal, switchedEdgeNode = switched, afterTokenRenew = true
                                    )
                                    hlsLastValidM3u8At = SystemClock.elapsedRealtime()
                                    statsTokenRenews++
                                    statsLastEvent = triggerReason + (if (switched) " [nodo]" else "")
                                    return out
                                }
                            }
                        }
                    }
                }
                val newEdge = edgeAuthority(freshUrl)
                val prevEdge = hlsActiveEdgeAuthority
                val switched = prevEdge.isNotEmpty() && prevEdge != newEdge
                hlsActiveEdgeAuthority = newEdge
                hlsActiveRedirectUrl = freshUrl.toString()
                hlsActiveBasePrefix = dirPrefix(freshUrl)
                val out = absolutizeAndIndexM3u8(
                    text, freshUrl, switchedEdgeNode = switched, afterTokenRenew = true
                )
                hlsLastValidM3u8At = SystemClock.elapsedRealtime()
                statsTokenRenews++
                statsLastEvent = triggerReason + (if (switched) " [nodo]" else "")
                return out
            }
        }
    }

    private fun markSegmentDelivered(segUrl: String, originalReqUrl: String = "") {
        val fn = segFileName(segUrl)
        if (fn.isNotEmpty()) hlsDeliveredSegNames.add(fn)
        val seq = hlsSeqByUrl[segUrl]
            ?: (if (originalReqUrl.isNotEmpty()) hlsSeqByUrl[originalReqUrl] else null)
        if (seq != null && seq > hlsMaxDeliveredMediaSeq) {
            hlsMaxDeliveredMediaSeq = seq
        }
    }

    private fun resolveRenewedSegmentUrl(failedUrl: String): String? {
        val knownSeq = hlsSeqByUrl[failedUrl]
        if (knownSeq != null) {
            hlsSegBySeq[knownSeq]?.let { if (it != failedUrl) return it }
        }
        val fn = segFileName(failedUrl)
        if (fn.isNotEmpty()) {
            hlsSegByName[fn]?.let { if (it != failedUrl) return it }
        }
        val num = segTailNumber(failedUrl)
        if (num != null) {
            hlsSegBySeq[num]?.let { if (it != failedUrl) return it }
            for ((k, v) in hlsSegByName) {
                if (segTailNumber(k) == num && v != failedUrl) return v
            }
        }
        val oldPref = hlsInitialBasePrefix
        val newPref = hlsActiveBasePrefix
        if (oldPref.isNotEmpty() && newPref.isNotEmpty() && oldPref != newPref && failedUrl.startsWith(oldPref)) {
            return newPref + failedUrl.removePrefix(oldPref)
        }
        // Mai restituire un segmento diverso (es. l'ultimo della playlist): causerebbe salti PTS e scatti/crash!
        return null
    }

    private val xtreamStreamInterceptor = Interceptor { chain ->
        val req = chain.request()
        val reqUrl = req.url.toString()

        val root = hlsRootUrl
        if (root.isEmpty()) return@Interceptor chain.proceed(req)

        // 1) Richiesta iniziale verso la root HLS: indicizza subito numeri di sequenza e prefisso post-302
        if (reqUrl == root) {
            val resp = chain.proceed(req)
            if (resp.isSuccessful) {
                val finalUrl = resp.request.url
                val finalStr = finalUrl.toString()
                val text = readM3u8Text(resp)
                if (text.contains("#EXTM3U")) {
                    hlsActiveEdgeAuthority = edgeAuthority(finalUrl)
                    if (finalStr != root) {
                        hlsInitialRedirectUrl = finalStr
                        hlsActiveRedirectUrl = finalStr
                        hlsInitialBasePrefix = dirPrefix(finalUrl)
                        hlsActiveBasePrefix = hlsInitialBasePrefix
                    } else {
                        hlsInitialBasePrefix = dirPrefix(finalUrl)
                        hlsActiveBasePrefix = hlsInitialBasePrefix
                    }
                    return@Interceptor buildM3u8Response(resp, absolutizeAndIndexM3u8(text, finalUrl))
                }
                return@Interceptor buildM3u8Response(resp, text)
            }
            return@Interceptor resp
        }

        val cleanLow = reqUrl.substringBefore('?').lowercase(Locale.ROOT)
        val initRedir = hlsInitialRedirectUrl
        val isPlaylistPoll = cleanLow.endsWith(".m3u8") || (initRedir.isNotEmpty() && reqUrl == initRedir)

        // 2) Refresh periodico della playlist HLS (.m3u8)
        if (isPlaylistPoll) {
            val active = if (initRedir.isNotEmpty() && reqUrl == initRedir) {
                hlsActiveRedirectUrl.ifEmpty { reqUrl }
            } else {
                val oldP = hlsInitialBasePrefix
                val newP = hlsActiveBasePrefix
                if (oldP.isNotEmpty() && newP.isNotEmpty() && oldP != newP && reqUrl.startsWith(oldP)) {
                    newP + reqUrl.removePrefix(oldP)
                } else reqUrl
            }
            val activeHttpUrl = if (active != reqUrl) active.toHttpUrlOrNull() else null
            val forwarded = if (activeHttpUrl != null) req.newBuilder().url(activeHttpUrl).build() else req
            val resp = try {
                chain.proceed(forwarded)
            } catch (ioe: IOException) {
                val renewed = renewHlsSessionSync(req, root, "Token HLS rinnovato (rete)")
                if (renewed != null) {
                    return@Interceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(renewed.toResponseBody("application/vnd.apple.mpegurl; charset=utf-8".toMediaType()))
                        .build()
                }
                throw ioe
            }
            if (!isRecoverableHttpStatus(resp.code) && resp.isSuccessful) {
                val body = readM3u8Text(resp)
                if (body.contains("#EXTM3U")) {
                    val fUrl = resp.request.url
                    val newEdge = edgeAuthority(fUrl)
                    val prevEdge = hlsActiveEdgeAuthority
                    val switched = prevEdge.isNotEmpty() && prevEdge != newEdge
                    hlsActiveEdgeAuthority = newEdge
                    if (hlsInitialRedirectUrl.isEmpty() && fUrl.toString() != root) {
                        hlsInitialRedirectUrl = fUrl.toString()
                        hlsActiveRedirectUrl = fUrl.toString()
                        hlsInitialBasePrefix = dirPrefix(fUrl)
                        hlsActiveBasePrefix = hlsInitialBasePrefix
                    }
                    return@Interceptor buildM3u8Response(resp, absolutizeAndIndexM3u8(body, fUrl, switchedEdgeNode = switched))
                }
            }
            val prevCode = resp.code
            resp.close()
            val renewed = renewHlsSessionSync(req, root, "Token 302 rinnovato (HTTP $prevCode)")
            if (renewed != null) {
                return@Interceptor Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(renewed.toResponseBody("application/vnd.apple.mpegurl; charset=utf-8".toMediaType()))
                    .build()
            }
            val rootFallback = root.toHttpUrlOrNull() ?: throw IOException("Root HLS non valida")
            return@Interceptor chain.proceed(req.newBuilder().url(rootFallback).build())
        }

        // 3) Download dei segmenti video HLS (.ts / .aac / .m4s):
        // se un altro utente invalida il token a metà visione e il segmento dà 401/403/404/5xx
        // (ERROR_CODE_IO_BAD_HTTP_STATUS), rinnova di nascosto il token su root e scarica il
        // segmento corrispondente col nuovo token senza mai far andare in errore ExoPlayer!
        val mappedInitial = run {
            val oldPref = hlsInitialBasePrefix
            val newPref = hlsActiveBasePrefix
            if (oldPref.isNotEmpty() && newPref.isNotEmpty() && oldPref != newPref && reqUrl.startsWith(oldPref)) {
                newPref + reqUrl.removePrefix(oldPref)
            } else reqUrl
        }
        val mappedHttpUrl = if (mappedInitial != reqUrl) mappedInitial.toHttpUrlOrNull() else null
        val segReq = if (mappedHttpUrl != null) req.newBuilder().url(mappedHttpUrl).build() else req
        val segResp = try {
            chain.proceed(segReq)
        } catch (ioe: IOException) {
            val renewed = renewHlsSessionSync(req, root, "Segmento HLS recuperato (rete)")
            if (renewed != null) {
                val retrySegUrl = resolveRenewedSegmentUrl(reqUrl)
                val retryHttpUrl = retrySegUrl?.toHttpUrlOrNull()
                if (retrySegUrl != null && retryHttpUrl != null) {
                    val rResp = chain.proceed(req.newBuilder().url(retryHttpUrl).build())
                    if (rResp.isSuccessful) markSegmentDelivered(retrySegUrl, reqUrl)
                    return@Interceptor rResp
                }
            }
            throw ioe
        }

        val isTsSegment = cleanLow.endsWith(".ts")
        val cTypeLow = (segResp.header("Content-Type") ?: "").lowercase(Locale.ROOT)
        val cLen = segResp.body?.contentLength() ?: -1L
        val fakeTs200 = segResp.isSuccessful && isTsSegment && (cLen == 0L || "text/html" in cTypeLow || "application/json" in cTypeLow)

        if (isRecoverableHttpStatus(segResp.code) || fakeTs200) {
            val badCode = if (fakeTs200) 503 else segResp.code
            segResp.close()
            val renewed = renewHlsSessionSync(req, root, "Segmento HLS rinnovato (HTTP $badCode)")
            if (renewed != null) {
                val retrySegUrl = resolveRenewedSegmentUrl(reqUrl) ?: resolveRenewedSegmentUrl(mappedInitial)
                val retryHttpUrl = retrySegUrl?.toHttpUrlOrNull()
                if (retrySegUrl != null && retryHttpUrl != null) {
                    val healedResp = chain.proceed(req.newBuilder().url(retryHttpUrl).build())
                    val healedType = (healedResp.header("Content-Type") ?: "").lowercase(Locale.ROOT)
                    val healedLen = healedResp.body?.contentLength() ?: -1L
                    val healedValid = healedResp.isSuccessful && (!isTsSegment || (healedLen != 0L && "text/html" !in healedType))
                    if (healedValid) {
                        markSegmentDelivered(retrySegUrl, reqUrl)
                        return@Interceptor healedResp
                    }
                    healedResp.close()
                }
            }
            // Se anche dopo il rinnovo il segmento non è stato mappato, restituisci subito errore sintetico
            // solo se il server non usa cookie di sessione o se l'utente ha cambiato canale (evita attese doppie)
            if (hlsRootUrl != root) throw IOException("Canale cambiato")
            return@Interceptor Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(badCode)
                .message("Segment unavailable")
                .body("".toResponseBody(null))
                .build()
        }

        if (segResp.isSuccessful) {
            markSegmentDelivered(segResp.request.url.toString(), reqUrl)
        }
        segResp
    }

    // Client base condiviso (stesso pool TCP e stessi cookie) usato dall'interceptor per rinnovi interni:
    // callTimeout stretto (14s) così nessuna chiamata di rinnovo/segmento su un nodo bloccato può mai
    // paralizzare i cambi canale successivi!
    private val rawPlayerOkHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .connectionPool(ConnectionPool(8, 1, TimeUnit.MINUTES))
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .connectTimeout(7, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .callTimeout(14, TimeUnit.SECONDS)
            .cookieJar(playerCookieJar)
            .build()
    }

    // Client OkHttp diretto con auto-rinnovo trasparente token HLS (100% HLS, zero fallback TS)
    private val playerOkHttp: OkHttpClient by lazy {
        rawPlayerOkHttp.newBuilder()
            .addInterceptor(xtreamStreamInterceptor)
            .build()
    }

    // Interrompe istantaneamente ogni chiamata HTTP/rinnovo in volo del vecchio canale e rilascia
    // le socket idle nel ConnectionPool (fondamentale sui pannelli Xtream con max_connections = 1,
    // altrimenti cambiare canale dopo una lunga partita lascia tutti i canali in caricamento infinito!).
    private fun abortPlayerHttpCalls() {
        try {
            playerOkHttp.dispatcher.cancelAll()
            rawPlayerOkHttp.dispatcher.cancelAll()
            rawPlayerOkHttp.connectionPool.evictAll()
        } catch (_: Exception) {
        }
    }

    // Factory HTTP unica (OkHttp diretto): intestazioni e User-Agent si cambiano per ogni canale
    private val httpFactory: OkHttpDataSource.Factory by lazy {
        OkHttpDataSource.Factory(playerOkHttp)
            .setUserAgent("VLC/3.0.20 LibVLC/3.0.20")
    }
    private lateinit var dsFactory: DefaultDataSource.Factory
    private lateinit var hlsFactory: HlsMediaSource.Factory

    private val loadErrorPolicy = object : DefaultLoadErrorHandlingPolicy(4) {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            val code = (loadErrorInfo.exception as? HttpDataSource.InvalidResponseCodeException)?.responseCode
            // All'avvio: su 401/410 fail-fast immediato; su 403/404/502/503/509 consente 2 retry rapidi (350ms)
            // così se un 2° dispositivo apre il canale sulla stessa linea mentre il 1° sta scaricando un segmento,
            // aggancia subito il proprio token invece di dare errore! Sugli host bloccati (DNS/timeout senza codice HTTP)
            // evita invece 4 retry lunghi su rete mobile.
            if (!wasPlayingCurrentUrl) {
                if (code == 401 || code == 410) return C.TIME_UNSET
                if (code == 403 || code == 404 || code == 502 || code == 503 || code == 509) {
                    return if (loadErrorInfo.errorCount <= 2) 350L else C.TIME_UNSET
                }
                return if (loadErrorInfo.errorCount <= 1) 400L else C.TIME_UNSET
            }
            // Canale già attivo: su 403/404/502/503/509 lascia retry rapidi così HlsMediaSource
            // può ricaricare la playlist aggiornata senza interrompere subito la diretta
            if (code == 401 || code == 410) return C.TIME_UNSET
            if (code == 403 || code == 404 || code == 502 || code == 503 || code == 509) {
                return if (loadErrorInfo.errorCount <= 3) (loadErrorInfo.errorCount * 400L) else C.TIME_UNSET
            }
            val base = super.getRetryDelayMsFor(loadErrorInfo)
            return if (base == C.TIME_UNSET) C.TIME_UNSET else minOf(base, 1_500L)
        }
    }

    private fun isActivePlaying(): Boolean = player.isPlaying
    private fun isActivePlayWanted(): Boolean = player.playWhenReady
    private fun isActiveBuffering(): Boolean = player.playbackState == Player.STATE_BUFFERING

    private fun clearHlsStreamState() {
        hlsRootUrl = ""
        hlsInitialRedirectUrl = ""
        hlsActiveRedirectUrl = ""
        hlsInitialBasePrefix = ""
        hlsActiveBasePrefix = ""
        hlsActiveEdgeAuthority = ""
        hlsMaxSeenMediaSeq = -1L
        hlsMaxDeliveredMediaSeq = -1L
        hlsLastValidM3u8 = ""
        hlsLastValidM3u8At = 0L
        hlsLastRenewAt = 0L
        hlsPendingDiscontinuitySeq = -1L
        hlsSegBySeq.clear()
        hlsSegByName.clear()
        hlsSeqByUrl.clear()
        hlsDeliveredSegNames.clear()
    }

    private fun resetStreamStats() {
        clearHlsStreamState()
        statsRebufCount = 0
        statsDropCount = 0
        statsTokenRenews = 0
        statsBitrateKbps = 0L
        statsVideoSize = ""
        statsLastEvent = "OK"
    }

    private fun stopActivePlayer(clearMedia: Boolean = true) {
        startSeq++
        playerCookies.clear()
        resetStreamStats()
        abortPlayerHttpCalls()
        ui.removeCallbacks(statsUpdateRun)
        if (::statsView.isInitialized) statsView.visibility = View.GONE
        player.stop()
        if (clearMedia) player.clearMediaItems()
    }

    private fun newExo(): ExoPlayer {
        if (CookieHandler.getDefault() == null) {
            CookieHandler.setDefault(CookieManager(null, CookiePolicy.ACCEPT_ORIGINAL_SERVER))
        }
        val dsf = DefaultDataSource.Factory(this, httpFactory)
        dsFactory = dsf
        // Estrattori standard (niente flag forzati che alterano il riordino dei frame H.264 su flussi SAT/HLS)
        val extractors = DefaultExtractorsFactory()
        // IMPORTANTE: HlsPlaylistTracker.Factory deve creare una NUOVA istanza a ogni createMediaSource(item),
        // e usiamo chunklessPreparation=false per evitare qualsiasi IllegalStateException (ERROR_CODE_FAILED_RUNTIME_CHECK)
        // nei mux MPEG-TS IPTV con tracce audio/video asimmetriche sui tablet!
        hlsFactory = HlsMediaSource.Factory(dsf)
            .setAllowChunklessPreparation(false)
            .setLoadErrorHandlingPolicy(loadErrorPolicy)
            .setPlaylistTrackerFactory { dataSourceFactory, loadErrorHandlingPolicy, playlistParserFactory, cmcdConfiguration ->
                DefaultHlsPlaylistTracker(
                    dataSourceFactory,
                    loadErrorHandlingPolicy,
                    playlistParserFactory,
                    cmcdConfiguration,
                    /* playlistStuckTargetDurationCoefficient = */ 5.5
                )
            }
        // Decoder hardware prioritario + estensione FFmpeg audio (AC3/EAC3/MP2/DTS) come fallback automatico
        val rf = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        // Buffer continuo per dirette HLS calibrato sul profilo scelto e sul dispositivo:
        // su Android TV alziamo il tetto byte a 32 MB e usiamo priorità temporale (`true`), perché su flussi
        // Sky Sport FHD (8-12 Mbps) il vecchio tetto di 24 MB con `false` fermava il pre-caricamento HLS dopo
        // appena ~14s e al minimo singhiozzo Wi-Fi mandava la TV in "Buffer vuoto (0.0s)"!
        val isTvDevice = isTelevision()
        val (minBuf, maxBuf, startBuf, rebuf) = when (liveBufferKey()) {
            "low" -> intArrayOf(12_000, 24_000, 2_000, 3_500)
            "high" -> intArrayOf(24_000, 40_000, 3_500, 5_000)
            else -> if (isTvDevice) intArrayOf(20_000, 34_000, 2_500, 4_000)
            else intArrayOf(18_000, 30_000, 2_500, 4_000)
        }
        val lc = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs */ minBuf,
                /* maxBufferMs */ maxBuf,
                /* bufferForPlaybackMs */ startBuf,
                /* bufferForPlaybackAfterRebufferMs */ rebuf
            )
            .setTargetBufferBytes(if (isTvDevice) 32 * 1024 * 1024 else 28 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(true)
            .setBackBuffer(0, false)
            .build()
        // Velocità costante 1.0x: evita oscillazioni di buffering/AudioTrack e lo spam Play/Pause in PiP!
        val liveSpeed = DefaultLivePlaybackSpeedControl.Builder()
            .setFallbackMinPlaybackSpeed(1.0f)
            .setFallbackMaxPlaybackSpeed(1.0f)
            .build()
        val msf = DefaultMediaSourceFactory(dsf, extractors)
            .setLoadErrorHandlingPolicy(loadErrorPolicy)
        return ExoPlayer.Builder(this, rf)
            .setLoadControl(lc)
            .setLivePlaybackSpeedControl(liveSpeed)
            .setMediaSourceFactory(msf)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
    }

    private fun onEnginePlayingChanged(isPlaying: Boolean, pausedByUser: Boolean) {
        // Non spammare l'animazione Play/Pause durante micro-buffering (quando playWhenReady è ancora true):
        // mostra Pausa solo se l'utente ha davvero messo in pausa o lo stream è fermo!
        val showAsPlaying = isPlaying || (currentUrl.isNotEmpty() && isActivePlayWanted() && isActiveBuffering())
        setPlayIcon(showAsPlaying)
        updatePip()
        if (isPlaying) {
            ui.removeCallbacks(bufferingWatchdog)
            ui.removeCallbacks(stutterMarkRun)
            ui.removeCallbacks(videoFreezeWatchdog)
            lastVideoFramesCounter = player.videoDecoderCounters?.renderedOutputBufferCount ?: -1
            lastVideoFreezeCheckAt = SystemClock.elapsedRealtime()
            ui.postDelayed(videoFreezeWatchdog, 2_000L)
            wasPlayingCurrentUrl = true
            hadAnyPlaybackInSession = true
            behindLiveRetries = 0
            if (currentUrlPlayingSince == 0L) currentUrlPlayingSince = SystemClock.elapsedRealtime()
            // Se era mostrato un avviso di rete/server instabile, lo pulisce dopo 8s di riproduzione stabile
            ui.removeCallbacks(clearErrorRun)
            if (errorText.visibility == View.VISIBLE) {
                ui.postDelayed(clearErrorRun, 8_000L)
            }
            if (controls.visibility == View.VISIBLE) {
                ui.removeCallbacks(hideRun)
                ui.postDelayed(hideRun, 3000)
            }
        } else if (pausedByUser) {
            cancelStreamRecovery()
            showControls()
        }
    }

    private val stutterMarkRun = Runnable {
        if (currentUrl.isEmpty() || !isActivePlayWanted() || !isActiveBuffering() || !wasPlayingCurrentUrl) return@Runnable
        // Conta il rebuffer reale SOLO dopo almeno 1.5s di vero blocco (ignora i micro-buffering invisibili)
        statsRebufCount++
        val bufMs = player.totalBufferedDuration.coerceAtLeast(0L)
        if (bufMs <= 1_500L) {
            statsLastEvent = "Buffer vuoto (${String.format(Locale.US, "%.1fs", bufMs / 1000.0)})"
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastRebufferMarkAt < 3_000L) return@Runnable
        lastRebufferMarkAt = now
        rebufferTimes.addLast(now)
        while (rebufferTimes.isNotEmpty() && now - rebufferTimes.first() > 40_000L) {
            rebufferTimes.removeFirst()
        }
        if (rebufferTimes.size >= 3) {
            rebufferTimes.clear()
            handleStreamStutter()
        }
    }

    private fun streamStatsOn(): Boolean = prefs.getBoolean("stream_stats", false)

    private val statsUpdateRun = object : Runnable {
        override fun run() {
            if (!::statsView.isInitialized) return
            if (!streamStatsOn() || currentUrl.isEmpty() || !::playerView.isInitialized || playerView.visibility != View.VISIBLE || inPip) {
                statsView.visibility = View.GONE
                return
            }
            statsView.visibility = View.VISIBLE
            val lowUrl = currentUrl.substringBefore('|').substringBefore('?').lowercase(Locale.ROOT)
            val fmt = when {
                lowUrl.endsWith(".mpd") || ".mpd/" in lowUrl -> "DASH"
                triedHls || isXtreamHls(toXtreamHlsOnly(currentUrl)) -> "HLS"
                else -> "DIRECT"
            }
            val bufSec = (player.totalBufferedDuration.coerceAtLeast(0L) / 100L) / 10.0
            val speed = if (statsBitrateKbps > 0L) String.format(Locale.US, "%.1f Mbps", statsBitrateKbps / 1000.0) else "—"
            val res = if (statsVideoSize.isNotEmpty()) " · $statsVideoSize" else ""
            val host = hostOf(currentUrl).ifEmpty { "—" }
            val bufProfile = when (liveBufferKey()) {
                "low" -> "Basso"
                "high" -> "Anti-lag"
                else -> "Bilanciato"
            }
            val renew = if (statsTokenRenews > 0) " · tok:${statsTokenRenews}" else ""
            statsView.text = "$fmt · buf ${String.format(Locale.US, "%.1fs", bufSec)} · $speed$res\n" +
                "$host · $bufProfile · rebuf:$statsRebufCount drop:$statsDropCount$renew\n" +
                "Ultimo: $statsLastEvent"
            ui.postDelayed(this, 1_000L)
        }
    }

    private fun refreshStatsOverlay() {
        ui.removeCallbacks(statsUpdateRun)
        if (::statsView.isInitialized) {
            if (streamStatsOn() && currentUrl.isNotEmpty()) {
                statsUpdateRun.run()
            } else {
                statsView.visibility = View.GONE
            }
        }
    }

    private fun onEngineBufferingChanged(buffering: Boolean) {
        spinner.visibility = if (buffering && !inPip) View.VISIBLE else View.GONE
        playBtn.visibility = if (buffering) View.INVISIBLE else View.VISIBLE
        if (!buffering) setPlayIcon(isActivePlaying() || isActivePlayWanted())
        if (buffering && currentUrl.isNotEmpty() && isActivePlayWanted()) {
            ui.removeCallbacks(clearErrorRun)
            ui.removeCallbacks(bufferingWatchdog)
            ui.postDelayed(bufferingWatchdog, if (wasPlayingCurrentUrl) 12_000L else 8_500L)
            if (wasPlayingCurrentUrl) {
                ui.removeCallbacks(stutterMarkRun)
                ui.postDelayed(stutterMarkRun, 1_500L)
            }
        } else {
            ui.removeCallbacks(bufferingWatchdog)
            ui.removeCallbacks(stutterMarkRun)
        }
    }

    private fun attachMainPlayer() {
        player = newExo()
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                onError(error)
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                onEnginePlayingChanged(
                    isPlaying = isPlaying,
                    pausedByUser = player.playbackState == Player.STATE_READY && !player.playWhenReady
                )
            }
            override fun onPlaybackStateChanged(state: Int) {
                onEngineBufferingChanged(state == Player.STATE_BUFFERING)
                if (state == Player.STATE_ENDED && currentUrl.isNotEmpty() && player.playWhenReady) {
                    handleLiveStreamDrop(null, endedByServer = true)
                }
            }
        })
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onBandwidthEstimate(
                eventTime: AnalyticsListener.EventTime,
                totalLoadTimeMs: Int,
                totalBytesLoaded: Long,
                bitrateEstimate: Long
            ) {
                if (totalLoadTimeMs > 0 && totalBytesLoaded > 0L) {
                    statsBitrateKbps = (totalBytesLoaded * 8L) / totalLoadTimeMs
                } else if (bitrateEstimate > 0L) {
                    statsBitrateKbps = bitrateEstimate / 1000L
                }
            }
            override fun onVideoSizeChanged(eventTime: AnalyticsListener.EventTime, videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    statsVideoSize = "${videoSize.width}x${videoSize.height}"
                }
            }
            override fun onLoadError(
                eventTime: AnalyticsListener.EventTime,
                loadEventInfo: LoadEventInfo,
                mediaLoadData: MediaLoadData,
                error: IOException,
                wasCanceled: Boolean
            ) {
                val http = error as? HttpDataSource.InvalidResponseCodeException
                val kind = if (mediaLoadData.dataType == C.DATA_TYPE_MANIFEST) ".m3u8" else "media"
                val detail = when {
                    http != null -> "HTTP ${http.responseCode} ($kind)"
                    error.javaClass.simpleName.contains("PlaylistStuck", ignoreCase = true) -> "Playlist ferma"
                    error.javaClass.simpleName.contains("Timeout", ignoreCase = true) -> "Timeout ($kind)"
                    else -> "${error.javaClass.simpleName} ($kind)"
                }
                statsLastEvent = detail
            }
        })
        if (::playerView.isInitialized) playerView.player = player
    }

    private fun setupPlayer() {
        attachMainPlayer()

        playerView = PlayerView(this).apply {
            useController = false
            keepScreenOn = true
            setKeepContentOnPlayerReset(true)
            this.player = this@MainActivity.player
        }

        val white = Color.WHITE
        titleView = tv("", 16f, white, true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(16), dp(12), dp(16), 0)
        }
        playBtn = iconBtn(R.drawable.ic_play, white, dp(14), 0x80000000.toInt()) { togglePlay() }
        playShown = null
        fsBtn = iconBtn(R.drawable.ic_fullscreen, white, dp(8), null) { setFullscreen(!fullscreen) }
        pipBtn = iconBtn(R.drawable.ic_pip, white, dp(8), null) { enterPip() }
        if (!pipSupported()) pipBtn.visibility = View.GONE
        fun pillBtn(label: String, onClick: () -> Unit): TextView = tv(label, 11f, white, true).apply {
            includeFontPadding = false
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(0x80000000.toInt())
            }
            isClickable = true
            isFocusable = true
            ring(16)
            visibility = View.GONE
            setOnClickListener {
                onClick()
                showControls()
            }
        }
        sourceBtn = pillBtn("↻ Fonte") { switchToNextSource() }
        val liveDot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFFFF0000.toInt())
            }
        }
        val live = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(liveDot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { rightMargin = dp(6) })
            addView(tv("DIRETTA", 12f, white, true).apply { includeFontPadding = false })
        }
        // Barra in basso: "DIRETTA", pulsante rapido Fonte e icone sulla stessa riga (sempre HLS puro)
        val bottomBar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(6), dp(4))
            addView(live, LinearLayout.LayoutParams(0, dp(42), 1f))
            addView(sourceBtn, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(2) })
            addView(pipBtn, LinearLayout.LayoutParams(dp(40), dp(40)))
            addView(fsBtn, LinearLayout.LayoutParams(dp(40), dp(40)))
        }
        controls = FrameLayout(this).apply {
            addView(View(context).apply { setBackgroundColor(0x66000000) }, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(titleView, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP))
            addView(playBtn, FrameLayout.LayoutParams(dp(64), dp(64), Gravity.CENTER))
            addView(bottomBar, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        }
        spinner = CircularProgressIndicator(this).apply {
            isIndeterminate = true
            setIndicatorColor(Color.WHITE)
            trackColor = Color.argb(64, 255, 255, 255)
            visibility = View.GONE
        }
        statsView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.MONOSPACE
            setTextColor(Color.WHITE)
            setPadding(dp(8), dp(5), dp(8), dp(5))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(0x99000000.toInt())
            }
            isClickable = false
            isFocusable = false
            visibility = View.GONE
        }
        playerBox = Ratio(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(playerView, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(controls, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(statsView, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.START).apply {
                setMargins(dp(10), dp(10), dp(10), 0)
            })
            addView(spinner, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
        }

        // Tocco singolo istantaneo: mostra/nasconde i controlli (nessun +10s / -10s sugli eventi)
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                toggleControls()
                return true
            }
        })
        playerBox.setOnTouchListener { _, e -> gd.onTouchEvent(e) }

        // Telecomando: con il focus sul player, OK = play/pausa
        playerBox.isFocusable = true
        playerBox.setOnKeyListener { _, code, ev ->
            if (ev.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (code) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    togglePlay()
                    showControls()
                    true
                }
                else -> false
            }
        }
    }

    // Tasti multimediali del telecomando (play/pausa) funzionano ovunque
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (currentChannel != null) when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { togglePlay(); showControls(); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { if (!isActivePlaying()) togglePlay(); return true }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { if (isActivePlaying()) togglePlay(); return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    private val hideRun = Runnable {
        controls.animate().alpha(0f).setDuration(200).withEndAction {
            controls.visibility = View.GONE
        }.start()
    }

    private fun showControls() {
        if (inPip) return
        ui.removeCallbacks(hideRun)
        controls.animate().cancel()
        controls.alpha = 1f
        controls.visibility = View.VISIBLE
        if (isActivePlaying()) ui.postDelayed(hideRun, 3000)
    }

    private fun toggleControls() {
        if (controls.visibility == View.VISIBLE) {
            ui.removeCallbacks(hideRun)
            hideRun.run()
        } else showControls()
    }

    private fun setError(t: String) {
        errorText.text = t
        errorText.visibility = if (t.isEmpty()) View.GONE else View.VISIBLE
    }

    private var wasPlayingCurrentUrl = false
    private var currentUrlPlayingSince = 0L
    private var sameUrlReconnects = 0
    private var behindLiveRetries = 0
    private var queueRecycles = 0
    private var hadAnyPlaybackInSession = false
    private var shortDropCount = 0
    private var lastRebufferMarkAt = 0L
    private val rebufferTimes = ArrayDeque<Long>()
    private var reconnectRun: Runnable? = null
    private val unstableHosts = HashMap<String, Long>()

    private val clearErrorRun = Runnable { setError("") }

    // Rilevamento automatico video congelato con audio attivo (es. salto GOP sul server):
    // se per 6 secondi consecutivi con isPlaying == true e traccia video presente il contatore
    // renderedOutputBufferCount di MediaCodec non avanza di neanche 1 fotogramma, riaggancia pulito lo stream!
    private var lastVideoFramesCounter = -1
    private var lastVideoFreezeCheckAt = 0L

    private val videoFreezeWatchdog = object : Runnable {
        override fun run() {
            if (currentUrl.isEmpty() || !isActivePlayWanted()) return
            if (isActivePlaying() && statsVideoSize.isNotEmpty()) {
                val rendered = player.videoDecoderCounters?.renderedOutputBufferCount ?: -1
                val now = SystemClock.elapsedRealtime()
                if (rendered >= 0) {
                    if (rendered == lastVideoFramesCounter && lastVideoFreezeCheckAt > 0L && now - lastVideoFreezeCheckAt >= 6_000L) {
                        statsLastEvent = "Video bloccato: riaggancio"
                        lastVideoFramesCounter = -1
                        lastVideoFreezeCheckAt = now
                        startNow(currentUrl, triedHls)
                        return
                    } else if (rendered != lastVideoFramesCounter) {
                        lastVideoFramesCounter = rendered
                        lastVideoFreezeCheckAt = now
                    }
                }
            } else {
                lastVideoFreezeCheckAt = SystemClock.elapsedRealtime()
            }
            ui.postDelayed(this, 2_000L)
        }
    }

    private val bufferingWatchdog = Runnable {
        if (currentUrl.isNotEmpty() && isActivePlayWanted() && isActiveBuffering()) {
            // Se non ha MAI iniziato a riprodurre (`!wasPlayingCurrentUrl`), scarta subito l'URL morto/bloccato
            // e passa istantaneamente al candidato successivo senza sprecare riconnessioni sullo stesso server!
            if (!wasPlayingCurrentUrl) {
                markHostUnstable(currentUrl)
                deprioritizeHost(currentUrl)
                tryNextCandidate(playGen, firstPlayError)
            } else {
                handleLiveStreamDrop(null, endedByServer = false)
            }
        }
    }

    private fun cancelStreamRecovery() {
        ui.removeCallbacks(bufferingWatchdog)
        ui.removeCallbacks(videoFreezeWatchdog)
        ui.removeCallbacks(stutterMarkRun)
        ui.removeCallbacks(clearErrorRun)
        reconnectRun?.let { ui.removeCallbacks(it) }
        reconnectRun = null
    }

    private fun isXtreamHls(url: String): Boolean =
        url.substringBefore('|').substringBefore('?').endsWith(".m3u8", ignoreCase = true)

    // Converte qualsiasi URL live Xtream (.ts o senza estensione) direttamente in HLS (.m3u8)
    // preservando query e intestazioni "|...", eliminando alla radice i blocchi/EOF di MPEG-TS.
    private fun toXtreamHlsOnly(url: String): String = XtreamHls.normalize(url)

    private fun hostOf(url: String): String = try {
        val raw = url.substringBefore('|')
        if (MandraStreams.isDynamic(raw)) raw.substringBeforeLast('/')
        else (java.net.URI(raw).host ?: "").lowercase(Locale.ROOT)
    } catch (_: Exception) {
        ""
    }

    private fun markHostUnstable(url: String) {
        val key = streamLineKey(url)
        if (key.isNotEmpty()) unstableHosts[key] = SystemClock.elapsedRealtime()
    }

    private fun isHostUnstable(url: String): Boolean {
        val key = streamLineKey(url)
        if (key.isEmpty()) return false
        val at = unstableHosts[key] ?: return false
        if (SystemClock.elapsedRealtime() - at > 5 * 60_000L) {
            unstableHosts.remove(key)
            return false
        }
        return true
    }

    // Sposta in coda gli altri URL della stessa linea (host + account) per provare subito un server/account diverso
    private fun deprioritizeHost(url: String) {
        val key = streamLineKey(url)
        if (key.isEmpty() || fallbackQueue.size <= 1) return
        val others = ArrayList<String>(fallbackQueue.size)
        val same = ArrayList<String>()
        for (u in fallbackQueue) {
            if (streamLineKey(u) == key) same.add(u) else others.add(u)
        }
        if (others.isNotEmpty() && same.isNotEmpty()) {
            fallbackQueue.clear()
            fallbackQueue.addAll(others)
            fallbackQueue.addAll(same)
        }
    }

    private fun hasDifferentHostWaiting(): Boolean {
        val curKey = streamLineKey(currentUrl)
        return fallbackQueue.any { it !in triedUrls && streamLineKey(it) != curKey && !isHostUnstable(it) }
    }

    private fun updateStreamControls() {
        val ch = currentChannel
        val hasMoreSources = ch != null && (
            fallbackQueue.isNotEmpty() ||
                ch.fallbacks.isNotEmpty() ||
                mandraAutoOn() ||
                vegetaAutoOn()
            )
        sourceBtn.visibility = if (hasMoreSources) View.VISIBLE else View.GONE
    }

    private fun switchToNextSource() {
        val ch = currentChannel ?: return
        cancelStreamRecovery()
        val prevUrl = currentUrl
        if (prevUrl.isNotEmpty()) deprioritizeHost(prevUrl)
        if (fallbackQueue.isEmpty() && mandraRescueDone) {
            // Permette di scorrere nuovamente tutte le fonti del canale mettendo quella attuale in fondo
            triedUrls.clear()
            val all = collectChannelCandidates(ch)
            for (u in all) {
                if (u != prevUrl && u !in fallbackQueue) fallbackQueue.add(u)
            }
            if (prevUrl.isNotEmpty()) triedUrls.add(prevUrl)
        }
        if (fallbackQueue.isEmpty() && mandraRescueDone) {
            toast("Nessun'altra fonte disponibile per questo canale")
            return
        }
        toast("Provo fonte alternativa…")
        setError("")
        spinner.visibility = View.VISIBLE
        playBtn.visibility = View.INVISIBLE
        tryNextCandidate(playGen, null)
    }

    // Chiamato quando il flusso va in buffering 3+ volte in 25 secondi (scatti continui):
    // cambia automaticamente server o formato (.ts <-> .m3u8) se esiste un'alternativa non ancora provata.
    private fun handleStreamStutter() {
        if (currentUrl.isEmpty()) return
        val gen = playGen
        val activeUrl = currentUrl
        if (hasDifferentHostWaiting()) {
            markHostUnstable(activeUrl)
            deprioritizeHost(activeUrl)
            setError("Server lento (buffering frequente): passo a un altro server…")
            spinner.visibility = View.VISIBLE
            playBtn.visibility = View.INVISIBLE
            tryNextCandidate(gen, null)
            return
        }
        val otherUntried = fallbackQueue.firstOrNull { it !in triedUrls }
        if (otherUntried != null) {
            markHostUnstable(activeUrl)
            setError("Server lento: provo una fonte alternativa…")
            spinner.visibility = View.VISIBLE
            playBtn.visibility = View.INVISIBLE
            tryNextCandidate(gen, null)
            return
        }
        val chName = currentChannel?.name.orEmpty()
        val autoOn = mandraAutoOn()
        val vegetaOn = vegetaAutoOn()
        if (!mandraRescueDone && chName.isNotEmpty() && (autoOn || vegetaOn)) {
            mandraRescueDone = true
            bg {
                val extra = ArrayList<String>()
                if (vegetaOn) {
                    if (!VegetaPlaylists.isFresh()) {
                        try { VegetaPlaylists.refresh(cacheDir) } catch (_: Exception) {}
                    }
                    extra.addAll(VegetaPlaylists.fallbacksForName(cacheDir, chName))
                }
                if (autoOn) {
                    if (!MandraStreams.isFresh()) {
                        try { MandraStreams.refresh(cacheDir) } catch (_: Exception) {}
                    }
                    extra.addAll(MandraStreams.fallbacksForName(cacheDir, chName))
                }
                uiSafe {
                    if (gen != playGen || currentUrl != activeUrl) return@uiSafe
                    var added = 0
                    for (rawU in extra) {
                        val u = toXtreamHlsOnly(rawU)
                        if (u !in triedUrls && u !in fallbackQueue) {
                            fallbackQueue.add(u)
                            added++
                        }
                    }
                    updateStreamControls()
                    if (added > 0) {
                        markHostUnstable(activeUrl)
                        setError("Server lento: passo a una fonte alternativa…")
                        tryNextCandidate(gen, null)
                    } else {
                        setError("Server lento o saturo: tocca ↻ Fonte sul video o prova un altro canale.")
                    }
                }
            }
            return
        }
        setError("Server lento o saturo: tocca ↻ Fonte sul video o prova un altro canale.")
    }

    // Gestisce chiusura pulita (STATE_ENDED), buffering bloccato o calo rete su una diretta attiva:
    // se il server chiude dopo pochi secondi (linea condivisa/occupata) cambia subito server o formato;
    // altrimenti tenta riconnessioni rapide prima di passare al server di riserva successivo.
    private fun handleLiveStreamDrop(lastErr: PlaybackException?, endedByServer: Boolean = false) {
        if (currentUrl.isEmpty()) return
        cancelStreamRecovery()
        statsDropCount++
        statsLastEvent = when {
            endedByServer -> "Server chiuso (EOF)"
            lastErr != null -> "Errore ${lastErr.errorCodeName}"
            else -> "Riconnessione"
        }
        val playedMs = if (currentUrlPlayingSince > 0L) SystemClock.elapsedRealtime() - currentUrlPlayingSince else 0L
        if (playedMs >= 25_000L) {
            sameUrlReconnects = 0
            behindLiveRetries = 0
            shortDropCount = 0
            rebufferTimes.clear()
        } else {
            shortDropCount++
        }
        spinner.visibility = View.VISIBLE
        playBtn.visibility = View.INVISIBLE
        if (endedByServer && (playedMs < 12_000L || (playedMs < 25_000L && shortDropCount >= 2))) {
            if (hasDifferentHostWaiting()) {
                markHostUnstable(currentUrl)
                deprioritizeHost(currentUrl)
                setError("Connessione chiusa dal server: passo a un altro server…")
                tryNextCandidate(playGen, lastErr)
                return
            }
            if (shortDropCount >= 2) {
                markHostUnstable(currentUrl)
                setError("Connessione chiusa dal server: prova ↻ Fonte.")
            }
        }
        if (sameUrlReconnects < 2) {
            sameUrlReconnects++
            if (endedByServer) setError("Connessione chiusa dal server: riconnessione…")
            val delayMs = if (sameUrlReconnects == 1) 500L else 1_200L
            val gen = playGen
            val retryUrl = currentUrl
            val retryHls = triedHls
            val r = Runnable {
                reconnectRun = null
                if (gen != playGen || currentUrl != retryUrl) return@Runnable
                currentUrlPlayingSince = 0L
                start(retryUrl, retryHls)
            }
            reconnectRun = r
            ui.postDelayed(r, delayMs)
            return
        }
        markHostUnstable(currentUrl)
        deprioritizeHost(currentUrl)
        tryNextCandidate(playGen, lastErr)
    }

    private fun togglePlay() {
        cancelStreamRecovery()
        if (isActivePlaying()) {
            player.pause()
        } else {
            val ch = currentChannel
            when {
                currentUrl.isEmpty() && ch != null -> playChannel(ch)
                currentUrl.isNotEmpty() -> {
                    // Su dirette live riprendere da un vecchio buffer in pausa blocca o fa saltare lo stream:
                    // riaggancia sempre in modo pulito al live edge.
                    sameUrlReconnects = 0
                    currentUrlPlayingSince = 0L
                    setError("")
                    spinner.visibility = View.VISIBLE
                    playBtn.visibility = View.INVISIBLE
                    startNow(currentUrl, triedHls)
                }
                ch != null -> playChannel(ch)
            }
        }
    }

    // Alcune playlist scrivono le intestazioni dopo l'indirizzo: "http://...|User-Agent=xxx&Referer=yyy".
    // Vanno tolte dall'URL e mandate come intestazioni HTTP, altrimenti il server risponde con errore.
    private fun start(fullUrl: String, asHls: Boolean) = startNow(fullUrl, asHls)

    private fun startNow(fullUrl: String, asHls: Boolean) {
        startSeq++
        // Ferma il player mantenendo l'ultimo fotogramma a schermo e libera subito eventuali chiamate/socket appese
        player.stop()
        abortPlayerHttpCalls()
        val normalizedFull = toXtreamHlsOnly(fullUrl)
        if (XtreamHls.isExplicitTs(normalizedFull)) {
            // Nessuna riproduzione diretta MPEG-TS (.ts): passa subito alla fonte HLS successiva
            tryNextCandidate(playGen, null)
            return
        }
        val bar = normalizedFull.indexOf('|')
        val url = if (bar > 0) normalizedFull.substring(0, bar) else normalizedFull
        val headers = LinkedHashMap<String, String>()
        var ua = "VLC/3.0.20 LibVLC/3.0.20"
        var drmScheme = ""
        var drmLicense = ""
        val drmHeaders = LinkedHashMap<String, String>()
        if (bar > 0) normalizedFull.substring(bar + 1).split('&').forEach { kv ->
            val eq = kv.indexOf('=')
            if (eq > 0) {
                val k = kv.substring(0, eq).trim()
                val raw = kv.substring(eq + 1)
                val v = try { java.net.URLDecoder.decode(raw, "UTF-8") } catch (_: Exception) { raw }
                when {
                    k.equals("user-agent", ignoreCase = true) -> ua = v
                    k.equals("drm_scheme", ignoreCase = true) -> drmScheme = v.lowercase(Locale.ROOT)
                    k.equals("drm_license", ignoreCase = true) -> drmLicense = v
                    k.startsWith("drm_h_", ignoreCase = true) -> {
                        val hk = k.substring(6).trim()
                        if (hk.isNotEmpty() && v.isNotEmpty()) drmHeaders[hk] = v
                    }
                    else -> headers[k] = v
                }
            }
        }
        // "http://utente:password@host/...": il sistema ignora le credenziali nell'URL (e il server risponde 401),
        // quindi vanno mandate come intestazione Authorization
        var playUrl = url
        try {
            val ui = java.net.URI(playUrl).rawUserInfo
            if (!ui.isNullOrEmpty() && !headers.keys.any { it.equals("Authorization", ignoreCase = true) }) {
                val dec = java.net.URLDecoder.decode(ui.replace("+", "%2B"), "UTF-8")
                headers["Authorization"] = "Basic " +
                    android.util.Base64.encodeToString(dec.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
                playUrl = playUrl.replaceFirst("$ui@", "")
            }
        } catch (_: Exception) {
        }
        val cleanPath = playUrl.substringBefore('?')
        val lowClean = cleanPath.lowercase(Locale.ROOT)
        val isDash = lowClean.endsWith(".mpd") || ".mpd/" in lowClean
        val useHls = !isDash && (asHls || lowClean.endsWith(".m3u8"))
        if (useHls) triedHls = true

        // Connessione diretta ExoPlayer + OkHttp (stile TiviMate: HTTP/2 + Keep-Alive nativo,
        // redirect 302 e cookie di sessione gestiti nativamente, zero MPEG-TS diretto)
        launchPlaybackUrl(
            effectiveUrl = playUrl,
            isDash = isDash,
            useHls = useHls,
            ua = ua,
            headers = headers,
            drmScheme = drmScheme,
            drmLicense = drmLicense,
            drmHeaders = drmHeaders
        )
    }

    private fun hexToBase64Url(hex: String): String? {
        val clean = hex.replace("-", "").trim()
        if (clean.length != 32) return null
        val bytes = ByteArray(16)
        for (i in 0 until 16) {
            val v = clean.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return null
            bytes[i] = v.toByte()
        }
        return android.util.Base64.encodeToString(
            bytes,
            android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP
        )
    }

    private fun buildClearKeyJwk(license: String): ByteArray? {
        val t = license.trim()
        if (t.startsWith("{")) return t.toByteArray(Charsets.UTF_8)
        val keysArr = JSONArray()
        for (pair in t.split(',', ';')) {
            val parts = pair.trim().split(':')
            if (parts.size != 2) continue
            val kid = hexToBase64Url(parts[0]) ?: continue
            val k = hexToBase64Url(parts[1]) ?: continue
            keysArr.put(org.json.JSONObject().put("kty", "oct").put("k", k).put("kid", kid))
        }
        if (keysArr.length() == 0) return null
        return org.json.JSONObject()
            .put("keys", keysArr)
            .put("type", "temporary")
            .toString()
            .toByteArray(Charsets.UTF_8)
    }

    private fun launchPlaybackUrl(
        effectiveUrl: String,
        isDash: Boolean,
        useHls: Boolean,
        ua: String,
        headers: LinkedHashMap<String, String>,
        drmScheme: String = "",
        drmLicense: String = "",
        drmHeaders: Map<String, String> = emptyMap()
    ) {
        playerView.visibility = View.VISIBLE
        clearHlsStreamState()
        val normalizedUrl = effectiveUrl.toHttpUrlOrNull()?.toString() ?: effectiveUrl
        hlsRootUrl = if (useHls) normalizedUrl else ""
        refreshStatsOverlay()

        if (!headers.keys.any { it.equals("Accept", ignoreCase = true) }) {
            headers["Accept"] = "application/vnd.apple.mpegurl, application/x-mpegURL, */*"
        }
        if (!headers.keys.any { it.equals("Cache-Control", ignoreCase = true) }) {
            headers["Cache-Control"] = "no-cache"
        }
        if (!headers.keys.any { it.equals("Pragma", ignoreCase = true) }) {
            headers["Pragma"] = "no-cache"
        }
        // Rimuovi eventuale "Connection" manuale: OkHttp gestisce nativamente Keep-Alive e HTTP/2
        headers.keys.removeAll { it.equals("Connection", ignoreCase = true) }
        httpFactory.setUserAgent(ua)
        httpFactory.setDefaultRequestProperties(headers)
        val itemBuilder = MediaItem.Builder().setUri(effectiveUrl)
        when {
            isDash -> itemBuilder.setMimeType(MimeTypes.APPLICATION_MPD)
            useHls -> itemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
        }
        // Punto di aggancio live vicino al tempo reale (~10s / ~14s / ~22s dal bordo live del server)
        // sempre a velocità costante 1.0x (niente speed-up né maxOffset stretti che svuotano il buffer!)
        if (useHls || isDash) {
            val targetMs = when (liveBufferKey()) {
                "low" -> 10_000L
                "high" -> 22_000L
                else -> 14_000L
            }
            itemBuilder.setLiveConfiguration(
                MediaItem.LiveConfiguration.Builder()
                    .setTargetOffsetMs(targetMs)
                    .setMinPlaybackSpeed(1.0f)
                    .setMaxPlaybackSpeed(1.0f)
                    .build()
            )
        }
        var localClearKeyJwk: ByteArray? = null
        if (drmLicense.isNotEmpty()) {
            if ((drmScheme == "clearkey" || drmScheme.isEmpty()) && !drmLicense.startsWith("http", ignoreCase = true)) {
                localClearKeyJwk = buildClearKeyJwk(drmLicense)
            } else {
                val uuid = if (drmScheme == "clearkey") C.CLEARKEY_UUID else C.WIDEVINE_UUID
                val drmCfg = MediaItem.DrmConfiguration.Builder(uuid)
                    .setLicenseUri(drmLicense)
                    .apply { if (drmHeaders.isNotEmpty()) setLicenseRequestHeaders(drmHeaders) }
                    .build()
                itemBuilder.setDrmConfiguration(drmCfg)
            }
        }
        val item = itemBuilder.build()
        when {
            localClearKeyJwk != null -> {
                val drmMgr = DefaultDrmSessionManager.Builder()
                    .setUuidAndExoMediaDrmProvider(C.CLEARKEY_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
                    .build(LocalMediaDrmCallback(localClearKeyJwk))
                val src = if (isDash) {
                    DashMediaSource.Factory(dsFactory)
                        .setLoadErrorHandlingPolicy(loadErrorPolicy)
                        .setDrmSessionManagerProvider { drmMgr }
                        .createMediaSource(item)
                } else {
                    DefaultMediaSourceFactory(dsFactory)
                        .setLoadErrorHandlingPolicy(loadErrorPolicy)
                        .setDrmSessionManagerProvider { drmMgr }
                        .createMediaSource(item)
                }
                player.setMediaSource(src)
            }
            useHls -> {
                // Nuova istanza fresca di HlsMediaSource per ogni avvio/riconnessione (evita stato residuo tra stream)
                val src = HlsMediaSource.Factory(dsFactory)
                    .setAllowChunklessPreparation(false)
                    .setLoadErrorHandlingPolicy(loadErrorPolicy)
                    .setPlaylistTrackerFactory { dataSourceFactory, loadErrorHandlingPolicy, playlistParserFactory, cmcdConfiguration ->
                        DefaultHlsPlaylistTracker(
                            dataSourceFactory,
                            loadErrorHandlingPolicy,
                            playlistParserFactory,
                            cmcdConfiguration,
                            /* playlistStuckTargetDurationCoefficient = */ 5.5
                        )
                    }
                    .createMediaSource(item)
                player.setMediaSource(src, /* resetPosition = */ true)
            }
            else -> player.setMediaItem(item, /* resetPosition = */ true)
        }
        player.prepare()
        player.playWhenReady = true
        updateStreamControls()
    }

    // Gestisce errori di formato, live window superata, cali temporanei su flussi già attivi e passaggio al server successivo.
    private fun onError(e: PlaybackException) {
        if (currentUrl.isEmpty()) return
        ui.removeCallbacks(bufferingWatchdog)
        // Se la finestra live HLS è andata avanti, prova prima il riaggancio istantaneo in-place al live edge
        if (e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW && behindLiveRetries < 3) {
            behindLiveRetries++
            if (behindLiveRetries == 1 && wasPlayingCurrentUrl) {
                player.seekToDefaultPosition()
                player.prepare()
                player.playWhenReady = true
            } else {
                startNow(currentUrl, triedHls)
            }
            return
        }
        val isDash = currentUrl.substringBefore('|').substringBefore('?').endsWith(".mpd", ignoreCase = true)
        // Riprova come HLS solo se il problema può essere il formato all'avvio (non per errori del decoder o flussi DASH)
        if (!triedHls && !isDash && !wasPlayingCurrentUrl && !Playback.isDecoderError(e)) {
            triedHls = true
            firstPlayError = e
            start(currentUrl, true)
            return
        }
        val shown = Playback.pickError(firstPlayError, e)
        // Se ExoPlayer va in ERROR_CODE_FAILED_RUNTIME_CHECK (IllegalStateException interna su manifest/tracce IPTV anomale),
        // ricrea al volo un'istanza pulita del player prima di riprovare o passare alla fonte successiva!
        if (e.errorCode == PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK) {
            val gen = playGen
            val retryUrl = currentUrl
            val retryHls = triedHls
            val hadPlayed = wasPlayingCurrentUrl
            stopActivePlayer(clearMedia = true)
            if (::playerView.isInitialized) playerView.player = null
            player.release()
            attachMainPlayer()
            if (hadPlayed && sameUrlReconnects < 1) {
                sameUrlReconnects++
                currentUrl = retryUrl
                triedHls = retryHls
                startNow(retryUrl, retryHls)
            } else {
                tryNextCandidate(gen, shown)
            }
            return
        }
        if (wasPlayingCurrentUrl) {
            // Se il decoder hardware va in tilt su un giunto di riconnessione TS, ricrea pulito il player senza morire
            if (Playback.isDecoderError(e)) {
                statsLastEvent = "Reset decoder (${e.errorCodeName})"
                val resumeUrl = currentUrl
                val resumeHls = triedHls
                stopActivePlayer(clearMedia = true)
                if (::playerView.isInitialized) playerView.player = null
                player.release()
                attachMainPlayer()
                currentUrl = resumeUrl
                triedHls = resumeHls
                startNow(resumeUrl, resumeHls)
                return
            }
            handleLiveStreamDrop(shown, endedByServer = false)
            return
        }
        tryNextCandidate(playGen, shown)
    }

    private fun setFullscreen(on: Boolean) {
        if (on == fullscreen) return
        fullscreen = on
        applyUserLayout()
        if (on) playerBox.requestFocus()   // a schermo intero il telecomando comanda subito il player
        fsBtn.setImageResource(if (on) R.drawable.ic_fullscreen_exit else R.drawable.ic_fullscreen)
        requestedOrientation = if (on) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        syncSystemBarsChrome()
        ViewCompat.requestApplyInsets(root)
        if (!on) {
            val last = currentChannel?.url
            if (userLive && (currentView === userView || (eventDetailView != null && currentView === eventDetailView))) {
                playGen++
                cancelStreamRecovery()
                fallbackQueue.clear()
                currentUrl = ""
                spinner.visibility = View.GONE
                stopActivePlayer()
                currentChannel = null
                updateStreamControls()
                liveSelect(null)
            }
            if (eventDetailView != null && currentView === eventDetailView) {
                eventDetailView?.findViewById<View>(R.id.eventPlayButton)?.requestFocus()
            } else {
                restoreFocus(last)
            }
        }
    }

    // Dopo lo schermo intero il telecomando riparte dal canale/evento che stavi guardando (non dall'inizio della lista)
    private fun restoreFocus(url: String?) {
        if (url == null || currentView !== userView) return
        ui.post {
            if (userLive) liveCards.firstOrNull { it.second == url }?.first?.requestFocus()
            else {
                val pos = channelAdapter.positionOf(url)
                if (pos >= 0) {
                    channelList.scrollToPosition(pos)
                    channelList.post { channelList.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus() }
                }
            }
        }
    }

    // ---------- Picture in picture ----------

    private fun pipSupported() = packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun pipParams(): PictureInPictureParams {
        val b = PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9))
        // Android 12+: usa playWhenReady (non isPlaying!) così un micro-buffering non aggiorna
        // continuamente setPictureInPictureParams in loop facendo lampeggiare il tasto Play/Pause in PiP!
        if (Build.VERSION.SDK_INT >= 31) {
            b.setAutoEnterEnabled(pipSupported() && ::userView.isInitialized && currentView === userView && currentUrl.isNotEmpty() && isActivePlayWanted())
        }
        return b.build()
    }

    private var lastPipAutoEnter: Boolean? = null

    private fun updatePip() {
        if (!pipSupported()) return
        val wantAuto = ::userView.isInitialized && currentView === userView && currentUrl.isNotEmpty() && isActivePlayWanted()
        if (inPip || lastPipAutoEnter == wantAuto) return
        lastPipAutoEnter = wantAuto
        try {
            setPictureInPictureParams(pipParams())
        } catch (_: Exception) {
        }
    }

    private fun enterPip() {
        if (!pipSupported() || currentView !== userView) return
        try {
            enterPictureInPictureMode(pipParams())
        } catch (_: Exception) {
            toast("Picture in picture non disponibile")
        }
    }

    // Android 8-11: si entra in PiP quando l'utente esce dall'app (tasto home)
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < 31 && currentView === userView && isActivePlaying()) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        if (inPip) {
            ui.removeCallbacks(hideRun)
            controls.animate().cancel()
            controls.visibility = View.GONE
            spinner.visibility = View.GONE
            refreshStatsOverlay()
        } else {
            // Se l'utente chiude la finestrella PiP con la X mentre era in un'altra app, l'activity
            // passa direttamente in background (CREATED/STOPPED): ferma subito lo stream così non resta audio fantasma
            if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                val playing = currentUrl.isNotEmpty() && isActivePlayWanted()
                cancelStreamRecovery()
                resumeAfterStop = playing && !isFinishing
                stopActivePlayer()
                return
            }
            refreshStatsOverlay()
            showControls()
        }
        applyUserLayout()
    }

    // ---------- Schermata utente: categorie + canali ----------

    private fun logoBox(): ImageView = ImageView(this).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(dp(6), dp(4), dp(6), dp(4))
        background = logoBackground(this@MainActivity, 8)
    }

    private fun buildUser() {
        nowTitle = tv("Scegli un canale", 20f, c(MR.attr.colorOnSurface), true).apply { includeFontPadding = false }
        nowSub = tv("", 13f, c(MR.attr.colorOnSurfaceVariant)).apply { includeFontPadding = false }
        errorText = tv("", 14f, c(androidx.appcompat.R.attr.colorError)).apply { visibility = View.GONE }
        nowLogo = logoBox().apply { visibility = View.GONE }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(nowTitle)
            addView(nowSub)
            addView(errorText)
        }
        infoRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
            addView(nowLogo, LinearLayout.LayoutParams(dp(64), dp(44)).apply { rightMargin = dp(12) })
            addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
        }

        listStatus = tv("", 13f, c(MR.attr.colorOnSurfaceVariant)).apply {
            setPadding(dp(16), dp(8), dp(16), dp(4))
        }
        chipsKey = null
        chipScroll = layoutInflater.inflate(R.layout.view_filter_chips, null) as HorizontalScrollView
        chipGroup = chipScroll.findViewById(R.id.buttonGroup)
        chipAdapter = CategoryChipAdapter(this) { cat ->
            selectedCategory = cat
            applyFilter()
        }
        chipList = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
            adapter = chipAdapter
            setHasFixedSize(false)
            itemAnimator = null
            clipToPadding = false
            val gutter = resources.getDimensionPixelSize(R.dimen.echo_tab_outer_padding)
            val spacing = resources.getDimensionPixelSize(R.dimen.echo_tab_spacing)
            setPaddingRelative(gutter, spacing, gutter, spacing)
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            visibility = View.GONE
        }
        chipBar = FrameLayout(this).apply {
            addView(chipScroll, FrameLayout.LayoutParams(MATCH, WRAP))
            addView(chipList, FrameLayout.LayoutParams(MATCH, WRAP))
        }
        searchField = field("Cerca canale").apply { setPadding(dp(16), dp(4), dp(16), 0) }
        searchField.editText!!.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString() ?: ""
                ui.removeCallbacks(filterRun)
                val delay = if (allChannels.size > 5_000) 260L else 180L
                ui.postDelayed(filterRun, delay)
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })

        channelAdapter = ChannelAdapter(this) { onChannelTap(it) }
        channelList = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = channelAdapter
            setHasFixedSize(true)
            setItemViewCacheSize(12)
            recycledViewPool.setMaxRecycledViews(1, 24)   // righe canale riusate: meno creazioni durante lo scorrimento
            isNestedScrollingEnabled = false
            itemAnimator = null   // niente animazioni di cambio: il focus resta sulla riga e la lista è più leggera
            scrollbar()
            clipToPadding = false
            setPadding(dp(16), 0, dp(16), dp(16))
        }

        // Sezioni "eventi live": categorie con carosello orizzontale di card (al posto della lista)
        liveBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        liveScroll = ScrollView(this).apply {
            scrollbar()
            clipToPadding = false
            // riquadro arrotondato che stacca categorie ed eventi dal bordo dello schermo
            background = GradientDrawable().apply {
                cornerRadius = dp(28).toFloat()
                setColor(c(MR.attr.colorSurfaceContainer))
            }
            clipToOutline = true
            setPadding(dp(12), dp(4), dp(12), dp(16))
            visibility = View.GONE
            addView(liveBox)
        }
        // Barra con freccia indietro e nome della sezione (solo nelle sezioni eventi live)
        val liveBarBg = ColorDrawable(c(MR.attr.colorSurfaceContainer)).mutate().apply { alpha = 0 }
        liveBar = MaterialToolbar(this).apply {
            background = liveBarBg
            setNavigationIcon(R.drawable.ic_back)
            setNavigationIconTint(c(MR.attr.colorOnSurface))
            setTitleTextColor(c(MR.attr.colorOnSurface))
            setNavigationOnClickListener { goHome() }
            visibility = View.GONE
        }
        liveScroll.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            val offset = (scrollY.toFloat() / dp(120).toFloat()).coerceIn(0f, 1f)
            liveBarBg.alpha = if (bgGradientOn()) {
                maxOf(0, -191 + (offset * 255).toInt())
            } else {
                (offset * 255).toInt()
            }
        }

        // Pannello con la lista dei canali (a sinistra in orizzontale, sotto in verticale)
        listPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(liveBar, LinearLayout.LayoutParams(MATCH, WRAP).apply {
                marginStart = dp(8)
                marginEnd = dp(8)
            })
            addView(listStatus)
            addView(chipBar, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(searchField, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(channelList, lp(0, 1f))
            addView(liveScroll, lp(0, 1f).apply { setMargins(dp(16), dp(8), dp(16), dp(16)) })
        }
        // Player + info sul canale (a destra in orizzontale, sopra in verticale)
        rightColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(playerBox, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(infoRow, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        // Barra in alto quando si apre una singola playlist da "Completa"
        val userTopBarBg = ColorDrawable(c(MR.attr.colorSurfaceContainer)).mutate().apply { alpha = 0 }
        userTopBar = MaterialToolbar(this).apply {
            background = userTopBarBg
            setNavigationIcon(R.drawable.ic_back)
            setNavigationIconTint(c(MR.attr.colorOnSurface))
            setTitleTextColor(c(MR.attr.colorOnSurface))
            setNavigationOnClickListener { leaveUser() }
            visibility = View.GONE
        }
        // listPanel viene aggiunto da applyUserLayout() nel posto giusto
        userContent = LinearLayout(this).apply { addView(rightColumn) }
        userView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val bgColor = c(android.R.attr.colorBackground)
            background = if (bgGradientOn()) {
                EchoHomeGradient.create(this@MainActivity, bgColor, focusColor(this@MainActivity))
            } else {
                ColorDrawable(bgColor)
            }
            addView(userTopBar, LinearLayout.LayoutParams(MATCH, WRAP).apply {
                marginStart = dp(8)
                marginEnd = dp(8)
            })
            addView(userContent, lp(0, 1f))
        }
    }

    /** Verticale: player sopra e canali sotto. Orizzontale: canali a sinistra e player a destra. */
    private fun applyUserLayout() {
        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val playerOnly = fullscreen || inPip
        userTopBar.visibility =
            if (!playerOnly && !userLive && userSection == null) View.VISIBLE else View.GONE
        listPanel.visibility = if (playerOnly) View.GONE else View.VISIBLE
        infoRow.visibility = if (playerOnly || userLive) View.GONE else View.VISIBLE
        // Sezione live: il player compare solo a schermo intero (o in PiP)
        rightColumn.visibility = if (userLive && !playerOnly) View.GONE else View.VISIBLE
        playerBox.ratio = !playerOnly
        playerBox.maxH = if (land) (resources.displayMetrics.heightPixels * 0.7f).toInt() else Int.MAX_VALUE
        playerBox.layoutParams = LinearLayout.LayoutParams(MATCH, if (playerOnly) MATCH else WRAP)
        if (lastLand != land) {
            userContent.orientation = if (land) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            userContent.removeView(listPanel)
            if (land) userContent.addView(listPanel, 0, LinearLayout.LayoutParams(0, MATCH, 4f))
            else userContent.addView(listPanel, LinearLayout.LayoutParams(MATCH, 0, 1f))
            lastLand = land
        }
        rightColumn.layoutParams =
            if (land) LinearLayout.LayoutParams(0, MATCH, 6f)
            else LinearLayout.LayoutParams(MATCH, if (playerOnly) MATCH else WRAP)
    }

    // Primo tocco: seleziona e riproduce. Per gli eventi già terminati apre la scheda dettaglio in stile Echo Expressive.
    private fun onChannelTap(ch: Channel) {
        if (userLive && isEventFinished(ch)) {
            showEventDetail(ch, NavDir.FORWARD)
            return
        }
        startEventOrChannelPlayback(ch)
    }

    private fun startEventOrChannelPlayback(ch: Channel) {
        if (ch.url.isEmpty()) {
            // la guida del calendario MandraKodi dice su quali canali va in onda
            val hint = when {
                !mandraAutoOn() && !vegetaAutoOn() && ch.tv.isNotEmpty() ->
                    "Questo evento va in onda su ${ch.tv}: attiva i Canali automatici o le Playlist italiane Vegeta TV, oppure aggiungi una playlist."
                ch.tv.isNotEmpty() ->
                    "Nessun flusso trovato per ${ch.tv} al momento."
                else -> "Nessun canale trovato per questo evento"
            }
            toast(hint)
            return
        }
        if (userLive) {
            setFullscreen(true)
            playChannel(ch)
        } else if (currentChannel?.url == ch.url) setFullscreen(true) else playChannel(ch)
    }

    // keepPlaying: dopo un cambio tema si rimette la schermata com'era, senza fermare il canale in riproduzione
    private fun showUser(
        section: String?,
        keepPlaying: Channel? = null,
        source: CompletaSource? = null,
        fromHub: Boolean = false,
        dir: NavDir = NavDir.FORWARD
    ) {
        userSection = section
        completaSource = if (section == null) source else null
        fromCompletaHub = if (section == null) fromHub else false
        val live = section?.let { id -> Sections.load(prefs).firstOrNull { it.id == id } }?.isLive == true
        userLive = live
        loadGen++
        currentChannel = keepPlaying
        nowTitle.text = if (live) "Scegli un evento" else "Scegli un canale"
        chipBar.visibility = if (live) View.GONE else View.VISIBLE
        searchField.visibility = if (live) View.GONE else View.VISIBLE
        channelList.visibility = if (live) View.GONE else View.VISIBLE
        liveScroll.visibility = if (live) View.VISIBLE else View.GONE
        liveBar.visibility = if (live) View.VISIBLE else View.GONE
        liveBar.title = section?.let { id -> Sections.load(prefs).firstOrNull { it.id == id }?.name } ?: ""
        userTopBar.title = source?.name ?: "Completa"
        liveBuildGen++   // ferma le card ancora in costruzione della sezione precedente
        liveBox.removeAllViews()
        liveCards.clear()
        nowSub.text = ""
        titleView.text = ""
        setError("")
        nowLogo.visibility = View.GONE
        channelList.stopScroll()
        setChannels(emptyList())   // via subito i canali dell'altra sezione
        channelAdapter.select(null)
        listStatus.text = ""
        applyUserLayout()
        if (keepPlaying != null) showNowPlaying(keepPlaying)
        when {
            section != null -> loadFeatured(section)
            source != null -> loadCompletaSource(source)
            else -> loadAllChannels()
        }
        show(userView, dir)
    }

    // Sezione: solo i canali scelti dall'admin, nelle sue categorie e nel suo ordine
    private fun loadFeatured(section: String) {
        val cats = Featured.load(prefs, section)
        val sec = Sections.load(prefs).firstOrNull { it.id == section }
        val name = sec?.name ?: "Sezione"
        val live = sec?.isLive == true
        autoEvents = emptyMap()
        if (live && cats.any { LiveFixtures.isAuto(it.name) }) {
            loadLiveAuto(section, name, cats)
            return
        }
        val all = cats.flatMap { it.channels }
        setChannels(all, cats.filter { it.channels.isNotEmpty() }.map { it.name })
        if (live) buildLive(cats)
        val noun = if (live) "eventi" else "canali"
        listStatus.text =
            if (all.isEmpty()) "Nessun ${if (live) "evento" else "canale"} in $name: aggiungili da Impostazioni › Admin."
            else "$name · ${all.size} $noun"
    }

    // Eventi delle categorie "Serie A / B / C" della sezione aperta, creati da soli dai siti delle leghe (per nome categoria)
    private var autoEvents: Map<String, List<Channel>> = emptyMap()

    // Le categorie della sezione live com'è adesso: quelle automatiche hanno gli eventi delle partite, le altre quelli dell'admin
    private fun liveCats(section: String): List<FeaturedCategory> =
        Featured.load(prefs, section).map { c ->
            if (LiveFixtures.isAuto(c.name)) c.copy(channels = autoEvents[c.name] ?: emptyList()) else c
        }

    private fun showLiveCats(cats: List<FeaturedCategory>, name: String) {
        val all = cats.flatMap { it.channels }
        setChannels(all, cats.filter { it.channels.isNotEmpty() }.map { it.name })
        buildLive(cats)
        listStatus.text = if (all.isEmpty()) "Nessun evento in $name." else "$name · ${all.size} eventi"
    }

    // Sezione live con categorie automatiche: mostra subito gli eventi dell'admin, poi crea quelli delle partite
    private fun loadLiveAuto(section: String, name: String, cats: List<FeaturedCategory>) {
        val gen = loadGen
        // eventi gia' pronti (preparati all'avvio): si vedono subito e poi si aggiornano in silenzio
        val warm = warmEvents[section]
        if (warm != null) autoEvents = warm
        showLiveCats(liveCats(section), name)
        if (warm == null) listStatus.text = "$name · caricamento eventi…"
        var built = warm != null
        var finalShown = false
        loadPlaylistChannels { playlist, _, final ->
            if (gen != loadGen) return@loadPlaylistChannels
            // subito: playlist e partite gia' salvate (nessuna rete); poi la versione aggiornata
            bg {
                val fx = fixturesNow(final)
                val ev = cats.filter { LiveFixtures.isAuto(it.name) }.associate { c ->
                    c.name to LiveFixtures.autoEvents(c.name, fx, playlist)
                }
                if (ev.values.any { it.isNotEmpty() }) warmEvents[section] = ev
                runOnUiThread {
                    if (gen != loadGen || userSection != section) return@runOnUiThread
                    if (!final && (finalShown || ev.values.all { it.isEmpty() })) return@runOnUiThread
                    if (final) finalShown = true
                    // niente di nuovo: non ricostruisco le card (nessun scatto)
                    if (built && ev == autoEvents) return@runOnUiThread
                    built = true
                    autoEvents = ev
                    showLiveCats(liveCats(section), name)
                    SportsDb.prefetch(ev.values.flatten())
                }
            }
        }
    }

    // ---------- Sezioni "eventi live": carosello di card per categoria ----------

    private fun liveBadge() = TextView(this).apply {
        text = "LIVE"
        textSize = 11f   // Label Small
        setTypeface(medium(typeface))
        setTextColor(c(MR.attr.colorOnError))
        setPadding(dp(8), dp(4), dp(8), dp(4))
        background = GradientDrawable().apply {
            cornerRadius = dp(8).toFloat()
            setColor(c(androidx.appcompat.R.attr.colorError))
        }
    }

    // Durata stimata di un evento sportivo per distinguere "LIVE" da "Terminato"
    private fun eventEndMs(ch: Channel): Long =
        if (ch.end > ch.start) ch.end else ch.start + 3 * 3_600_000L

    private fun isEventFinished(ch: Channel, now: Long = System.currentTimeMillis()): Boolean =
        ch.start > 0L && now >= eventEndMs(ch)

    // Tag in alto a sinistra: LIVE se l'evento è in corso (o l'orario non si sa), Terminato se concluso, altrimenti l'orario di inizio
    private fun paintTag(t: TextView, ch: Channel) {
        val start = ch.start
        val end = eventEndMs(ch)
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val live = start <= 0L || (now >= start && now < end)
        val finished = start > 0L && now >= end
        t.text = when {
            live -> "LIVE"
            finished -> "Terminato · " + timeLabel(start, zone)
            else -> timeLabel(start, zone)
        }
        // ruoli del tema: in corso = error, deve ancora iniziare = tertiary container, finito = surface variant
        val (bg, on) = when {
            live -> androidx.appcompat.R.attr.colorError to MR.attr.colorOnError
            now < start -> MR.attr.colorTertiaryContainer to MR.attr.colorOnTertiaryContainer
            else -> MR.attr.colorSurfaceVariant to MR.attr.colorOnSurfaceVariant
        }
        (t.background as? GradientDrawable)?.setColor(c(bg))
        t.setTextColor(c(on))
    }

    private fun timeLabel(ms: Long, zone: ZoneId): String {
        val dt = Instant.ofEpochMilli(ms).atZone(zone)
        val hm = dt.format(DateTimeFormatter.ofPattern("HH:mm"))
        return when (ChronoUnit.DAYS.between(LocalDate.now(zone), dt.toLocalDate())) {
            0L -> hm
            1L -> "Domani $hm"
            -1L -> "Ieri $hm"
            else -> dt.format(DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.ITALIAN))
        }
    }

    // ---------- Scheda dettaglio evento terminato copiata da Echo Expressive (MediaFragment) ----------

    private fun applyEventDetailInsets() {
        val rootView = eventDetailView ?: return
        val b = lastSystemInsets
        val coverWrap = rootView.findViewById<View>(R.id.eventCoverWrap)
        val toolBar = rootView.findViewById<MaterialToolbar>(R.id.eventToolBar)
        val scroll = rootView.findViewById<View>(R.id.eventScroll)
        coverWrap?.setPadding(dp(24) + b.left, dp(64) + b.top, dp(24) + b.right, dp(80))
        (toolBar?.layoutParams as? CollapsingToolbarLayout.LayoutParams)?.let { lp ->
            lp.topMargin = b.top
            lp.marginStart = dp(8) + b.left
            lp.marginEnd = dp(8) + b.right
            toolBar.layoutParams = lp
        }
        scroll?.setPadding(dp(20) + b.left, dp(8), dp(20) + b.right, dp(32) + b.bottom)
    }

    private fun savedEventsSet(): MutableSet<String> =
        HashSet(prefs.getStringSet("saved_events", emptySet()) ?: emptySet())

    private fun eventSaveKey(ch: Channel): String =
        "${ch.name}|${ch.start}|${ch.category}"

    private fun closeEventDetail() {
        val lastEvent = eventDetailChannel
        eventDetailView = null
        eventDetailChannel = null
        show(userView, NavDir.BACK)
        val focusKey = lastEvent?.let { if (it.url.isEmpty()) "evento:" + it.name else it.url }
        if (focusKey != null) {
            ui.post {
                liveCards.firstOrNull { it.second == focusKey }?.first?.requestFocus()
            }
        }
    }

    private fun captureViewBitmap(v: View): Bitmap? {
        val w = v.width
        val h = v.height
        if (w <= 0 || h <= 0) return null
        return try {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            v.draw(canvas)
            bmp
        } catch (_: Throwable) {
            null
        }
    }

    private fun showEventDetail(ch: Channel, dir: NavDir = NavDir.FORWARD) {
        eventDetailChannel = ch
        val detail = layoutInflater.inflate(R.layout.view_event_detail, root, false)
        eventDetailView = detail

        val bgColor = c(android.R.attr.colorBackground)
        val (homeName, _) = SportsDb.teams(ch.name) ?: (ch.name to "")
        val primaryAccent = TeamColors.background(homeName) ?: focusColor(this)

        fun refreshBlurredCover(sourceView: View?) {
            if (eventDetailView !== detail) return
            if (!bgGradientOn()) {
                detail.background = ColorDrawable(bgColor)
                return
            }
            val bmp = sourceView?.let { captureViewBitmap(it) }
            detail.background = EchoHomeGradient.createBlurred(this, bgColor, primaryAccent, bmp)
        }
        refreshBlurredCover(null)

        val appBar = detail.findViewById<AppBarLayout>(R.id.eventAppBar)
        val collapsing = detail.findViewById<CollapsingToolbarLayout>(R.id.eventCollapsingToolbar)
        val toolBar = detail.findViewById<MaterialToolbar>(R.id.eventToolBar)
        val outline = detail.findViewById<View>(R.id.eventAppBarOutline)
        val coverWrap = detail.findViewById<View>(R.id.eventCoverWrap)
        val coverHost = detail.findViewById<FrameLayout>(R.id.eventCoverHost)
        val endIcon = detail.findViewById<ImageView>(R.id.eventEndIcon)

        collapsing.contentScrim = null
        collapsing.statusBarScrim = null
        val appBarBg = ColorDrawable(c(MR.attr.colorSurfaceContainer)).mutate().apply {
            alpha = 0
        }
        appBar.background = appBarBg

        collapsing.title = ch.name
        val sportIcon = when {
            ch.category.contains("Serie", ignoreCase = true) ||
                ch.category.contains("Calcio", ignoreCase = true) ||
                ch.category.contains("Soccer", ignoreCase = true) -> R.drawable.ic_sec_soccer
            ch.category.contains("Motor", ignoreCase = true) ||
                ch.category.contains("F1", ignoreCase = true) ||
                ch.category.contains("Moto", ignoreCase = true) -> R.drawable.ic_sec_rocket
            else -> R.drawable.ic_sec_fire
        }
        endIcon.setImageResource(sportIcon)

        // Animazione di collasso identica a MediaFragment.kt + UiUtils.configureAppBar di Echo Expressive
        appBar.addOnOffsetChangedListener { layout, verticalOffset ->
            val total = layout.totalScrollRange.coerceAtLeast(1)
            val offset = (-verticalOffset.toFloat() / total.toFloat()).coerceIn(0f, 1f)
            val fadeAlpha = 1f - (offset * 3f).coerceAtMost(1f)
            coverWrap.alpha = fadeAlpha
            endIcon.alpha = fadeAlpha
            outline.alpha = (offset - 0.5f).coerceAtLeast(0f) * 2f
            appBarBg.alpha = if (bgGradientOn()) {
                maxOf(0, -191 + (offset * 255).toInt())
            } else {
                (offset * 255).toInt()
            }
            val endMargin = dp(24) + ((dp(64) - dp(24)) * offset).toInt()
            if (collapsing.expandedTitleMarginEnd != endMargin) {
                collapsing.expandedTitleMarginEnd = endMargin
            }
        }

        toolBar.setNavigationOnClickListener { closeEventDetail() }
        for (i in 0 until toolBar.childCount) {
            val child = toolBar.getChildAt(i)
            if (child is ImageButton) {
                child.ring(24)
            }
        }
        toolBar.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.menu_more) {
                showEventMoreSheet(ch)
                true
            } else false
        }

        // Copertina: miniatura della partita arrotondata + ricattura per lo sfondo sfocato con grana
        val key = if (ch.url.isEmpty()) ch.copy(url = "evento:" + ch.name) else ch
        val fallbackLogo = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(36), dp(36), dp(36), dp(36))
            background = logoBackground(context, 24)
            clipToOutline = true
        }
        coverHost.addView(fallbackLogo, FrameLayout.LayoutParams(MATCH, MATCH))
        loadChannelLogo(fallbackLogo, key)
        var matchCover: View? = null
        val triggerCapture = Runnable {
            val target = matchCover ?: coverHost
            if (target.width > 0 && target.height > 0) {
                refreshBlurredCover(target)
            } else {
                target.post { refreshBlurredCover(target) }
            }
        }
        coverHost.post(triggerCapture)
        SportsDb.loadThumb(fallbackLogo, key) { home, away, league ->
            if (matchCover == null) {
                val built = MatchThumb.build(
                    ctx = this,
                    home = home,
                    away = away,
                    league = league,
                    eventName = ch.name,
                    cornerRadiusDp = 24,
                    onImageReady = { coverHost.post(triggerCapture) }
                )
                matchCover = built
                coverHost.addView(built, FrameLayout.LayoutParams(MATCH, MATCH))
                coverHost.post(triggerCapture)
            }
        }

        // Pulsanti header copiati da item_media_header.xml di Echo Expressive
        val saveBtn = detail.findViewById<MaterialButton>(R.id.eventSaveButton)
        val liveInfoBtn = detail.findViewById<MaterialButton>(R.id.eventLiveInfoButton)
        val shareBtn = detail.findViewById<MaterialButton>(R.id.eventShareButton)

        fun syncSaveBtn(saved: Boolean) {
            saveBtn.isChecked = saved
            saveBtn.text = if (saved) "Salvato" else "Salva"
            saveBtn.setIconResource(if (saved) R.drawable.ic_bookmark_filled else R.drawable.ic_bookmark_outline)
            if (saved) {
                saveBtn.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.pez_menu_accent))
                val onAcc = ContextCompat.getColor(this, R.color.pez_menu_on_accent)
                saveBtn.setTextColor(onAcc)
                saveBtn.iconTint = ColorStateList.valueOf(onAcc)
                saveBtn.strokeWidth = 0
            } else {
                saveBtn.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.pez_menu_sheet))
                val onSurf = c(MR.attr.colorOnSurface)
                saveBtn.setTextColor(onSurf)
                saveBtn.iconTint = ColorStateList.valueOf(onSurf)
                saveBtn.strokeWidth = dp(1)
                saveBtn.strokeColor = ColorStateList.valueOf(c(MR.attr.colorOutline))
            }
        }
        val saveKey = eventSaveKey(ch)
        syncSaveBtn(saveKey in savedEventsSet())
        saveBtn.ring(24)
        saveBtn.setOnClickListener {
            val cur = savedEventsSet()
            val nowSaved = if (saveKey in cur) {
                cur.remove(saveKey)
                false
            } else {
                cur.add(saveKey)
                true
            }
            prefs.edit().putStringSet("saved_events", cur).apply()
            syncSaveBtn(nowSaved)
        }

        liveInfoBtn.ring(24)
        liveInfoBtn.setOnClickListener {
            val chDesc = when {
                ch.rawName.isNotEmpty() -> ch.rawName
                ch.tv.isNotEmpty() -> ch.tv
                else -> "Nessun canale associato"
            }
            toast("Canale TV: $chDesc")
        }

        shareBtn.ring(24)
        shareBtn.setOnClickListener { shareEventInfo(ch) }

        // Metadati e descrizione formattati come MediaHeaderAdapter.getSpan di Echo Expressive
        val descView = detail.findViewById<TextView>(R.id.eventDescription)
        descView.text = buildEventDetailDescription(ch)

        // Barra pulsanti copiata da item_feed_buttons.xml di Echo Expressive
        val feedButtons = detail.findViewById<View>(R.id.eventFeedButtons)
        val shuffleBtn = detail.findViewById<MaterialButton>(R.id.eventShuffleButton)
        val playActionBtn = detail.findViewById<MaterialButton>(R.id.eventPlayButton)
        val searchActionBtn = detail.findViewById<MaterialButton>(R.id.eventSearchButton)
        val sortActionBtn = detail.findViewById<MaterialButton>(R.id.eventSortButton)
        val streamsBox = detail.findViewById<LinearLayout>(R.id.eventStreamsBox)

        val candidates = if (ch.url.isNotEmpty()) collectChannelCandidates(ch) else emptyList()
        playActionBtn.text = if (ch.url.isNotEmpty()) "Apri canale" else "Evento terminato"
        playActionBtn.ring(24)
        playActionBtn.setOnClickListener {
            if (ch.url.isNotEmpty()) {
                startEventOrChannelPlayback(ch)
            } else {
                toast("Evento terminato · nessun flusso attivo associato")
            }
        }

        shuffleBtn.ring(24)
        shuffleBtn.setOnClickListener {
            if (candidates.size > 1) {
                val alt = candidates.random()
                startEventOrChannelPlayback(ch.copy(url = alt, fallbacks = candidates.filter { it != alt }))
            } else if (ch.url.isNotEmpty()) {
                startEventOrChannelPlayback(ch)
            } else {
                toast("Nessun flusso alternativo per questo evento")
            }
        }

        searchActionBtn.ring(24)
        searchActionBtn.setOnClickListener {
            val q = ch.tv.split("·").firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                ?: ch.rawName.takeIf { it.isNotEmpty() }
                ?: homeName
            eventDetailView = null
            eventDetailChannel = null
            showUser(null, source = null, fromHub = false, dir = NavDir.FORWARD)
            searchField.editText?.setText(q)
        }

        var newestFirst = false
        fun renderStreamRows() {
            streamsBox.removeAllViews()
            val shownList = if (newestFirst) candidates.reversed() else candidates
            if (shownList.isEmpty()) {
                val emptyCard = MaterialCardView(this).apply {
                    radius = dp(16).toFloat()
                    cardElevation = 0f
                    strokeWidth = 0
                    setCardBackgroundColor(c(MR.attr.colorSurfaceContainer))
                    val inner = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(16), dp(14), dp(16), dp(14))
                        val ic = ImageView(context).apply {
                            setImageResource(R.drawable.ic_info)
                            imageTintList = ColorStateList.valueOf(c(MR.attr.colorOnSurfaceVariant))
                        }
                        addView(ic, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(14) })
                        val msg = if (ch.tv.isNotEmpty()) {
                            "Trasmesso su ${ch.tv} · nessun flusso diretto nelle playlist attive"
                        } else {
                            "Evento concluso · nessun flusso diretto associato"
                        }
                        addView(tv(msg, 14f, c(MR.attr.colorOnSurfaceVariant)), LinearLayout.LayoutParams(0, WRAP, 1f))
                    }
                    addView(inner)
                }
                streamsBox.addView(emptyCard, LinearLayout.LayoutParams(MATCH, WRAP))
                return
            }

            shownList.forEachIndexed { idx, streamUrl ->
                val rowCard = MaterialCardView(this).apply {
                    radius = dp(16).toFloat()
                    cardElevation = 0f
                    strokeWidth = 0
                    setCardBackgroundColor(c(MR.attr.colorSurfaceContainer))
                    isClickable = true
                    isFocusable = true
                    enableFocusRing()
                    val labelTitle = when {
                        idx == 0 && !newestFirst && ch.rawName.isNotEmpty() -> ch.rawName
                        ch.tv.isNotEmpty() -> "${ch.tv.split("·").first().trim()} · Flusso ${idx + 1}"
                        else -> "Canale diretta · Flusso ${idx + 1}"
                    }
                    val hostLabel = when {
                        MandraStreams.isDynamic(streamUrl) -> "MandraKodi dinamico"
                        else -> try {
                            Uri.parse(streamUrl).host?.removePrefix("www.") ?: "Stream diretto"
                        } catch (_: Exception) {
                            "Stream diretto"
                        }
                    }
                    val subLabel = listOfNotNull(
                        ch.quality.takeIf { it.isNotEmpty() && idx == 0 },
                        hostLabel
                    ).joinToString(" · ")

                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = dp(64)
                        setPadding(dp(16), dp(10), dp(16), dp(10))

                        val playBadge = FrameLayout(context).apply {
                            background = GradientDrawable().apply {
                                shape = GradientDrawable.OVAL
                                setColor(c(MR.attr.colorSurfaceContainerHighest))
                            }
                            addView(ImageView(context).apply {
                                setImageResource(R.drawable.ic_play)
                                imageTintList = ColorStateList.valueOf(c(MR.attr.colorOnSurface))
                            }, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
                        }
                        addView(playBadge, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(14) })

                        val col = LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            addView(tv(labelTitle, 15f, c(MR.attr.colorOnSurface), true).apply {
                                maxLines = 1
                                ellipsize = TextUtils.TruncateAt.END
                            })
                            addView(tv(subLabel, 12f, c(MR.attr.colorOnSurfaceVariant)).apply {
                                maxLines = 1
                                ellipsize = TextUtils.TruncateAt.END
                            })
                        }
                        addView(col, LinearLayout.LayoutParams(0, WRAP, 1f))
                    }
                    addView(row)
                    setOnClickListener {
                        val rest = candidates.filter { it != streamUrl }
                        startEventOrChannelPlayback(ch.copy(url = streamUrl, fallbacks = rest))
                    }
                }
                streamsBox.addView(
                    rowCard,
                    LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(8) }
                )
            }
        }
        renderStreamRows()

        if (MatchCenter.isSoccerCandidate(ch)) {
            MatchCenter.loadAsync(ch) { matchData ->
                if (matchData != null && eventDetailView === detail) {
                    feedButtons.visibility = View.GONE
                    MatchCenter.render(this, streamsBox, matchData)
                }
            }
        }

        sortActionBtn.ring(24)
        sortActionBtn.setOnClickListener {
            if (candidates.size <= 1) {
                toast(if (candidates.isEmpty()) "Nessun flusso da ordinare" else "1 flusso disponibile")
            } else {
                newestFirst = !newestFirst
                renderStreamRows()
                toast(if (newestFirst) "Ordine flussi invertito" else "Ordine flussi predefinito")
            }
        }

        applyEventDetailInsets()
        show(detail, dir)
        detail.post { playActionBtn.requestFocus() }
    }

    private fun buildEventDetailDescription(ch: Channel): CharSequence {
        val zone = ZoneId.systemDefault()
        val sb = android.text.SpannableStringBuilder()
        val boldColor = c(MR.attr.colorOnSurface)

        fun appendBoldLine(text: String) {
            if (text.isBlank()) return
            if (sb.isNotEmpty()) sb.append("\n")
            val startIdx = sb.length
            sb.append(text)
            sb.setSpan(
                android.text.style.StyleSpan(Typeface.BOLD),
                startIdx,
                sb.length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            sb.setSpan(
                android.text.style.ForegroundColorSpan(boldColor),
                startIdx,
                sb.length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }

        if (ch.start > 0L) {
            val dt = Instant.ofEpochMilli(ch.start).atZone(zone)
            val dateFmt = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy · HH:mm", Locale.ITALIAN)
            val formatted = dt.format(dateFmt).replaceFirstChar {
                if (it.isLowerCase()) it.titlecase(Locale.ITALIAN) else it.toString()
            }
            appendBoldLine("Terminato · $formatted")
        } else {
            appendBoldLine("Evento terminato")
        }

        val compLine = listOfNotNull(
            ch.category.takeIf { it.isNotBlank() },
            ch.quality.takeIf { it.isNotBlank() }
        ).joinToString(" · ")
        appendBoldLine(compLine)

        val bodyParts = ArrayList<String>()
        if (ch.tv.isNotBlank()) bodyParts.add("Emittente: ${ch.tv}")
        if (ch.rawName.isNotBlank() && !ch.rawName.equals(ch.tv, ignoreCase = true)) {
            bodyParts.add("Canale abbinato: ${ch.rawName}")
        }
        val count = if (ch.url.isNotEmpty()) 1 + ch.fallbacks.size else 0
        bodyParts.add(
            if (count > 0) "Sorgenti trovate nelle playlist: $count"
            else "Nessun flusso attivo abbinato al momento"
        )
        if (bodyParts.isNotEmpty()) {
            if (sb.isNotEmpty()) sb.append("\n\n")
            sb.append(bodyParts.joinToString("\n"))
        }
        return sb
    }

    private fun shareEventInfo(ch: Channel) {
        val zone = ZoneId.systemDefault()
        val whenTxt = if (ch.start > 0L) {
            Instant.ofEpochMilli(ch.start).atZone(zone)
                .format(DateTimeFormatter.ofPattern("d MMM yyyy HH:mm", Locale.ITALIAN))
        } else ""
        val lines = listOfNotNull(
            ch.name,
            ch.category.takeIf { it.isNotBlank() },
            whenTxt.takeIf { it.isNotBlank() }?.let { "Calcio d'inizio: $it" },
            ch.tv.takeIf { it.isNotBlank() }?.let { "TV: $it" }
        ).joinToString("\n")
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, lines)
        }
        startActivity(Intent.createChooser(send, ch.name))
    }

    private fun showEventMoreSheet(ch: Channel) {
        val items = mutableListOf("Copia nome evento", "Condividi dettagli")
        if (ch.tv.isNotBlank() || ch.rawName.isNotBlank()) items.add("Cerca canale in Completa")
        MaterialAlertDialogBuilder(this)
            .setTitle(ch.name)
            .setItems(items.toTypedArray()) { _, which ->
                when (items[which]) {
                    "Copia nome evento" -> {
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("evento", ch.name))
                        toast("Nome evento copiato")
                    }
                    "Condividi dettagli" -> shareEventInfo(ch)
                    "Cerca canale in Completa" -> {
                        val q = ch.tv.split("·").firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                            ?: ch.rawName
                        eventDetailView = null
                        eventDetailChannel = null
                        showUser(null, source = null, fromHub = false, dir = NavDir.FORWARD)
                        searchField.editText?.setText(q)
                    }
                }
            }
            .show()
    }

    // Riga sotto il nome dell'evento: la qualità del canale trovato, oppure (calendario MandraKodi) i canali della
    // guida su cui va in onda, così si capisce quale manca nelle playlist
    private fun liveSub(ch: Channel): String = when {
        ch.quality.isNotEmpty() -> ch.quality
        ch.url.isNotEmpty() -> "Diretta"
        ch.tv.isNotEmpty() -> "Su ${ch.tv}"
        else -> "Canale non trovato"
    }

    private fun liveCard(ch: Channel): View {
        val badge = liveBadge()
        if (ch.start > 0) paintTag(badge, ch)   // orario dal sito della lega; senza orario resta LIVE
        // evento senza canale: url vuoto, quindi per logo e stemmi si usa una chiave tutta sua
        val cardKey = if (ch.url.isEmpty()) "evento:" + ch.name else ch.url
        val key = if (ch.url.isEmpty()) ch.copy(url = cardKey) else ch
        var badgesRow: View? = null
        val thumb = FrameLayout(this).apply {
            val logo = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(dp(24), dp(16), dp(24), dp(16))
                background = logoBackground(context, 12)
                clipToOutline = true   // arrotonda anche l'immagine a tutto riquadro
            }
            addView(logo, FrameLayout.LayoutParams(MATCH, MATCH))
            loadChannelLogo(logo, key)   // intanto il logo del canale; se ci sono gli stemmi della partita li sostituiscono
            SportsDb.loadThumb(logo, key) { home, away, league ->
                // thumb ricreata con gli stemmi delle due squadre e il logo del campionato (repo GitHub)
                if (badgesRow == null) {
                    val v = MatchThumb.build(context, home, away, league, ch.name)
                    badgesRow = v
                    addView(v, 1, FrameLayout.LayoutParams(MATCH, MATCH))
                }
            }
            addView(badge, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.START).apply {
                setMargins(dp(8), dp(8), 0, 0)
            })
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(thumb, LinearLayout.LayoutParams(MATCH, dp(124)).apply { setMargins(dp(8), dp(8), dp(8), 0) })
            addView(tv(ch.name, 14f, c(MR.attr.colorOnSurface), true).apply {
                minLines = 2
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(12), dp(10), dp(12), 0)
            })
            addView(tv(liveSub(ch), 12f, c(MR.attr.colorOnSurfaceVariant)).apply {
                maxLines = 1
                setPadding(dp(12), dp(2), dp(12), dp(12))
            })
        }
        return MaterialCardView(this).apply {
            radius = dp(12).toFloat()
            cardElevation = 0f
            setCardBackgroundColor(c(MR.attr.colorSurfaceContainerLow))
            isClickable = true
            isFocusable = true
            enableFocusRing()
            setOnClickListener { onChannelTap(ch) }
            addView(col)
            layoutParams = LinearLayout.LayoutParams(dp(236), WRAP).apply { rightMargin = dp(12) }
            liveCards.add(this to cardKey)
        }
    }

    private var liveBuildGen = 0

    // Ai bordi della riga il focus resta fermo: non passa alle altre categorie
    private fun fixRowEdges(row: LinearLayout) {
        for (k in 0 until row.childCount) {
            val v = row.getChildAt(k)
            v.nextFocusLeftId = View.NO_ID
            v.nextFocusRightId = View.NO_ID
        }
        if (row.childCount > 0) {
            val first = row.getChildAt(0)
            val last = row.getChildAt(row.childCount - 1)
            if (first.id == View.NO_ID) first.id = View.generateViewId()
            if (last.id == View.NO_ID) last.id = View.generateViewId()
            first.nextFocusLeftId = first.id
            last.nextFocusRightId = last.id
        }
    }

    // Le card si creano a gruppi: le prime subito (la sezione si apre senza attese), le altre
    // a pochi per volta nei fotogrammi successivi, cosi' non c'e' un blocco unico che fa laggare
    private fun buildLive(cats: List<FeaturedCategory>) {
        val gen = ++liveBuildGen
        liveBox.removeAllViews()
        liveCards.clear()
        cats.filter { it.channels.isNotEmpty() }.forEach { cat ->
            liveBox.addView(tv(cat.name, 20f, c(MR.attr.colorOnSurface), true).apply {
                setPadding(dp(4), dp(16), dp(4), dp(8))
            })
            val items = cat.channels
            val row = LinearLayout(this).apply {
                setPadding(dp(4), 0, dp(4), 0)
                val firstN = minOf(items.size, 5)
                for (k in 0 until firstN) addView(liveCard(items[k]))
            }
            fixRowEdges(row)
            if (items.size > 5) {
                var next = 5
                val step = object : Runnable {
                    override fun run() {
                        if (gen != liveBuildGen) return
                        val end = minOf(items.size, next + 3)
                        for (k in next until end) row.addView(liveCard(items[k]))
                        next = end
                        fixRowEdges(row)
                        liveSelect(currentChannel?.url)
                        if (next < items.size) ui.postDelayed(this, 16)
                    }
                }
                ui.postDelayed(step, 48)
            }
            liveBox.addView(
                HorizontalScrollView(this).apply {
                    isHorizontalScrollBarEnabled = false
                    addView(row)
                },
                LinearLayout.LayoutParams(MATCH, WRAP)
            )
        }
        liveSelect(currentChannel?.url)
    }

    // Evidenzia la card dell'evento in riproduzione 
    private fun liveSelect(url: String?) {
        val picked: Set<String> = setOfNotNull(url)
        liveCards.forEach { (card, u) ->
            card.setMarked(u in picked)
        }
    }

    // Carica le playlist in background: mostra subito quanto è già salvato (memoria/disco),
    // poi scarica gli aggiornamenti. cb(canali ordinati, errori, finale?) arriva sul thread UI.
    private var sortKey: List<List<Channel>> = emptyList()
    private var sortVal: List<Channel> = emptyList()

    // Ordinamento e unione doppioni fatti una sola volta finché le playlist non cambiano (rientrare in "Completa" è istantaneo)
    @Synchronized
    private fun sortedAll(lists: List<List<Channel>>): List<Channel> {
        if (lists.size == sortKey.size && lists.indices.all { lists[it] === sortKey[it] }) return sortVal
        val flat = lists.flatten()
        val r = MandraStreams.mergeChannels(flat)
        sortKey = lists
        sortVal = r
        return r
    }

    private fun loadPlaylistChannels(cb: (List<Channel>, Int, Boolean) -> Unit) {
        val urls = loadPlaylists()
        val autoOn = mandraAutoOn()
        val vegetaOn = vegetaAutoOn()
        if (urls.isEmpty() && !autoOn && !vegetaOn) {
            cb(emptyList(), 0, true)
            return
        }
        bg {
            val vegetaCached = if (vegetaOn) VegetaPlaylists.cached(cacheDir) else null
            val mandraCached = if (autoOn) MandraStreams.cached(cacheDir) else null
            val cached = urls.map { cachedPlaylist(it) }
            val now = System.currentTimeMillis()
            // se scaricata/salvata su disco da meno di 30 minuti non serve riscaricare liste enormi a ogni apertura
            val fresh = urls.mapIndexed { i, u -> cached[i] != null && (fetchedAt[u] ?: 0L) + 30 * 60_000L > now }
            val vegetaFresh = !vegetaOn || VegetaPlaylists.isFresh()
            val mandraFresh = !autoOn || MandraStreams.isFresh()
            val anyCached = !vegetaCached.isNullOrEmpty() || !mandraCached.isNullOrEmpty() || cached.any { it != null }
            val allFresh = fresh.all { it } && vegetaFresh && mandraFresh
            if (allFresh && anyCached) {
                val fastLists = ArrayList<List<Channel>>()
                cached.filterNotNullTo(fastLists)
                if (!vegetaCached.isNullOrEmpty()) fastLists.add(vegetaCached)
                if (!mandraCached.isNullOrEmpty()) fastLists.add(mandraCached)
                val ready = sortedAll(fastLists)
                uiSafe { cb(ready, 0, true) }
                return@bg
            }
            if (anyCached) {
                val firstLists = ArrayList<List<Channel>>()
                cached.filterNotNullTo(firstLists)
                if (!vegetaCached.isNullOrEmpty()) firstLists.add(vegetaCached)
                if (!mandraCached.isNullOrEmpty()) firstLists.add(mandraCached)
                val first = sortedAll(firstLists)
                uiSafe { cb(first, 0, false) }
            }
            val tasks = (if (!mandraFresh) 1 else 0) + (if (!vegetaFresh) 1 else 0) + fresh.count { !it }
            val pool = Executors.newFixedThreadPool(minOf(tasks.coerceAtLeast(1), 4), bgFactory)
            val vegetaFuture = if (!vegetaFresh) {
                pool.submit(Callable<List<Channel>?> { VegetaPlaylists.refresh(cacheDir) })
            } else null
            val mandraFuture = if (!mandraFresh) {
                pool.submit(Callable<List<Channel>?> { MandraStreams.refresh(cacheDir) })
            } else null
            val futures = urls.mapIndexed { i, u ->
                pool.submit(Callable<List<Channel>?> { if (fresh[i]) cached[i] else (downloadPlaylist(u) ?: cached[i]) })
            }
            val vegetaList = if (vegetaFresh) vegetaCached else try { vegetaFuture?.get() } catch (_: Exception) { vegetaCached }
            val mandraList = if (mandraFresh) mandraCached else try { mandraFuture?.get() } catch (_: Exception) { mandraCached }
            var errors = 0
            val lists = futures.map { f ->
                val r = try { f.get() } catch (e: Exception) { null }
                if (r == null) errors++
                r
            }
            pool.shutdown()
            val finalLists = ArrayList<List<Channel>>()
            lists.filterNotNullTo(finalLists)
            if (!vegetaList.isNullOrEmpty()) finalLists.add(vegetaList)
            if (!mandraList.isNullOrEmpty()) finalLists.add(mandraList)
            val all = sortedAll(finalLists)
            uiSafe { cb(all, errors, true) }
        }
    }

    // Carica i canali di una singola playlist/fonte selezionata dentro "Completa"
    private fun loadCompletaSource(source: CompletaSource) {
        if (source is CompletaSource.AllMerged) {
            loadAllChannels()
            return
        }
        val gen = loadGen
        listStatus.text = "Caricamento ${source.name}…"
        bg {
            when (source) {
                is CompletaSource.AllMerged -> Unit
                is CompletaSource.UserPlaylist -> {
                    val u = source.entry.url
                    val cached = cachedPlaylist(u)
                    val now = System.currentTimeMillis()
                    val fresh = cached != null && (fetchedAt[u] ?: 0L) + 30 * 60_000L > now
                    if (fresh && cached != null) {
                        val sorted = MandraStreams.mergeChannels(cached)
                        uiSafe {
                            if (gen != loadGen) return@uiSafe
                            setChannels(sorted)
                            listStatus.text = if (sorted.isEmpty()) "La playlist è vuota." else "${source.name} · ${sorted.size} canali"
                        }
                        return@bg
                    }
                    if (cached != null) {
                        val first = MandraStreams.mergeChannels(cached)
                        uiSafe {
                            if (gen != loadGen) return@uiSafe
                            setChannels(first)
                            listStatus.text = "${source.name} · ${first.size} canali · aggiornamento…"
                        }
                    }
                    val downloaded = downloadPlaylist(u)
                    if (downloaded == null && cached == null) {
                        val err = lastPlaylistError
                        uiSafe {
                            if (gen != loadGen) return@uiSafe
                            listStatus.text = "Errore nel caricamento di ${source.name}" + (if (err.isNotEmpty()) " ($err)" else "")
                        }
                        return@bg
                    }
                    val finalList = MandraStreams.mergeChannels(downloaded ?: cached!!)
                    val err = lastPlaylistError
                    uiSafe {
                        if (gen != loadGen) return@uiSafe
                        setChannels(finalList)
                        listStatus.text = when {
                            downloaded == null ->
                                "Errore aggiornamento ${source.name}" + (if (err.isNotEmpty()) " ($err)" else "") + " · ${finalList.size} canali"
                            finalList.isEmpty() -> "La playlist è vuota."
                            else -> "${source.name} · ${finalList.size} canali"
                        }
                    }
                }
                is CompletaSource.Vegeta -> {
                    val cached = VegetaPlaylists.cached(cacheDir)
                    if (VegetaPlaylists.isFresh() && cached.isNotEmpty()) {
                        val ready = MandraStreams.mergeChannels(cached)
                        uiSafe {
                            if (gen != loadGen) return@uiSafe
                            setChannels(ready)
                            listStatus.text = "Vegeta TV · ${ready.size} canali"
                        }
                        return@bg
                    }
                    if (cached.isNotEmpty()) {
                        val first = MandraStreams.mergeChannels(cached)
                        uiSafe {
                            if (gen != loadGen) return@uiSafe
                            setChannels(first)
                            listStatus.text = "Vegeta TV · ${first.size} canali · aggiornamento…"
                        }
                    }
                    val fresh = try { VegetaPlaylists.refresh(cacheDir) } catch (_: Exception) { null }
                    val list = fresh?.takeIf { it.isNotEmpty() } ?: cached
                    val ready = MandraStreams.mergeChannels(list)
                    uiSafe {
                        if (gen != loadGen) return@uiSafe
                        setChannels(ready)
                        listStatus.text = if (ready.isEmpty()) "Nessun canale disponibile da Vegeta TV." else "Vegeta TV · ${ready.size} canali"
                    }
                }
                is CompletaSource.Mandra -> {
                    val cached = MandraStreams.cached(cacheDir)
                    if (MandraStreams.isFresh() && cached.isNotEmpty()) {
                        val ready = MandraStreams.mergeChannels(cached)
                        uiSafe {
                            if (gen != loadGen) return@uiSafe
                            setChannels(ready)
                            listStatus.text = "MandraKodi · ${ready.size} canali"
                        }
                        return@bg
                    }
                    if (cached.isNotEmpty()) {
                        val first = MandraStreams.mergeChannels(cached)
                        uiSafe {
                            if (gen != loadGen) return@uiSafe
                            setChannels(first)
                            listStatus.text = "MandraKodi · ${first.size} canali · aggiornamento…"
                        }
                    }
                    val fresh = try { MandraStreams.refresh(cacheDir) } catch (_: Exception) { null }
                    val list = fresh?.takeIf { it.isNotEmpty() } ?: cached
                    val ready = MandraStreams.mergeChannels(list)
                    uiSafe {
                        if (gen != loadGen) return@uiSafe
                        setChannels(ready)
                        listStatus.text = if (ready.isEmpty()) "Nessun canale disponibile da MandraKodi." else "MandraKodi · ${ready.size} canali"
                    }
                }
                is CompletaSource.VegetaServer -> {
                    val srv = source.server
                    val list = VegetaPlaylists.loadSingleServerItalian(cacheDir, srv)
                    val ready = MandraStreams.mergeChannels(list)
                    uiSafe {
                        if (gen != loadGen) return@uiSafe
                        setChannels(ready)
                        listStatus.text = if (ready.isEmpty()) {
                            "Nessun canale italiano su ${srv.name}."
                        } else {
                            "${srv.name} · ${ready.size} canali italiani"
                        }
                    }
                }
            }
        }
    }

    // "Completa": tutte le playlist + playlist italiane Vegeta TV + catalogo automatico Mandra, con le categorie create da sole
    private fun loadAllChannels() {
        val gen = loadGen
        if (loadPlaylists().isEmpty() && !mandraAutoOn() && !vegetaAutoOn()) {
            listStatus.text = "Nessuna playlist: aggiungila da Impostazioni › Admin › Playlist o attiva le fonti automatiche."
            return
        }
        listStatus.text = "Caricamento canali…"
        var shown: List<Channel>? = null
        loadPlaylistChannels { all, errors, final ->
            if (gen != loadGen) return@loadPlaylistChannels
            if (shown !== all) {
                setChannels(all)
                shown = all
            }
            listStatus.text = when {
                !final -> "${all.size} canali · aggiornamento…"
                errors > 0 -> "Errore nel caricamento di $errors playlist" + (if (lastPlaylistError.isNotEmpty()) " ($lastPlaylistError)" else "") + " · ${all.size} canali"
                all.isEmpty() -> "La playlist è vuota."
                else -> "${all.size} canali"
            }
        }
    }

    private var channelsByCat: Map<String, List<Channel>> = emptyMap()
    private var defaultRows: List<ChannelAdapter.Row> = emptyList()
    private var defaultUrlIndex: Map<String, Int> = emptyMap()
    private var setChannelsGen = 0

    // Costruisce righe + indice URL -> posizione in una sola passata (O(1) su select/positionOf)
    private fun rowsAndIndex(list: List<Channel>, order: List<String>): Pair<List<ChannelAdapter.Row>, Map<String, Int>> {
        val grouped = LinkedHashMap<String, ArrayList<Channel>>()
        for (ch in list) {
            var bucket = grouped[ch.category]
            if (bucket == null) {
                bucket = ArrayList()
                grouped[ch.category] = bucket
            }
            bucket.add(ch)
        }
        return rowsAndIndexFromBuckets(grouped, order, list.size)
    }

    private fun rowsAndIndexFromBuckets(
        buckets: Map<String, List<Channel>>,
        order: List<String>,
        approxSize: Int
    ): Pair<List<ChannelAdapter.Row>, Map<String, Int>> {
        val rows = ArrayList<ChannelAdapter.Row>(approxSize + buckets.size)
        val idx = HashMap<String, Int>(approxSize.coerceAtLeast(16))
        val pos = HashMap<String, Int>(order.size * 2)
        order.forEachIndexed { i, n -> pos[n] = i }
        val entries = buckets.entries.sortedBy { pos[it.key] ?: Int.MAX_VALUE }
        for ((cat, l) in entries) {
            if (l.isEmpty()) continue
            rows.add(ChannelAdapter.Row.Header(cat, l.size))
            for (ch in l) {
                val p = rows.size
                rows.add(ChannelAdapter.Row.Item(ch))
                if (!idx.containsKey(ch.url)) idx[ch.url] = p
            }
        }
        return rows to idx
    }

    // order = ordine delle categorie deciso dall'admin (se null: ordine automatico)
    // Filtri a pulsanti Expressive: pillola tonale; quello scelto diventa giallo (evidenziatore), cambia forma e rimbalza
    private fun filterButton(group: ViewGroup, label: String, checked: Boolean): MaterialButton {
        val b = layoutInflater.inflate(R.layout.item_filter_button, group, false) as MaterialButton
        val st = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        b.backgroundTintList = ColorStateList(
            st, intArrayOf(c(MR.attr.colorSecondaryContainer), c(MR.attr.colorSurfaceContainerHighest))
        )
        b.setTextColor(
            ColorStateList(st, intArrayOf(c(MR.attr.colorOnSecondaryContainer), c(MR.attr.colorOnSurface)))
        )
        b.text = label
        b.ring(20)
        b.isChecked = checked
        return b
    }

    private val widthChangeMaxSetter by lazy {
        try {
            MaterialButton::class.java.getMethod("setWidthChangeMax", Int::class.javaPrimitiveType)
        } catch (_: Throwable) {
            null
        }
    }

    private fun rebuildChips(chips: List<CategoryChipAdapter.ChipItem>) {
        if (chips.isEmpty()) {
            chipBar.visibility = View.INVISIBLE
            chipAdapter.submit(emptyList(), null)
            return
        }
        chipBar.visibility = if (userLive) View.GONE else View.VISIBLE
        // Con playlist enormi (> 40 categorie) usa RecyclerView riciclato ma comunque animato
        if (chips.size > 40) {
            chipScroll.visibility = View.GONE
            chipList.visibility = View.VISIBLE
            chipAdapter.submit(chips, selectedCategory)
            return
        }
        chipList.visibility = View.GONE
        chipScroll.visibility = View.VISIBLE
        val labels = chips.map { it.label }
        val key = labels + (selectedCategory ?: "")
        if (key == chipsKey && chipGroup.childCount == chips.size) return
        chipsKey = key
        // Se il numero cambia sostituisco il MaterialButtonGroup intero per evitare bug di rimozione figli di Material 1.14
        if (chipGroup.childCount != chips.size) {
            val fresh = layoutInflater.inflate(R.layout.view_filter_chips, null) as HorizontalScrollView
            val g = fresh.findViewById<com.google.android.material.button.MaterialButtonGroup>(R.id.buttonGroup)
            fresh.removeView(g)
            chipScroll.removeAllViews()
            chipScroll.addView(g)
            chipGroup = g
            repeat(chips.size) { g.addView(filterButton(g, "", false), LinearLayout.LayoutParams(WRAP, WRAP)) }
        }
        val buttons = ArrayList<Pair<MaterialButton, String?>>(chips.size)
        for (i in chips.indices) {
            val item = chips[i]
            val cat = item.category
            val b = chipGroup.getChildAt(i) as MaterialButton
            b.text = item.label
            b.isChecked = cat == selectedCategory
            b.setOnClickListener {
                if (cat == selectedCategory) {
                    b.isChecked = true
                    return@setOnClickListener
                }
                selectedCategory = cat
                chipsKey = null
                buttons.forEach { (btn, other) -> btn.isChecked = other == cat }
                val targetX = (b.left - (chipScroll.width - b.width) / 2).coerceAtLeast(0)
                chipScroll.smoothScrollTo(targetX, 0)
                applyFilter()
            }
            buttons += b to cat
        }
        // Mantieni attivo il rimbalzo Expressive dei vicini fino a 24 categorie; oltre i 24 limita l'espansione per fluidita'
        if (chipGroup.childCount > 24) {
            val m = widthChangeMaxSetter
            if (m != null) for (k in 0 until chipGroup.childCount) {
                try { m.invoke(chipGroup.getChildAt(k), 0) } catch (_: Throwable) {}
            }
        }
    }

    private fun setChannels(list: List<Channel>, order: List<String>? = null) {
        val mySetGen = ++setChannelsGen
        val myFilterGen = ++filterGen
        allChannels = list
        selectedCategory = null
        query = ""
        if (searchField.editText!!.text.isNotEmpty()) searchField.editText!!.setText("")
        ui.removeCallbacks(filterRun)
        if (list.isEmpty()) {
            categories = emptyList()
            channelsByCat = emptyMap()
            defaultRows = emptyList()
            defaultUrlIndex = emptyMap()
            rebuildChips(emptyList())
            channelAdapter.submit(emptyList(), emptyMap())
            return
        }
        fun buildIndex(): Triple<List<String>, Map<String, List<Channel>>, Pair<List<ChannelAdapter.Row>, Map<String, Int>>> {
            val buckets = LinkedHashMap<String, ArrayList<Channel>>()
            for (ch in list) {
                var b = buckets[ch.category]
                if (b == null) {
                    b = ArrayList()
                    buckets[ch.category] = b
                }
                b.add(ch)
            }
            val cats = order ?: Categorizer.sortCategories(buckets.keys)
            val rowsPair = rowsAndIndexFromBuckets(buckets, cats, list.size)
            return Triple(cats, buckets, rowsPair)
        }
        fun applyBuilt(built: Triple<List<String>, Map<String, List<Channel>>, Pair<List<ChannelAdapter.Row>, Map<String, Int>>>) {
            val (cats, buckets, rowsPair) = built
            categories = cats
            channelsByCat = buckets
            defaultRows = rowsPair.first
            defaultUrlIndex = rowsPair.second
            val chips = ArrayList<CategoryChipAdapter.ChipItem>(cats.size + 1)
            chips.add(CategoryChipAdapter.ChipItem("Tutti (${list.size})", null))
            for (cat in cats) {
                val cnt = buckets[cat]?.size ?: 0
                if (cnt > 0) chips.add(CategoryChipAdapter.ChipItem("$cat ($cnt)", cat))
            }
            rebuildChips(chips)
            if (selectedCategory == null && query.isEmpty()) {
                channelAdapter.submit(defaultRows, defaultUrlIndex)
            } else {
                applyFilter()
            }
        }
        if (list.size <= 300) {
            applyBuilt(buildIndex())
            return
        }
        try {
            filterExec.execute {
                if (mySetGen != setChannelsGen) return@execute
                val built = try { buildIndex() } catch (_: Throwable) { return@execute }
                runOnUiThread {
                    if (mySetGen == setChannelsGen && myFilterGen == filterGen && !isFinishing && !isDestroyed) {
                        applyBuilt(built)
                    }
                }
            }
        } catch (_: Exception) {
            applyBuilt(buildIndex())
        }
    }

    private val filterRun = Runnable { applyFilter() }

    private var filterGen = 0
    private val filterExec by lazy {
        java.util.concurrent.ThreadPoolExecutor(
            1, 1, 5, java.util.concurrent.TimeUnit.SECONDS,
            java.util.concurrent.LinkedBlockingQueue<Runnable>(), bgFactory
        ).apply { allowCoreThreadTimeOut(true) }
    }

    // Filtro + raggruppamento per categoria: con migliaia di canali usa i bucket precalcolati in background
    private fun applyFilter() {
        val gen = ++filterGen
        val cat = selectedCategory
        val q = query.trim()
        // Caso più comune ("Tutti" senza ricerca): riusa istantaneamente la lista già pronta
        if (cat == null && q.isEmpty() && defaultRows.isNotEmpty()) {
            channelAdapter.submit(defaultRows, defaultUrlIndex)
            return
        }
        val source = if (cat != null) (channelsByCat[cat] ?: emptyList()) else allChannels
        val order = categories
        fun work(): Pair<List<ChannelAdapter.Row>, Map<String, Int>>? {
            if (q.isEmpty()) {
                return if (cat != null) {
                    val rows = ArrayList<ChannelAdapter.Row>(source.size + 1)
                    val idx = HashMap<String, Int>(source.size.coerceAtLeast(16))
                    if (source.isNotEmpty()) {
                        rows.add(ChannelAdapter.Row.Header(cat, source.size))
                        for (ch in source) {
                            val p = rows.size
                            rows.add(ChannelAdapter.Row.Item(ch))
                            if (!idx.containsKey(ch.url)) idx[ch.url] = p
                        }
                    }
                    rows to idx
                } else rowsAndIndex(source, order)
            }
            val filtered = ArrayList<Channel>()
            for (i in source.indices) {
                if ((i and 2047) == 0 && gen != filterGen) return null
                val ch = source[i]
                if (ch.name.contains(q, ignoreCase = true)) filtered.add(ch)
            }
            if (gen != filterGen) return null
            return rowsAndIndex(filtered, order)
        }
        if (source.size <= 300) {
            val res = work() ?: return
            channelAdapter.submit(res.first, res.second)
            return
        }
        try {
            filterExec.execute {
                if (gen != filterGen) return@execute
                val res = try { work() } catch (_: Throwable) { return@execute } ?: return@execute
                runOnUiThread {
                    if (gen == filterGen && !isFinishing && !isDestroyed) channelAdapter.submit(res.first, res.second)
                }
            }
        } catch (_: Exception) {
            val res = work() ?: return
            channelAdapter.submit(res.first, res.second)
        }
    }

    // Mostra nell'interfaccia il canale scelto (titolo, logo, evidenziazione), senza toccare il player
    private fun showNowPlaying(ch: Channel) {
        nowTitle.text = ch.name
        nowSub.text = "Diretta · ${ch.category}" + if (ch.quality.isNotEmpty()) " · ${ch.quality}" else ""
        titleView.text = ch.name
        setError("")
        nowLogo.visibility = View.VISIBLE
        loadChannelLogo(nowLogo, ch)
        channelAdapter.select(ch.url)
        liveSelect(ch.url)
    }

    private val triedUrls = HashSet<String>()
    private var mandraRescueDone = false

    // Chiave della "linea" (host + eventuale username Xtream): due server diversi o due account diversi
    // sullo stesso canale hanno chiavi distinte e possono riprodurre in parallelo su più dispositivi!
    private fun streamLineKey(url: String): String {
        val raw = url.substringBefore('|')
        if (MandraStreams.isDynamic(raw)) return raw.substringBeforeLast('/')
        return try {
            val u = java.net.URI(raw)
            val host = (u.host ?: "").lowercase(Locale.ROOT)
            val port = if (u.port > 0) ":${u.port}" else ""
            val segs = (u.path ?: "").split('/').filter { it.isNotEmpty() }
            val user = when {
                segs.size >= 4 && segs[0].equals("live", ignoreCase = true) -> segs[1].lowercase(Locale.ROOT)
                segs.size == 3 -> segs[0].lowercase(Locale.ROOT)
                else -> ""
            }
            if (user.isNotEmpty()) "$host$port/$user" else "$host$port"
        } catch (_: Exception) {
            hostOf(url)
        }
    }

    // Costruisce la coda candidati seguendo l'ordine naturale delle fonti (senza rotazioni casuali per dispositivo):
    // - converte sempre in HLS (.m3u8) tutte le fonti Xtream/Vegeta eliminando i duplicati .ts
    // - limita i resolver dinamici ridondanti (max 2 Vavoo, 1 Kool, 1 Daddy) per non bloccarsi mai su rete mobile
    // - mette prima gli host sani rispetto a quelli risultati instabili negli ultimi 5 minuti
    private fun collectChannelCandidates(ch: Channel): List<String> {
        val primary = LinkedHashSet<String>()
        var vavooCount = 0
        var koolCount = 0
        var daddyCount = 0
        fun accept(u: String) {
            if (u.isEmpty() || "pcdn07.cssott02.com" in u || u.startsWith("mandra://amstaff/")) return
            when {
                u.startsWith("mandra://vavoo/") -> {
                    if (vavooCount >= 2) return
                    vavooCount++
                }
                u.startsWith("mandra://kool/") -> {
                    if (koolCount >= 1) return
                    koolCount++
                }
                u.startsWith("mandra://daddy/") -> {
                    if (daddyCount >= 1) return
                    daddyCount++
                }
            }
            val hlsU = toXtreamHlsOnly(u)
            if (!XtreamHls.isExplicitTs(hlsU)) primary.add(hlsU)
        }
        accept(ch.url)
        ch.fallbacks.forEach { accept(it) }

        val healthyPrimary = ArrayList<String>()
        val unstablePrimary = ArrayList<String>()
        for (u in primary) {
            if (isHostUnstable(u)) unstablePrimary.add(u) else healthyPrimary.add(u)
        }
        val out = ArrayList<String>(primary.size)
        out.addAll(healthyPrimary)
        out.addAll(unstablePrimary)
        return out
    }

    private fun playChannel(ch: Channel) {
        val gen = ++playGen
        cancelStreamRecovery()
        currentChannel = ch
        currentUrl = ""
        wasPlayingCurrentUrl = false
        currentUrlPlayingSince = 0L
        sameUrlReconnects = 0
        behindLiveRetries = 0
        queueRecycles = 0
        shortDropCount = 0
        resetStreamStats()
        lastRebufferMarkAt = 0L
        rebufferTimes.clear()
        hadAnyPlaybackInSession = false
        triedUrls.clear()
        mandraRescueDone = false
        fallbackQueue.clear()
        fallbackQueue.addAll(collectChannelCandidates(ch))
        playerCookies.clear()
        abortPlayerHttpCalls()
        player.stop()
        player.clearMediaItems()
        showNowPlaying(ch)
        updateStreamControls()
        spinner.visibility = View.VISIBLE
        playBtn.visibility = View.INVISIBLE
        showControls()
        tryNextCandidate(gen, null)
    }

    // Prova il prossimo flusso disponibile: se è un indirizzo dinamico Mandra (mandra://...) lo risolve in background
    private fun tryNextCandidate(gen: Int, lastErr: PlaybackException?) {
        if (gen != playGen) return
        var next: String? = null
        while (fallbackQueue.isNotEmpty()) {
            val cand = fallbackQueue.removeFirst()
            if (cand.isNotEmpty() && triedUrls.add(cand)) {
                next = cand
                break
            }
        }
        if (next == null) {
            val chName = currentChannel?.name.orEmpty()
            val autoOn = mandraAutoOn()
            val vegetaOn = vegetaAutoOn()
            if (!mandraRescueDone && chName.isNotEmpty() && (autoOn || vegetaOn)) {
                mandraRescueDone = true
                spinner.visibility = View.VISIBLE
                playBtn.visibility = View.INVISIBLE
                bg {
                    val extra = ArrayList<String>()
                    if (vegetaOn) {
                        if (!VegetaPlaylists.isFresh()) {
                            try { VegetaPlaylists.refresh(cacheDir) } catch (_: Exception) {}
                        }
                        extra.addAll(VegetaPlaylists.fallbacksForName(cacheDir, chName))
                    }
                    if (autoOn) {
                        if (!MandraStreams.isFresh()) {
                            try { MandraStreams.refresh(cacheDir) } catch (_: Exception) {}
                        }
                        extra.addAll(MandraStreams.fallbacksForName(cacheDir, chName))
                    }
                    uiSafe {
                        if (gen != playGen) return@uiSafe
                        for (rawU in extra) {
                            val hlsU = toXtreamHlsOnly(rawU)
                            if (hlsU !in triedUrls && hlsU !in fallbackQueue) fallbackQueue.add(hlsU)
                        }
                        tryNextCandidate(gen, lastErr)
                    }
                }
                return
            }
            // Se durante questa visione il canale aveva già trasmesso, riprova un nuovo giro dei server dopo una breve pausa
            val ch = currentChannel
            if (hadAnyPlaybackInSession && queueRecycles < 2 && ch != null) {
                queueRecycles++
                val lastUrl = currentUrl
                triedUrls.clear()
                fallbackQueue.clear()
                fallbackQueue.addAll(collectChannelCandidates(ch))
                if (lastUrl.isNotEmpty()) deprioritizeHost(lastUrl)
                if (fallbackQueue.isNotEmpty()) {
                    spinner.visibility = View.VISIBLE
                    playBtn.visibility = View.INVISIBLE
                    val r = Runnable {
                        reconnectRun = null
                        if (gen != playGen) return@Runnable
                        tryNextCandidate(gen, lastErr)
                    }
                    reconnectRun = r
                    ui.postDelayed(r, 1_200L)
                    return
                }
            }
            cancelStreamRecovery()
            currentUrl = ""
            updateStreamControls()
            spinner.visibility = View.GONE
            playBtn.visibility = View.VISIBLE
            showControls()
            val msg = if (lastErr != null) {
                val http = (lastErr.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
                "Impossibile riprodurre questo canale (${lastErr.errorCodeName}${if (http != null) ", HTTP $http" else ""})."
            } else {
                "Impossibile risolvere il flusso di questo canale al momento."
            }
            setError(msg)
            if (fullscreen) toast(msg)
            return
        }
        if (!MandraStreams.isDynamic(next)) {
            launchDirectUrl(gen, next)
            return
        }
        spinner.visibility = View.VISIBLE
        playBtn.visibility = View.INVISIBLE
        // Watchdog di sicurezza sulla risoluzione dinamica (4.5s): se un dominio resolver (es. vavoo.to / kool.to)
        // è filtrato dall'operatore mobile sul telefono, non blocca mai la coda ma salta subito al server successivo!
        val dynUrl = next
        var finished = false
        val resolveTimeoutRun = Runnable {
            if (gen != playGen || finished) return@Runnable
            finished = true
            markHostUnstable(dynUrl)
            deprioritizeHost(dynUrl)
            tryNextCandidate(gen, lastErr)
        }
        ui.postDelayed(resolveTimeoutRun, 4_500L)
        bg {
            val resolved = MandraStreams.resolve(dynUrl)
            uiSafe {
                ui.removeCallbacks(resolveTimeoutRun)
                if (gen != playGen || finished) return@uiSafe
                finished = true
                val fresh = resolved.map { toXtreamHlsOnly(it) }
                    .filter { !XtreamHls.isExplicitTs(it) && it !in triedUrls }
                if (fresh.isEmpty()) {
                    markHostUnstable(dynUrl)
                    deprioritizeHost(dynUrl)
                    tryNextCandidate(gen, lastErr)
                } else {
                    for (i in fresh.lastIndex downTo 1) {
                        val r = fresh[i]
                        if (r !in fallbackQueue) fallbackQueue.addFirst(r)
                    }
                    triedUrls.add(fresh[0])
                    launchDirectUrl(gen, fresh[0])
                }
            }
        }
    }

    private fun launchDirectUrl(gen: Int, url: String) {
        if (gen != playGen) return
        cancelStreamRecovery()
        currentUrl = url
        wasPlayingCurrentUrl = false
        currentUrlPlayingSince = 0L
        sameUrlReconnects = 0
        behindLiveRetries = 0
        lastRebufferMarkAt = 0L
        rebufferTimes.clear()
        val clean = url.substringBefore('|').substringBefore('?')
        triedHls = clean.contains(".m3u8", ignoreCase = true)
        firstPlayError = null
        start(url, triedHls)
    }

    // ---------- Schermata admin: playlist + sezioni, categorie e canali ----------

    private fun scroll(v: View): View = ScrollView(this).apply { scrollbar(); addView(v) }

    // Contenitore con i margini dei dialog
    private fun padBox(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(24), dp(8), dp(24), 0)
        views.forEach { addView(it, LinearLayout.LayoutParams(MATCH, WRAP)) }
    }

    // Dialog che si ridimensiona con la tastiera (serve in orizzontale)
    private fun showDialog(b: MaterialAlertDialogBuilder) = b.create().also {
        it.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        it.show()
    }

    // Nessuna barra di scorrimento (slider): le liste scorrono solo col dito o col telecomando
    private fun <T : View> T.scrollbar(): T {
        isVerticalScrollBarEnabled = false
        return this
    }

    // Evidenziazione ben visibile (anello + sfondo colorato) per pulsanti, chip e righe quando hanno il focus
    private fun <T : View> T.ring(radiusDp: Int, color: Int = focusColor(context)): T {
        val d = focusRingDrawable(color, dp(3), false, dp(radiusDp).toFloat(), fill = true)
        // i pulsanti Material hanno margini interni (inset) sopra/sotto: l'anello li segue, così combacia col pulsante
        foreground = if (this is MaterialButton) InsetDrawable(d, 0, insetTop, 0, insetBottom) else d
        // i chip hanno un'area di tocco più grande del chip: la tolgo, così l'anello è grande quanto il chip
        if (this is Chip) setEnsureMinTouchTargetSize(false)
        return this
    }

    private fun outlinedBtn(label: String, onClick: () -> Unit) =
        MaterialButton(this, null, MR.attr.materialButtonOutlinedStyle).apply {
            text = label
            setOnClickListener { onClick() }
            ring(24)
        }

    // Categorie Impostazioni stile Echo Expressive:
    // 0 = Lettore, 1 = Aspetto e stile, 2 = Altro (sezioni + sorgenti auto), 3 = Playlist, 4 = Informazioni app
    private fun adminCategoryMeta(): Pair<Int, String> = when (adminTab) {
        0 -> R.drawable.ic_play_circle to "Lettore"
        1 -> R.drawable.ic_palette to "Aspetto e stile"
        2 -> if (adminEditing != null) {
            val sec = Sections.load(prefs).firstOrNull { it.id == adminEditing }
            (if (sec != null) Sections.iconRes(sec.icon) else R.drawable.ic_sec_home) to (sec?.name ?: "Sezione")
        } else R.drawable.ic_more_horiz to "Altro"
        3 -> R.drawable.ic_sec_library to "Playlist"
        else -> R.drawable.ic_info to "Informazioni"
    }

    private fun syncAdminCollapse(scrollY: Int) {
        if (!::adminHeroBox.isInitialized) return
        val maxCollapse = dp(128).toFloat().coerceAtLeast(1f)
        val p = (scrollY / maxCollapse).coerceIn(0f, 1f)
        // L'icona grande e il titolo grande sfumano e salgono mentre la barra compatta compare
        adminHeroBox.alpha = (1f - p * 1.35f).coerceIn(0f, 1f)
        adminHeroBox.translationY = -scrollY * 0.25f
        val compactAlpha = ((p - 0.55f) / 0.45f).coerceIn(0f, 1f)
        adminTopTitle.alpha = compactAlpha
        adminTopDivider.alpha = compactAlpha
    }

    private fun updateAdminNavFade() {
        if (!::adminNavFade.isInitialized) return
        val bg = c(android.R.attr.colorBackground)
        adminNavFade.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(bg and 0x00FFFFFF, bg)
        )
        adminNavFade.visibility = if (fadedNavBarOn()) View.VISIBLE else View.GONE
    }

    private fun buildAdmin() {
        val bg = c(android.R.attr.colorBackground)
        val onC = c(MR.attr.colorOnSurface)

        val backBtn = iconBtn(R.drawable.ic_back, onC, dp(12), null) { adminBack() }.apply {
            contentDescription = "Indietro"
        }
        adminTopTitle = tv("Aspetto e stile", 22f, onC, false).apply {
            alpha = 0f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(bg)
            setPadding(dp(8), dp(4), dp(16), dp(4))
            minimumHeight = dp(56)
            addView(backBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(adminTopTitle, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = dp(12) })
        }
        adminTopDivider = View(this).apply {
            setBackgroundColor(c(MR.attr.colorOutlineVariant))
            alpha = 0f
        }

        adminHeroIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_palette)
            imageTintList = ColorStateList.valueOf(onC)
        }
        adminHeroTitle = tv("Aspetto e stile", 34f, onC, false).apply {
            setPadding(0, dp(20), 0, 0)
        }
        adminHeroBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(18), dp(24), dp(24))
            addView(adminHeroIcon, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(adminHeroTitle, LinearLayout.LayoutParams(MATCH, WRAP))
        }

        adminList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, dp(16), dp(96))
        }

        val scrollContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(adminHeroBox, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(adminList, LinearLayout.LayoutParams(MATCH, WRAP))
        }

        adminScroll = androidx.core.widget.NestedScrollView(this).apply {
            scrollbar()
            isFillViewport = true
            addView(scrollContent, ViewGroup.LayoutParams(MATCH, WRAP))
            setOnScrollChangeListener { _, _, scrollY, _, _ ->
                syncAdminCollapse(scrollY)
            }
        }

        fab = ExtendedFloatingActionButton(this).apply {
            text = "Nuova categoria"
            setIconResource(R.drawable.ic_add)
            setOnClickListener {
                if (adminTab == 2 && adminEditing != null) categoryDialog(null)
            }
        }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(topBar, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(adminTopDivider, LinearLayout.LayoutParams(MATCH, dp(1)))
            addView(adminScroll, lp(0, 1f))
        }

        adminNavFade = View(this).apply {
            isClickable = false
            isFocusable = false
        }
        updateAdminNavFade()

        adminView = FrameLayout(this).apply {
            setBackgroundColor(bg)
            addView(column, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(adminNavFade, FrameLayout.LayoutParams(MATCH, dp(36), Gravity.BOTTOM))
            addView(fab, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.END).apply {
                setMargins(0, 0, dp(16), dp(16))
            })
        }
        applyAdminLayout()
    }

    private fun applyAdminLayout() {
        val (iconRes, titleText) = adminCategoryMeta()
        if (::adminHeroIcon.isInitialized) {
            adminHeroIcon.setImageResource(iconRes)
            adminHeroTitle.text = titleText
            adminTopTitle.text = titleText
        }
        updateAdminNavFade()
    }

    private fun showAdmin(resetEditing: Boolean = true, dir: NavDir = NavDir.FORWARD) {
        if (resetEditing) adminEditing = null
        applyAdminLayout()
        refreshAdmin(keepScroll = false)
        show(adminView, dir)
    }

    private fun refreshAdmin(keepScroll: Boolean = true) {
        applyAdminLayout()
        val prevY = if (keepScroll && ::adminScroll.isInitialized) adminScroll.scrollY else 0
        adminList.removeAllViews()
        // Il pulsante flottante serve solo dentro una sezione (nuova categoria)
        fab.visibility = if (adminTab == 2 && adminEditing != null) View.VISIBLE else View.GONE
        when {
            adminTab == 0 -> refreshPlayerSettings()
            adminTab == 1 -> refreshAppearanceSettings()
            adminTab == 2 && adminEditing != null -> {
                fab.text = "Nuova categoria"
                refreshFeatured()
            }
            adminTab == 2 -> refreshOtherSettings()
            adminTab == 3 -> refreshPlaylists()
            else -> refreshAboutSettings()
        }
        linkRows(adminList)
        if (!keepScroll && ::adminScroll.isInitialized) {
            adminScroll.scrollTo(0, 0)
            syncAdminCollapse(0)
        } else if (::adminScroll.isInitialized) {
            syncAdminCollapse(prevY)
        }
    }

    private fun hasFocusable(v: View): Boolean =
        v.isFocusable || (v is ViewGroup && (0 until v.childCount).any { hasFocusable(v.getChildAt(it)) })

    /**
     * Telecomando: collega i punti di focus delle righe dell'admin.
     * Destra/sinistra passano da card a matita a cestino; su/giù restano sulla stessa colonna
     * (cestino → cestino, matita → matita), senza "giri" per arrivare ai pulsanti.
     */
    private fun linkRows(container: ViewGroup) {
        fun idOf(v: View): Int {
            if (v.id == View.NO_ID) v.id = View.generateViewId()
            return v.id
        }
        var prev: List<View>? = null
        for (k in 0 until container.childCount) {
            val child = container.getChildAt(k)
            val items = (child.tag as? FocusRow)?.items?.takeIf { it.isNotEmpty() }
            if (items == null) {
                // un pulsante "libero" in mezzo (es. Aggiungi playlist) interrompe il collegamento: resta raggiungibile
                if (hasFocusable(child)) prev = null
                continue
            }
            items.forEachIndexed { n, v ->
                if (n > 0) v.nextFocusLeftId = idOf(items[n - 1])
                if (n < items.size - 1) v.nextFocusRightId = idOf(items[n + 1])
            }
            prev?.let { a ->
                a.forEachIndexed { n, v ->
                    val fromEnd = a.size - 1 - n
                    v.nextFocusDownId = idOf(items[maxOf(items.size - 1 - fromEnd, 0)])
                }
                items.forEachIndexed { n, v ->
                    val fromEnd = items.size - 1 - n
                    v.nextFocusUpId = idOf(a[maxOf(a.size - 1 - fromEnd, 0)])
                }
            }
            prev = items
        }
    }

    // Torna indietro: dalla gestione di una sezione all'elenco, altrimenti alla home
    private fun adminBack() {
        if (adminTab == 2 && adminEditing != null) {
            adminEditing = null
            refreshAdmin(keepScroll = false)
        } else goHome()
    }

    // --- Tab Admin: elenco delle sezioni della home ---

    private fun refreshSections() {
        val sectionCard = expressiveCard {
            addView(expressiveSectionHeader("Sezioni della home"))
            addView(
                tv(
                    "Tocca una sezione per gestire categorie e canali. Con l'icona di condivisione la mandi a tutti quelli che hanno l'app; con la matita cambi nome, icona, descrizione e tipo; tenendo premuto la sposti su o giù.",
                    13f, c(MR.attr.colorOnSurfaceVariant)
                ).apply { setPadding(dp(4), 0, dp(4), dp(12)) }
            )
            addView(addButton("Nuova sezione") { sectionDialog(null) }, LinearLayout.LayoutParams(WRAP, WRAP))
            val sections = Sections.load(prefs)
            if (sections.isEmpty()) {
                addView(
                    tv("Nessuna sezione. Creane una con \"Nuova sezione\".", 14f, c(MR.attr.colorOnSurfaceVariant))
                        .apply { setPadding(dp(4), dp(16), dp(4), 0) }
                )
            }
            sections.forEachIndexed { i, sec ->
                val secCats = Featured.load(prefs, sec.id)
                val n = secCats.sumOf { c0 ->
                    if (sec.isLive && LiveFixtures.isAuto(c0.name)) autoEvents[c0.name]?.size ?: 0 else c0.channels.size
                }
                val del = {
                    confirmDelete("La sezione \"${sec.name}\" e tutti i suoi canali") { deleteSection(sec.id) }
                }
                val unit = if (sec.isLive) "eventi" else "canali"
                val count = "$n $unit"
                val shared = SharedSections.isShared(prefs, sec.id)
                val base = if (sec.description.isBlank()) count else "${sec.description} · $count"
                val sub = if (shared) "$base · condivisa" else base
                val card = itemCard(
                    title = sec.name, sub = sub, selected = false,
                    onClick = { adminEditing = sec.id; refreshAdmin(keepScroll = false) },
                    onEdit = { sectionDialog(i) },
                    onDelete = del,
                    onShare = { shareSection(sec) },
                    shareActive = shared
                )
                card.setOnLongClickListener {
                    showMoveMenu(card, i, sections.size) { d -> moveSection(i, d) }
                    true
                }
                addView(card)
            }
        }
        adminList.addView(sectionCard)
        linkRows(sectionCard)
    }

    // Menu del tocco prolungato: sposta l'elemento di una posizione su o giù (total = quanti elementi ci sono)
    private fun showMoveMenu(anchor: View, i: Int, total: Int, move: (Int) -> Unit) {
        if (total < 2) return
        val m = PopupMenu(this, anchor)
        if (i > 0) m.menu.add(0, 1, 0, "Sposta su")
        if (i < total - 1) m.menu.add(0, 2, 1, "Sposta giù")
        m.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> move(-1)
                2 -> move(1)
            }
            true
        }
        m.show()
    }

    // L'ordine delle sezioni vale anche nella home
    private fun moveSection(i: Int, delta: Int) {
        val l = Sections.load(prefs)
        val j = i + delta
        if (i in l.indices && j in l.indices) {
            val x = l.removeAt(i)
            l.add(j, x)
            Sections.save(prefs, l)
        }
        refreshAdmin()
    }

    private fun deleteSection(id: String) {
        val l = Sections.load(prefs)
        val name = l.firstOrNull { it.id == id }?.name ?: ""
        if (SharedSections.isOwned(prefs, id)) {
            bg {
                val r = SharedSections.unpublish(prefs, id, name)
                if (!r.ok) runOnUiThread { toast("Eliminata qui, ma non dalla condivisione: ${r.message}") }
            }
        }
        l.removeAll { it.id == id }
        Sections.save(prefs, l)
        Featured.delete(prefs, id)
        refreshAdmin()
    }

    // Condivisione a tutti: pubblica la sezione nel repo GitHub, da lì la scaricano tutte le installazioni
    private fun shareSection(sec: Section) {
        val owned = SharedSections.isOwned(prefs, sec.id)
        val shared = SharedSections.isShared(prefs, sec.id)
        // Mai condivisa e nessun token: prima si imposta il token. Se è già condivisa si va dritti al menu.
        if (!shared && SharedSections.token(prefs).isEmpty()) {
            tokenDialog { shareSection(sec) }
            return
        }
        // il token serve solo al momento di scrivere su GitHub
        fun withToken(go: () -> Unit) {
            if (SharedSections.token(prefs).isEmpty()) tokenDialog { go() } else go()
        }
        val labels = mutableListOf<String>()
        if (!shared) labels.add("Condividi con tutti")
        if (owned) labels.add("Aggiorna per tutti")
        if (shared) labels.add("Smetti di condividere")
        labels.add("Cambia token GitHub")
        MaterialAlertDialogBuilder(this)
            .setTitle(if (shared) "\"${sec.name}\" è condivisa" else "Condividi \"${sec.name}\"")
            .setItems(labels.toTypedArray()) { _, which ->
                when (labels[which]) {
                    "Smetti di condividere" -> withToken {
                        runShare("Non è più condivisa") { SharedSections.unpublish(prefs, sec.id, sec.name) }
                    }
                    "Cambia token GitHub" -> tokenDialog { }
                    else -> withToken {
                        val cats = Featured.load(prefs, sec.id)
                        runShare("Condivisa: la ricevono entro pochi minuti") { SharedSections.publish(prefs, sec, cats) }
                    }
                }
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    private fun runShare(okMsg: String, job: () -> SharedSections.Result) {
        toast("Invio in corso…")
        bg {
            val r = job()
            runOnUiThread {
                Toast.makeText(this, if (r.ok) okMsg else r.message, Toast.LENGTH_LONG).show()
                if (currentView === adminView && adminEditing == null) refreshAdmin()
            }
        }
    }

    private fun tokenDialog(then: () -> Unit) {
        val til = field("Token GitHub")
        til.editText!!.setText(SharedSections.token(prefs))
        showDialog(
            MaterialAlertDialogBuilder(this)
                .setTitle("Token GitHub")
                .setView(scroll(padBox(
                    tv(
                        "Per condividere serve un token GitHub (una volta sola; resta solo su questo dispositivo).\n\n" +
                            "1. github.com › Settings › Developer settings › Fine-grained tokens › Generate new token\n" +
                            "2. Repository access: solo test-app-android\n" +
                            "3. Permissions › Contents: Read and write\n" +
                            "4. Copia qui il token.",
                        13f, c(MR.attr.colorOnSurfaceVariant)
                    ),
                    til
                )))
                .setPositiveButton("Salva") { _, _ ->
                    val t = til.editText!!.text.toString().trim()
                    SharedSections.setToken(prefs, t)
                    if (t.isNotEmpty()) then()
                }
                .setNegativeButton("Annulla", null)
        )
    }

    // Nome + icona. index == null: nuova sezione; altrimenti modifica
    private fun sectionDialog(index: Int?) {
        val list = Sections.load(prefs)
        val cur = index?.let { list.getOrNull(it) }
        val til = field("Nome sezione (es. Sport)")
        if (cur != null) til.editText!!.setText(cur.name)
        val tilDesc = field("Descrizione (facoltativa)")
        if (cur != null) tilDesc.editText!!.setText(cur.description)
        var icon = cur?.icon ?: Sections.ICONS.first().first
        val label = tv("Icona", 13f, c(MR.attr.colorOnSurfaceVariant)).apply { setPadding(0, dp(16), 0, dp(8)) }
        val picker = iconPicker(icon) { icon = it }
        // Il tipo si può cambiare anche dopo: categorie e canali restano gli stessi, cambia solo come si vedono
        val typeLabel = tv("Tipo di sezione", 13f, c(MR.attr.colorOnSurfaceVariant)).apply { setPadding(0, dp(16), 0, dp(4)) }
        val radioChannels = MaterialRadioButton(this).apply {
            id = View.generateViewId(); text = "Lista di canali"; isChecked = cur?.isLive != true
        }
        val radioLive = MaterialRadioButton(this).apply {
            id = View.generateViewId(); text = "Eventi live"; isChecked = cur?.isLive == true
        }
        val typeGroup = android.widget.RadioGroup(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(radioChannels)
            addView(radioLive)
        }
        val body = mutableListOf<View>(til, tilDesc)
        body.add(typeLabel)
        body.add(typeGroup)
        if (cur != null) body.add(
            tv("Cambiando tipo restano le stesse categorie e gli stessi elementi.", 12f, c(MR.attr.colorOnSurfaceVariant))
        )
        body.add(label)
        body.add(picker)
        showDialog(
            MaterialAlertDialogBuilder(this)
                .setTitle(if (cur == null) "Nuova sezione" else "Modifica sezione")
                .setView(scroll(padBox(*body.toTypedArray())))
                .setPositiveButton(if (cur == null) "Aggiungi" else "Salva") { _, _ ->
                    val n = til.editText!!.text.toString().trim()
                    val desc = tilDesc.editText!!.text.toString().trim()
                    if (n.isEmpty()) toast("Scrivi un nome")
                    else if (list.any { it.id != cur?.id && it.name.equals(n, ignoreCase = true) })
                        toast("Esiste già una sezione con questo nome")
                    else {
                        if (cur == null) list.add(
                            Section(Sections.newId(), n, icon, desc, if (radioLive.isChecked) Section.LIVE else Section.CHANNELS)
                        )
                        else list[index!!] = cur.copy(
                            name = n, icon = icon, description = desc,
                            type = if (radioLive.isChecked) Section.LIVE else Section.CHANNELS
                        )
                        Sections.save(prefs, list)
                        refreshAdmin()
                    }
                }
                .setNegativeButton("Annulla", null)
        )
    }

    // Griglia di icone: quella scelta è evidenziata
    private fun iconPicker(selected: String, onPick: (String) -> Unit): View {
        val grid = android.widget.GridLayout(this).apply { columnCount = 5 }
        val cells = mutableListOf<Pair<String, ImageView>>()
        fun paint(sel: String) {
            cells.forEach { (key, v) ->
                val on = key == sel
                v.imageTintList = ColorStateList.valueOf(
                    c(if (on) MR.attr.colorOnSecondaryContainer else MR.attr.colorOnSurfaceVariant)
                )
                v.background = if (on) GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(c(R.attr.pezSelection))
                } else selectable()
            }
        }
        Sections.ICONS.forEach { (key, res) ->
            val v = ImageView(this).apply {
                setImageResource(res)
                setPadding(dp(12), dp(12), dp(12), dp(12))
                setOnClickListener {
                    onPick(key)
                    paint(key)
                }
            }
            cells.add(key to v)
            grid.addView(v, android.widget.GridLayout.LayoutParams().apply {
                width = dp(52)
                height = dp(52)
            })
        }
        paint(selected)
        return grid
    }

    // --- Categorie impostazioni Expressive (Lettore / Aspetto e stile / Altro / Informazioni) ---

    private val themeKeys = listOf("light", "dark", "system")
    private val themeLabels = arrayOf("Chiaro", "Scuro", "Sistema")
    private val accentSwatches = listOf(
        Triple("blue", "Blu cielo", 0xFFAFC6FF.toInt()),
        Triple("lavender", "Lavanda", 0xFFD7BAFB.toInt()),
        Triple("emerald", "Smeraldo", 0xFF92D5AB.toInt()),
        Triple("amber", "Ambra", 0xFFF8BD48.toInt()),
        Triple("rose", "Rosa", 0xFFFFB1C0.toInt()),
        Triple("teal", "Turchese", 0xFF80D4DC.toInt())
    )
    private val bufferKeys = listOf("low", "balanced", "high")
    private val bufferLabels = arrayOf(
        "Basso (minima latenza · ~10s)",
        "Bilanciato (consigliato · ~14s)",
        "Anti-lag (massima stabilità · ~22s)"
    )
    private fun liveBufferKey(): String = prefs.getString("live_buffer", "balanced") ?: "balanced"

    // Contenitore arrotondato Expressive (28dp) stile Echo Expressive
    private fun expressiveCard(build: LinearLayout.() -> Unit): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(28).toFloat()
                setColor(ContextCompat.getColor(context, R.color.pez_settings_card))
            }
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            setPadding(0, dp(22), 0, dp(22))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                bottomMargin = dp(16)
            }
            build()
        }
    }

    // Intestazione sezione interna (es. "Colori", "Riproduzione") in colore d'accento
    private fun expressiveSectionHeader(title: String): TextView {
        val accentCol = if (customAccentOn()) {
            c(androidx.appcompat.R.attr.colorPrimary)
        } else {
            // Anche senza accento personalizzato usa un azzurro morbido leggibile in stile Echo Expressive
            ContextCompat.getColor(this, R.color.pez_custom_blue_primary)
        }
        return tv(title, 14f, accentCol, true).apply {
            setPadding(dp(24), 0, dp(24), dp(14))
        }
    }

    // Riga impostazione cliccabile stile Echo Expressive (titolo grande + sottotitolo + eventuale nota)
    private fun expressiveClickRow(
        title: String,
        subtitle: String,
        note: String? = null,
        onClick: () -> Unit
    ): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(14), dp(24), dp(14))
            background = selectableBounded()
            ring(16)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            addView(tv(title, 19f, c(MR.attr.colorOnSurface), false))
            addView(tv(subtitle, 14f, c(MR.attr.colorOnSurfaceVariant)).apply {
                setPadding(0, dp(3), 0, 0)
            })
            if (note != null) {
                addView(tv(note, 14f, c(MR.attr.colorOnSurfaceVariant)).apply {
                    setPadding(0, dp(12), 0, 0)
                })
            }
        }
        return box
    }

    // Riga con interruttore Material 3 stile Echo Expressive
    private fun expressiveSwitchRow(
        title: String,
        subtitle: String,
        checked: Boolean,
        onChange: (Boolean) -> Unit
    ): View {
        val sw = MaterialSwitch(this).apply {
            isChecked = checked
            isClickable = false
            isFocusable = false
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(tv(title, 19f, c(MR.attr.colorOnSurface), false))
            addView(tv(subtitle, 14f, c(MR.attr.colorOnSurfaceVariant)).apply {
                setPadding(0, dp(3), 0, 0)
            })
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(16), dp(24), dp(16))
            background = selectableBounded()
            ring(16)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                sw.toggle()
                onChange(sw.isChecked)
            }
            addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginEnd = dp(16) })
            addView(sw, LinearLayout.LayoutParams(WRAP, WRAP))
        }
    }

    // Selettore circolare colori tema (+, spunta predefinito, e cerchi colore scorrevoli)
    private fun expressiveColorPickerRow(): View {
        val onC = c(MR.attr.colorOnSurface)
        val outlineC = c(MR.attr.colorOutline)
        val isCustom = customAccentOn()
        val curKey = customAccentKey()

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(12))
        }

        // Cerchio "+" per scegliere rapidamente da elenco colori
        val plusBtn = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(c(MR.attr.colorSurfaceContainerHigh))
                setStroke(dp(1), c(MR.attr.colorOutlineVariant))
            }
            foreground = selectable()
            isClickable = true
            isFocusable = true
            ring(26)
            contentDescription = "Scegli colore tema"
            setOnClickListener { accentPickerDialog() }
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_add)
                imageTintList = ColorStateList.valueOf(onC)
            }, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
        }
        row.addView(plusBtn, LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginEnd = dp(12) })

        // Cerchio "predefinito di sistema" (mostra la spunta quando Colore Tema Personalizzato è spento)
        val defaultCircle = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
                setStroke(dp(if (!isCustom) 2 else 1), if (!isCustom) onC else outlineC)
            }
            foreground = selectable()
            isClickable = true
            isFocusable = true
            ring(26)
            contentDescription = "Tema predefinito"
            setOnClickListener {
                if (customAccentOn()) {
                    prefs.edit().putBoolean("custom_accent", false).apply()
                    ui.post { applyThemeInPlace() }
                }
            }
            if (!isCustom) {
                addView(ImageView(context).apply {
                    setImageResource(R.drawable.ic_check)
                    imageTintList = ColorStateList.valueOf(onC)
                }, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
            }
        }
        row.addView(defaultCircle, LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginEnd = dp(12) })

        // Cerchi dei colori personalizzati
        accentSwatches.forEachIndexed { idx, (key, label, swatchColor) ->
            val selected = isCustom && curKey == key
            val swatch = FrameLayout(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(swatchColor)
                    if (selected) setStroke(dp(3), onC)
                }
                foreground = selectable()
                isClickable = true
                isFocusable = true
                ring(26)
                contentDescription = label
                setOnClickListener {
                    prefs.edit()
                        .putBoolean("custom_accent", true)
                        .putString("accent_key", key)
                        .apply()
                    ui.post { applyThemeInPlace() }
                }
                if (selected) {
                    addView(ImageView(context).apply {
                        setImageResource(R.drawable.ic_check)
                        imageTintList = ColorStateList.valueOf(Color.rgb(20, 24, 32))
                    }, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
                }
            }
            row.addView(swatch, LinearLayout.LayoutParams(dp(52), dp(52)).apply {
                if (idx < accentSwatches.lastIndex) marginEnd = dp(12)
            })
        }

        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }

    private fun accentPickerDialog() {
        val labels = accentSwatches.map { it.second }.toTypedArray()
        val cur = if (customAccentOn()) accentSwatches.indexOfFirst { it.first == customAccentKey() }.coerceAtLeast(0) else -1
        MaterialAlertDialogBuilder(this)
            .setTitle("Colore Tema Personalizzato")
            .setSingleChoiceItems(labels, cur) { d, which ->
                d.dismiss()
                val picked = accentSwatches[which].first
                prefs.edit()
                    .putBoolean("custom_accent", true)
                    .putString("accent_key", picked)
                    .apply()
                ui.post { applyThemeInPlace() }
            }
            .setNeutralButton("Predefinito") { _, _ ->
                prefs.edit().putBoolean("custom_accent", false).apply()
                ui.post { applyThemeInPlace() }
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    // 1) Schermata "Aspetto e stile" (modellata esattamente sugli screenshot Echo Expressive)
    private fun refreshAppearanceSettings() {
        val i = themeKeys.indexOf(prefs.getString("theme", "system")).coerceAtLeast(0)
        adminList.addView(expressiveCard {
            addView(expressiveSectionHeader("Colori"))
            addView(expressiveClickRow(
                title = "Tema",
                subtitle = "Valore : ${themeLabels[i]}"
            ) { themeDialog() })

            addView(expressiveSwitchRow(
                title = "Colore Tema Personalizzato",
                subtitle = "Usa un colore del tema personalizzato anziché il tema di sistema.",
                checked = customAccentOn()
            ) { on -> setColorPref("custom_accent", on) })

            addView(expressiveColorPickerRow())

            addView(expressiveSwitchRow(
                title = "AMOLED",
                subtitle = "Usa un nero profondo",
                checked = pitchBlackOn()
            ) { on -> setColorPref("pitch_black", on) })

            addView(expressiveSwitchRow(
                title = "Barra di navigazione sfumata",
                subtitle = "La barra di navigazione diventa gradualmente trasparente",
                checked = fadedNavBarOn()
            ) { on ->
                prefs.edit().putBoolean("faded_nav_bar", on).apply()
                updateAdminNavFade()
                syncSystemBarsChrome()
            })

            addView(expressiveSwitchRow(
                title = "Sfumatura dello sfondo",
                subtitle = "Mostra la sfumatura in alto nella schermata principale",
                checked = bgGradientOn()
            ) { on -> setColorPref("bg_gradient", on) })
        })
    }

    // 0) Schermata "Lettore"
    private fun refreshPlayerSettings() {
        val b = bufferKeys.indexOf(liveBufferKey()).coerceAtLeast(1)
        adminList.addView(expressiveCard {
            addView(expressiveSectionHeader("Riproduzione"))
            addView(expressiveClickRow(
                title = "Buffer dirette",
                subtitle = "Valore : ${bufferLabels[b]}"
            ) { bufferDialog() })

            addView(expressiveSwitchRow(
                title = "Statistiche flusso",
                subtitle = "Mostra buffer, velocità ed eventuali errori del server sul video",
                checked = streamStatsOn()
            ) { on ->
                prefs.edit().putBoolean("stream_stats", on).apply()
                refreshStatsOverlay()
            })
        })
    }

    // 2) Schermata "Altro" (Sorgenti automatiche + Sezioni della home)
    private fun refreshOtherSettings() {
        adminList.addView(expressiveCard {
            addView(expressiveSectionHeader("Sorgenti automatiche"))
            addView(expressiveSwitchRow(
                title = "Playlist italiane Vegeta TV",
                subtitle = "Sincronizza automaticamente le playlist italiane di Vegeta TV",
                checked = vegetaAutoOn()
            ) { on ->
                prefs.edit().putBoolean("vegeta_auto", on).apply()
                sortKey = emptyList()
                warmEvents.clear()
                lastWarmNet = 0L
                prefetchLive()
            })
            addView(expressiveSwitchRow(
                title = "Canali automatici MandraKodi",
                subtitle = "Collega da solo i canali agli eventi live",
                checked = mandraAutoOn()
            ) { on ->
                prefs.edit().putBoolean("mandra_auto", on).apply()
                sortKey = emptyList()
                warmEvents.clear()
                lastWarmNet = 0L
                prefetchLive()
            })
        })
        refreshSections()
    }

    // 4) Schermata "Informazioni"
    private fun refreshAboutSettings() {
        val pkg = try { packageManager.getPackageInfo(packageName, 0) } catch (_: Exception) { null }
        val verName = pkg?.versionName ?: "1.0"
        val buildCode = pkg?.longVersionCode ?: 0L
        adminList.addView(expressiveCard {
            addView(expressiveSectionHeader("Applicazione"))
            addView(expressiveClickRow(
                title = "PEZ8",
                subtitle = "Versione $verName · build $buildCode",
                note = "Personal Events Zone 8 · Lettore IPTV nativo per Android e Android TV."
            ) {
                toast("PEZ8 build $buildCode")
            })
            addView(expressiveClickRow(
                title = "Controlla aggiornamenti",
                subtitle = "Verifica se è disponibile una nuova versione su GitHub"
            ) {
                toast("Controllo aggiornamenti…")
                Updater.check(this@MainActivity, manual = true)
            })
            addView(expressiveClickRow(
                title = "Guida rapida",
                subtitle = "Scopri come usare sezioni, playlist ed eventi live"
            ) {
                showGuideDialog()
            })
        })
    }

    private fun setColorPref(key: String, on: Boolean) {
        prefs.edit().putBoolean(key, on).apply()
        // il cambio si applica subito, senza ricreare l'activity (il player non si ferma)
        ui.post { applyThemeInPlace() }
    }

    // Contenitore arrotondato (24dp) che raggruppa le righe, con 2dp di spazio tra l'una e l'altra
    private fun roundedGroup(rows: List<View>): View {
        val group = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(c(MR.attr.colorSurface))
            }
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                topMargin = dp(8)
                bottomMargin = dp(8)
            }
        }
        rows.forEachIndexed { n, r ->
            group.addView(r, LinearLayout.LayoutParams(MATCH, WRAP).apply { if (n > 0) topMargin = dp(2) })
        }
        return group
    }

    // Riga dentro il contenitore arrotondato: icona tonale + titolo + descrizione + elemento finale (es. interruttore)
    private fun groupRow(icon: Int, title: String, desc: String?, trailing: View?, onClick: () -> Unit): LinearLayout {
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(tv(title, 16f, c(MR.attr.colorOnSurface), true))
            if (desc != null) addView(tv(desc, 13f, c(MR.attr.colorOnSurfaceVariant)))
        }
        val badge = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(c(MR.attr.colorPrimaryContainer))
            }
            addView(ImageView(context).apply {
                setImageResource(icon)
                imageTintList = ColorStateList.valueOf(c(MR.attr.colorOnPrimaryContainer))
            }, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        }
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf((c(MR.attr.colorOnSurface) and 0x00FFFFFF) or 0x1F000000),
                ColorDrawable(c(MR.attr.colorSurfaceContainerHigh)),
                null
            )
            ring(4)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            addView(badge, LinearLayout.LayoutParams(dp(40), dp(40)).apply { rightMargin = dp(16) })
            addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
            if (trailing != null) addView(trailing, LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(12) })
        }
    }

    // Riga con interruttore (come IconToggleItem): si può toccare tutta la riga
    private fun toggleRow(icon: Int, title: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit): View {
        val sw = MaterialSwitch(this).apply {
            isChecked = checked
            isClickable = false
            isFocusable = false
        }
        return groupRow(icon, title, desc, sw) {
            sw.toggle()
            onChange(sw.isChecked)
        }
    }

    // Riga di impostazione senza riquadro: icona + titolo + valore attuale
    private fun settingRow(icon: Int, title: String, value: String, onClick: () -> Unit): View {
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(tv(title, 16f, c(MR.attr.colorOnSurface), true))
            addView(tv(value, 13f, c(MR.attr.colorOnSurfaceVariant)))
        }
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(14), dp(4), dp(14))
            background = selectableBounded()
            ring(12)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            addView(ImageView(context).apply {
                setImageResource(icon)
                imageTintList = ColorStateList.valueOf(c(androidx.appcompat.R.attr.colorPrimary))
            }, LinearLayout.LayoutParams(dp(28), dp(28)).apply { rightMargin = dp(16) })
            addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
        }
    }

    // Menu con le tre modalità: scegliendone una si applica e si chiude
    private fun themeDialog() {
        val cur = themeKeys.indexOf(prefs.getString("theme", "system")).coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle("Tema")
            .setSingleChoiceItems(themeLabels, cur) { d, which ->
                d.dismiss()
                setTheme(themeKeys[which])
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    private fun bufferDialog() {
        val cur = bufferKeys.indexOf(liveBufferKey()).coerceAtLeast(1)
        MaterialAlertDialogBuilder(this)
            .setTitle("Buffer dirette")
            .setSingleChoiceItems(bufferLabels, cur) { d, which ->
                d.dismiss()
                setLiveBuffer(bufferKeys[which])
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    private fun setLiveBuffer(key: String) {
        if (key == liveBufferKey()) return
        prefs.edit().putString("live_buffer", key).apply()
        refreshAdmin()
        // Ricrea subito il player col nuovo profilo di buffer senza dover riavviare l'app
        cancelStreamRecovery()
        stopActivePlayer()
        if (::playerView.isInitialized) playerView.player = null
        player.release()
        attachMainPlayer()
        val label = bufferLabels[bufferKeys.indexOf(key).coerceAtLeast(0)].substringBefore(" (")
        toast("Buffer dirette: $label")
    }

    // Risposta immediata: salvo, aggiorno subito la riga e applico il tema al frame successivo,
    // così il menu si chiude senza scatti.
    private fun setTheme(key: String) {
        if (key == prefs.getString("theme", "system")) return
        prefs.edit().putString("theme", key).apply()
        refreshAdmin()
        ui.post {
            AppCompatDelegate.setDefaultNightMode(themeMode())
            // di solito AppCompat chiama già onConfigurationChanged; se non l'ha fatto lo applico io
            if (nightNow() != nightApplied) applyThemeInPlace()
            // sicurezza: se il sistema non ha applicato la modalità attesa, ricreo l'activity
            val expected = when (themeMode()) {
                AppCompatDelegate.MODE_NIGHT_YES -> Configuration.UI_MODE_NIGHT_YES
                AppCompatDelegate.MODE_NIGHT_NO -> Configuration.UI_MODE_NIGHT_NO
                else -> android.content.res.Resources.getSystem().configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            }
            if (nightNow() != expected) recreate()
        }
    }

    // Pulsante con bordo e icona + (stesso stile per "Nuova sezione" e "Aggiungi playlist")
    private fun addButton(label: String, onClick: () -> Unit) = outlinedBtn(label, onClick).apply {
        icon = ContextCompat.getDrawable(context, R.drawable.ic_add)
        iconTint = ColorStateList.valueOf(c(androidx.appcompat.R.attr.colorPrimary))
        iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
    }

    // --- Playlist (nella scheda Admin) ---

    private var vegetaAdminRefreshing = false
    private var vegetaAdminAutoTried = false

    private fun triggerVegetaAdminRefresh(force: Boolean) {
        if (vegetaAdminRefreshing) return
        vegetaAdminRefreshing = true
        vegetaAdminAutoTried = true
        if (adminTab == 3 && adminEditing == null && currentView === adminView) refreshAdmin()
        bg {
            try {
                VegetaPlaylists.refresh(cacheDir, force = force)
            } finally {
                uiSafe {
                    vegetaAdminRefreshing = false
                    sortKey = emptyList()
                    warmEvents.clear()
                    lastWarmNet = 0L
                    if (adminTab == 3 && adminEditing == null && currentView === adminView) refreshAdmin()
                }
            }
        }
    }

    private val userPlaylistConnInfo = ConcurrentHashMap<String, Pair<Int, Int>>()

    private fun probeUserPlaylistConnsIfNeeded(urls: List<String>) {
        val missing = urls.filter {
            !userPlaylistConnInfo.containsKey(it) &&
                (it.contains("get.php", ignoreCase = true) || it.contains("player_api.php", ignoreCase = true))
        }
        if (missing.isEmpty()) return
        for (u in missing) userPlaylistConnInfo[u] = -2 to -2 // in corso
        bg {
            var changed = false
            for (u in missing) {
                val info = VegetaPlaylists.inspectPlaylistConnections(u, 2_800)
                userPlaylistConnInfo[u] = info
                if (info.second >= 0) changed = true
            }
            if (changed) {
                uiSafe {
                    if (adminTab == 3 && adminEditing == null && currentView === adminView) refreshAdmin()
                }
            }
        }
    }

    private fun formatConnBadge(active: Int, max: Int): String = when {
        max == 0 && active >= 0 -> " · 🟢 $active/∞ conn."
        max == 0 -> " · 🟢 ∞ conn."
        max > 0 && active >= 0 -> {
            val free = (max - active).coerceAtLeast(0)
            val dot = when {
                free == 0 -> "🔴"
                max == 1 -> "🟡"
                free >= 10 -> "🟢"
                else -> "🟡"
            }
            if (free == 0) " · $dot $active/$max conn. (PIENO)"
            else " · $dot $active/$max conn. ($free libere)"
        }
        max > 0 -> " · max $max conn."
        else -> ""
    }

    private fun refreshPlaylists() {
        val customCard = expressiveCard {
            addView(expressiveSectionHeader("Le tue playlist M3U"))
            addView(
                tv("Gli indirizzi M3U da cui l'app legge i canali.", 13f, c(MR.attr.colorOnSurfaceVariant))
                    .apply { setPadding(dp(4), 0, dp(4), dp(12)) }
            )
            addView(addButton("Aggiungi playlist") { addPlaylistDialog() }, LinearLayout.LayoutParams(WRAP, WRAP))
            val l = loadPlaylistEntries()
            probeUserPlaylistConnsIfNeeded(l.map { it.url })
            if (l.isEmpty()) addView(
                tv("Nessuna playlist.", 14f, c(MR.attr.colorOnSurfaceVariant)).apply { setPadding(dp(4), dp(12), 0, 0) }
            )
            l.forEachIndexed { i, entry ->
                val connPair = userPlaylistConnInfo[entry.url]
                val badge = if (connPair != null && connPair.second >= 0) formatConnBadge(connPair.first, connPair.second) else ""
                addView(itemCard(
                    entry.name + badge,
                    entry.url,
                    false,
                    onClick = { editPlaylistDialog(i, entry) },
                    onEdit = { editPlaylistDialog(i, entry) }
                ) {
                    confirmDelete(entry.name) {
                        val x = loadPlaylistEntries()
                        if (i in x.indices) {
                            val removed = x.removeAt(i)
                            cache.remove(removed.url)
                            fetchedAt.remove(removed.url)
                            userPlaylistConnInfo.remove(removed.url)
                        }
                        savePlaylistEntries(x)
                        refreshAdmin()
                    }
                })
            }
        }
        adminList.addView(customCard)
        linkRows(customCard)

        // Tutti i server sincronizzati automaticamente da Vegeta TV (solo canali italiani estratti)
        val vegetaCard = expressiveCard {
            addView(expressiveSectionHeader("Server Vegeta TV (solo canali italiani)"))
            if (!vegetaAutoOn()) {
                addView(
                    tv(
                        "Disattivate: puoi riattivarle in Impostazioni › Altro.",
                        13f, c(MR.attr.colorOnSurfaceVariant)
                    ).apply { setPadding(dp(4), 0, dp(4), dp(4)) }
                )
            } else {
                val vegetaServers = VegetaPlaylists.cachedServers(cacheDir)
                val statusText = if (vegetaAdminRefreshing) "Scansione di tutti i server Vegeta TV in corso…" else VegetaPlaylists.diag
                addView(
                    tv(statusText, 13f, c(MR.attr.colorOnSurfaceVariant)).apply { setPadding(dp(4), 0, dp(4), dp(10)) }
                )
                addView(
                    outlinedBtn(if (vegetaAdminRefreshing) "Aggiornamento…" else "Aggiorna playlist Vegeta TV") {
                        triggerVegetaAdminRefresh(force = true)
                    }.apply { isEnabled = !vegetaAdminRefreshing },
                    LinearLayout.LayoutParams(WRAP, WRAP)
                )
                if (vegetaServers.isEmpty()) {
                    if (!vegetaAdminRefreshing && !vegetaAdminAutoTried && !VegetaPlaylists.isFresh()) {
                        ui.post { triggerVegetaAdminRefresh(force = false) }
                    }
                    addView(
                        tv(
                            "Nessuna playlist ancora in cache: tocca Aggiorna per scaricarle.",
                            13f, c(MR.attr.colorOnSurfaceVariant)
                        ).apply { setPadding(dp(4), dp(10), dp(4), 0) }
                    )
                } else {
                    vegetaServers.forEach { srv ->
                        val flagLabel = srv.flags.ifBlank { "\uD83C\uDDEE\uD83C\uDDF9" }
                        val countLabel = if (srv.channelCount > 0) " · ${srv.channelCount} canali" else ""
                        val connLabel = formatConnBadge(srv.activeCons, srv.maxCons)
                        val title = "${srv.name} · $flagLabel$countLabel$connLabel"
                        addView(
                            itemCard(title, srv.url, false, {
                                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("Playlist M3U", srv.url))
                                toast("Indirizzo playlist copiato")
                            }, onDelete = null)
                        )
                    }
                }
            }
        }
        adminList.addView(vegetaCard)
        linkRows(vegetaCard)
    }

    // Formati disponibili per le playlist Xtream (solo HLS puro, zero MPEG-TS)
    private val playlistFormats = listOf(
        Triple("M3U Plus · HLS", "m3u_plus", "m3u8"),
        Triple("M3U · HLS", "m3u", "m3u8")
    )

    // Riscrive type= e output= di un indirizzo get.php, lasciando intatto il resto
    private fun withFormat(url: String, type: String, output: String): String {
        fun setParam(u: String, key: String, v: String): String {
            val re = Regex("([?&])$key=[^&]*", RegexOption.IGNORE_CASE)
            return if (re.containsMatchIn(u)) re.replace(u) { it.groupValues[1] + "$key=$v" }
            else u + (if (u.contains('?')) "&" else "?") + "$key=$v"
        }
        return setParam(setParam(url, "type", type), "output", output)
    }

    private fun addPlaylistDialog() {
        val nameTil = field("Nome playlist")
        val urlTil = field("URL playlist M3U")
        val note = tv(
            "Se l'indirizzo è di tipo get.php (Xtream), spunta uno o più formati: viene aggiunta una playlist per ognuno. " +
                "Senza spunte l'indirizzo resta com'è.",
            13f, c(MR.attr.colorOnSurfaceVariant)
        )
        val boxes = playlistFormats.map { f ->
            android.widget.CheckBox(this).apply { text = f.first }
        }
        val dlg = showDialog(
            MaterialAlertDialogBuilder(this)
                .setTitle("Aggiungi playlist")
                .setView(scroll(padBox(nameTil, urlTil, note, *boxes.toTypedArray())))
                .setPositiveButton("Aggiungi", null)
                .setNegativeButton("Annulla", null)
        )
        dlg.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val name = nameTil.editText!!.text.toString().trim()
            val u = urlTil.editText!!.text.toString().trim()
            nameTil.error = null
            urlTil.error = null
            if (name.isEmpty()) {
                nameTil.error = "Inserisci un nome per la playlist"
                return@setOnClickListener
            }
            if (!u.startsWith("http")) {
                urlTil.error = "Inserisci un URL che inizia con http"
                return@setOnClickListener
            }
            val picked = playlistFormats.filterIndexed { i, _ -> boxes[i].isChecked }
            val toAdd = if (picked.isNotEmpty() && u.contains("get.php", ignoreCase = true)) {
                if (picked.size == 1) {
                    listOf(PlaylistEntry(name, withFormat(u, picked[0].second, picked[0].third)))
                } else {
                    picked.map { PlaylistEntry("$name (${it.first})", withFormat(u, it.second, it.third)) }
                }
            } else listOf(PlaylistEntry(name, u))
            val l = loadPlaylistEntries()
            toAdd.forEach { entry ->
                val idx = l.indexOfFirst { it.url == entry.url }
                if (idx >= 0) l[idx] = entry else l.add(entry)
            }
            savePlaylistEntries(l)
            refreshAdmin()
            dlg.dismiss()
        }
    }

    private fun editPlaylistDialog(index: Int, current: PlaylistEntry) {
        val nameTil = field("Nome playlist").apply { editText!!.setText(current.name) }
        val urlTil = field("URL playlist M3U").apply { editText!!.setText(current.url) }
        val dlg = showDialog(
            MaterialAlertDialogBuilder(this)
                .setTitle("Modifica playlist")
                .setView(scroll(padBox(nameTil, urlTil)))
                .setPositiveButton("Salva", null)
                .setNegativeButton("Annulla", null)
        )
        dlg.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val name = nameTil.editText!!.text.toString().trim()
            val u = urlTil.editText!!.text.toString().trim()
            nameTil.error = null
            urlTil.error = null
            if (name.isEmpty()) {
                nameTil.error = "Inserisci un nome per la playlist"
                return@setOnClickListener
            }
            if (!u.startsWith("http")) {
                urlTil.error = "Inserisci un URL che inizia con http"
                return@setOnClickListener
            }
            val l = loadPlaylistEntries()
            if (index in l.indices) {
                if (l[index].url != u) {
                    cache.remove(l[index].url)
                    fetchedAt.remove(l[index].url)
                }
                l[index] = PlaylistEntry(name, u)
                savePlaylistEntries(l)
                refreshAdmin()
            }
            dlg.dismiss()
        }
    }

    // --- Tab Admin: categorie e canali di una sezione ---

    // Nelle sezioni live i "canali" sono eventi: stessa gestione, solo i testi cambiano
    private val adminNoun: String
        get() = if (Sections.load(prefs).firstOrNull { it.id == adminSection }?.isLive == true) "evento" else "canale"

    private val adminLive: Boolean
        get() = Sections.load(prefs).firstOrNull { it.id == adminSection }?.isLive == true

    private var adminAutoLoading = false

    // Admin di una sezione live: carica (una volta) gli eventi delle categorie automatiche (Serie A/B/C o sport
    // del calendario MandraKodi) per mostrarli nell'elenco
    private fun ensureAdminAutoEvents(cats: List<FeaturedCategory>) {
        val autos = cats.filter { LiveFixtures.isAuto(it.name) }
        if (autos.isEmpty() || adminAutoLoading || autos.all { autoEvents.containsKey(it.name) }) return
        adminAutoLoading = true
        val section = adminSection
        var finalShown = false
        loadPlaylistChannels { playlist, _, final ->
            // subito: playlist e partite gia' salvate (nessuna rete); poi la versione aggiornata
            bg {
                val fx = if (final) LiveFixtures.refresh() else LiveFixtures.current()
                val ev = autos.associate { c -> c.name to LiveFixtures.autoEvents(c.name, fx, playlist) }
                runOnUiThread {
                    if (!final && (finalShown || ev.values.all { it.isEmpty() })) return@runOnUiThread
                    if (final) {
                        finalShown = true
                        adminAutoLoading = false
                    }
                    autoEvents = autoEvents + ev
                    if (adminEditing == section) refreshAdmin()
                }
            }
        }
    }

    private fun refreshFeatured() {
        val cats = Featured.load(prefs, adminSection)
        if (adminLive) ensureAdminAutoEvents(cats)
        adminList.addView(
            outlinedBtn("Sezioni") {
                adminEditing = null
                refreshAdmin(keepScroll = false)
            }.apply {
                icon = ContextCompat.getDrawable(context, R.drawable.ic_chevron_left)
                iconSize = dp(32)
                iconTint = ColorStateList.valueOf(c(androidx.appcompat.R.attr.colorPrimary))
                iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            },
            LinearLayout.LayoutParams(WRAP, WRAP)
        )
        adminList.addView(
            tv("Tocca per modificare, tieni premuto per spostare su o giù.", 13f, c(MR.attr.colorOnSurfaceVariant))
                .apply { setPadding(dp(4), dp(8), dp(4), dp(8)) }
        )
        adminList.addView(LinearLayout(this).apply {
            addView(
                outlinedBtn("Importa codice") { importDialog() },
                LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(8) }
            )
            addView(
                outlinedBtn("Esporta tutto") {
                    if (cats.isEmpty()) toast("Niente da esportare") else exportDialog(cats, "Esporta tutto")
                },
                LinearLayout.LayoutParams(0, WRAP, 1f)
            )
        })
        if (adminLive) {
            val missing = listOf("Serie A", "Serie B", "Serie C").filter { n -> cats.none { it.name.equals(n, ignoreCase = true) } }
            if (missing.isNotEmpty()) {
                adminList.addView(
                    outlinedBtn("Aggiungi ${missing.joinToString(" / ")}") {
                        Featured.edit(prefs, adminSection) { l -> missing.forEach { l.add(FeaturedCategory(it, emptyList())) } }
                        refreshAdmin()
                    },
                    LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) }
                )
            }
            adminList.addView(
                tv(
                    "Le categorie \"Serie A\", \"Serie B\" e \"Serie C\" mostrano gli eventi della giornata con i loro orari. Il canale è quello col nome della squadra di casa (FHD, o HD se manca); in Serie C è quello che Sky indica per la partita (Sky Sport 251, 252…), se c'è nella playlist. Puoi modificare o togliere ogni evento: la scelta resta anche quando l'elenco si aggiorna.",
                    13f, c(MR.attr.colorOnSurfaceVariant)
                ).apply { setPadding(dp(4), dp(8), dp(4), 0) }
            )
        }
        if (cats.isEmpty()) {
            adminList.addView(
                tv(
                    "Nessuna categoria. Creane una (es. \"Canali TV\") e poi aggiungi i canali scegliendoli dalla playlist, oppure importa un codice.",
                    14f, c(MR.attr.colorOnSurfaceVariant)
                ).apply { setPadding(dp(4), dp(16), dp(4), 0) }
            )
            return
        }
        val headers = mutableListOf<View>()
        cats.forEachIndexed { i, cat ->
            val h = categoryHeader(i, cat, cats.size)
            headers.add(h)
            adminList.addView(h)
            if (isCollapsed(cat)) return@forEachIndexed
            if (adminLive && LiveFixtures.isAuto(cat.name)) {
                // stessi riquadri degli eventi inseriti a mano; si rigenerano da soli, ma modifica e rimozione si ricordano per evento
                val evs = autoEvents[cat.name] ?: emptyList()
                if (evs.isEmpty()) {
                    adminList.addView(
                        tv("Nessun evento. ${LiveFixtures.autoDiag(cat.name)}", 13f, c(MR.attr.colorOnSurfaceVariant))
                            .apply { setPadding(dp(16), dp(4), 0, 0) }
                    )
                }
                evs.forEach { ch ->
                    // sotto il nome: il canale trovato nella playlist, oppure dove va in onda se non c'è
                    val sub = ch.rawName.takeIf { it != ch.name }
                        ?: if (ch.url.isEmpty() && ch.tv.isNotEmpty()) "Su ${ch.tv}" else null
                    adminList.addView(
                        itemCard(
                            title = ch.name, sub = sub, selected = false,
                            onClick = { editAutoEventDialog(cat.name, ch) },
                            onEdit = { editAutoEventDialog(cat.name, ch) },
                            onDelete = {
                                confirmDelete(ch.name) {
                                    LiveFixtures.autoRemove(cat.name, ch.evKey)
                                    autoEvents = autoEvents + (cat.name to (autoEvents[cat.name] ?: emptyList()).filter { it.evKey != ch.evKey })
                                    refreshAdmin()
                                }
                            }
                        )
                    )
                }
                val removedN = LiveFixtures.autoRemovedCount(cat.name)
                if (removedN > 0) {
                    adminList.addView(
                        outlinedBtn("Ripristina ${if (removedN == 1) "1 evento rimosso" else "$removedN eventi rimossi"}") {
                            LiveFixtures.autoRestore(cat.name)
                            autoEvents = autoEvents - cat.name    // si rigenerano tutti
                            refreshAdmin()
                        },
                        LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(8); leftMargin = dp(16) }
                    )
                }
                return@forEachIndexed
            }
            if (cat.channels.isEmpty()) {
                adminList.addView(
                    tv("Nessun ${adminNoun}: tocca + per aggiungerne.", 13f, c(MR.attr.colorOnSurfaceVariant))
                        .apply { setPadding(dp(16), dp(4), 0, 0) }
                )
            }
            cat.channels.forEachIndexed { j, ch ->
                val card = itemCard(
                    title = ch.name, sub = ch.rawName.takeIf { it != ch.name }, selected = false,
                    onClick = { editChannelDialog(i, j) },
                    onEdit = { editChannelDialog(i, j) },
                    onDelete = {
                        confirmDelete(ch.name) {
                            Featured.edit(prefs, adminSection) { l ->
                                l.getOrNull(i)?.let { cat0 ->
                                    l[i] = cat0.copy(channels = cat0.channels.filterIndexed { k, _ -> k != j })
                                }
                            }
                            refreshAdmin()
                        }
                    }
                )
                card.setOnLongClickListener {
                    showMoveMenu(card, j, cat.channels.size) { d -> moveChannel(i, j, d) }
                    true
                }
                adminList.addView(card)
            }
        }
        // dopo uno spostamento, porta in vista la categoria spostata
        val target = scrollToCat
        scrollToCat = -1
        if (target in headers.indices) {
            val v = headers[target]
            adminScroll.post {
                val baseTop = adminList.top + v.top
                adminScroll.smoothScrollTo(0, (baseTop - dp(8)).coerceAtLeast(0))
            }
        }
    }

    // Sposta un canale/evento su o giù dentro la sua categoria (l'ordine vale anche nella schermata della sezione)
    private fun moveChannel(ci: Int, ji: Int, delta: Int) {
        Featured.edit(prefs, adminSection) { l ->
            val cat = l.getOrNull(ci) ?: return@edit
            val k = ji + delta
            if (ji in cat.channels.indices && k in cat.channels.indices) {
                val chs = cat.channels.toMutableList()
                val x = chs.removeAt(ji)
                chs.add(k, x)
                l[ci] = cat.copy(channels = chs)
            }
        }
        refreshAdmin()
    }

    private fun collapseKey(cat: FeaturedCategory) = "$adminSection/${cat.name}"
    private fun isCollapsed(cat: FeaturedCategory) = collapseKey(cat) in collapsedCats

    private fun categoryHeader(i: Int, cat: FeaturedCategory, total: Int): View {
        val tint = c(MR.attr.colorOnSurfaceVariant)
        val more = iconBtn(R.drawable.ic_more, tint, dp(10), null) {}
        more.setOnClickListener { showCategoryMenu(more, i, cat, total) }
        val collapse = iconBtn(
            if (isCollapsed(cat)) R.drawable.ic_expand_more else R.drawable.ic_expand_less,
            tint, dp(10), null
        ) {
            if (!collapsedCats.remove(collapseKey(cat))) collapsedCats.add(collapseKey(cat))
            refreshAdmin()
        }
        // Serie A / B / C in una sezione live: gli eventi arrivano da soli, quindi niente "+"
        val auto = adminLive && LiveFixtures.isAuto(cat.name)
        val add = iconBtn(R.drawable.ic_add, tint, dp(10), null) { addChannelDialog(i) }
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(20), 0, 0)
            addView(
                tv("${cat.name} · ${if (auto) autoEvents[cat.name]?.size ?: 0 else cat.channels.size}", 16f, c(androidx.appcompat.R.attr.colorPrimary), true),
                LinearLayout.LayoutParams(0, WRAP, 1f)
            )
            addView(collapse, LinearLayout.LayoutParams(dp(44), dp(44)))
            if (!auto) addView(add, LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(more, LinearLayout.LayoutParams(dp(44), dp(44)))
            tag = FocusRow(if (auto) listOf(collapse, more) else listOf(collapse, add, more))
        }
    }

    private fun showCategoryMenu(anchor: View, i: Int, cat: FeaturedCategory, total: Int) {
        val m = PopupMenu(this, anchor)
        if (i > 0) m.menu.add(0, 1, 0, "Sposta su")
        if (i < total - 1) m.menu.add(0, 2, 1, "Sposta giù")
        m.menu.add(0, 3, 2, "Rinomina")
        m.menu.add(0, 4, 3, "Esporta codice")
        m.menu.add(0, 5, 4, "Elimina")
        m.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> moveCategory(i, -1)
                2 -> moveCategory(i, 1)
                3 -> categoryDialog(i)
                4 -> exportDialog(listOf(cat), "Esporta \"${cat.name}\"")
                5 -> confirmDelete("La categoria \"${cat.name}\" e i suoi ${cat.channels.size} canali") {
                    Featured.edit(prefs, adminSection) { l -> if (i < l.size) l.removeAt(i) }
                    refreshAdmin()
                }
            }
            true
        }
        m.show()
    }

    // Sposta la categoria di una posizione (l'ordine vale anche nella schermata della sezione)
    private fun moveCategory(i: Int, delta: Int) {
        val j = i + delta
        Featured.edit(prefs, adminSection) { l ->
            if (i in l.indices && j in l.indices) {
                val x = l.removeAt(i)
                l.add(j, x)
            }
        }
        scrollToCat = j
        refreshAdmin()
    }

    // index == null: nuova categoria; altrimenti rinomina
    private fun categoryDialog(index: Int?) {
        val til = field("Nome categoria (es. Canali TV)")
        if (index != null) Featured.load(prefs, adminSection).getOrNull(index)?.let { til.editText!!.setText(it.name) }
        showDialog(
            MaterialAlertDialogBuilder(this)
                .setTitle(if (index == null) "Nuova categoria" else "Rinomina categoria")
                .setView(scroll(padBox(til)))
                .setPositiveButton(if (index == null) "Crea" else "Salva") { _, _ ->
                    val n = til.editText!!.text.toString().trim()
                    val l = Featured.load(prefs, adminSection)
                    when {
                        n.isEmpty() -> toast("Scrivi un nome")
                        l.withIndex().any { (k, x) -> k != index && x.name.equals(n, ignoreCase = true) } ->
                            toast("Esiste già una categoria con questo nome")
                        else -> {
                            if (index == null) l.add(FeaturedCategory(n, emptyList()))
                            else if (index < l.size) l[index] = l[index].copy(name = n)
                            Featured.save(prefs, l, adminSection)
                        }
                    }
                    refreshAdmin()
                }
                .setNegativeButton("Annulla", null)
        )
    }

    // Ricerca + elenco dei canali della playlist: lo usano sia "Aggiungi" sia "Modifica"
    private class PickerViews(
        val search: TextInputLayout, val status: TextView,
        val recycler: RecyclerView, val adapter: ChannelAdapter
    )

    private fun playlistPicker(onPick: (Channel) -> Unit): PickerViews {
        val search = field("Cerca nella playlist")
        val status = tv("Caricamento canali…", 13f, c(MR.attr.colorOnSurfaceVariant))
            .apply { setPadding(dp(4), dp(8), dp(4), dp(4)) }
        var list = listOf<Channel>()
        var order = listOf<String>()
        var pickGen = 0
        lateinit var pickAdapter: ChannelAdapter
        pickAdapter = ChannelAdapter(this) { ch ->
            pickAdapter.select(ch.url)
            onPick(ch)
        }
        fun runPickFilter() {
            val myGen = ++pickGen
            val snap = list
            val ord = order
            val q = search.editText!!.text.toString().trim()
            if (snap.size <= 300) {
                val filtered = if (q.isEmpty()) snap else snap.filter { it.name.contains(q, ignoreCase = true) }
                val res = rowsAndIndex(filtered, ord)
                pickAdapter.submit(res.first, res.second)
                return
            }
            try {
                filterExec.execute {
                    if (myGen != pickGen) return@execute
                    val filtered = if (q.isEmpty()) snap else {
                        val out = ArrayList<Channel>()
                        for (i in snap.indices) {
                            if ((i and 2047) == 0 && myGen != pickGen) return@execute
                            val ch = snap[i]
                            if (ch.name.contains(q, ignoreCase = true)) out.add(ch)
                        }
                        out
                    }
                    if (myGen != pickGen) return@execute
                    val res = rowsAndIndex(filtered, ord)
                    runOnUiThread {
                        if (myGen == pickGen && !isFinishing && !isDestroyed) pickAdapter.submit(res.first, res.second)
                    }
                }
            } catch (_: Exception) {
            }
        }
        val pickFilterRun = Runnable { runPickFilter() }
        search.editText!!.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                ui.removeCallbacks(pickFilterRun)
                ui.postDelayed(pickFilterRun, if (list.size > 5_000) 260L else 150L)
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        val recycler = RecyclerView(this).apply {
            scrollbar()
            layoutManager = LinearLayoutManager(context)
            setHasFixedSize(true)
            itemAnimator = null
            this.adapter = pickAdapter
        }
        loadPlaylistChannels { all, errors, final ->
            list = all
            status.text = when {
                !final -> "${list.size} canali · aggiornamento…"
                list.isEmpty() && errors == 0 -> "Nessun canale: aggiungi prima una playlist."
                errors > 0 -> "Errore nel caricamento di $errors playlist" + (if (lastPlaylistError.isNotEmpty()) " ($lastPlaylistError)" else "") + " · ${list.size} canali"
                else -> "${list.size} canali · tocca per scegliere"
            }
            bg {
                val cats = HashSet<String>()
                for (ch in all) cats.add(ch.category)
                val sorted = Categorizer.sortCategories(cats)
                uiSafe {
                    if (list === all) {
                        order = sorted
                        runPickFilter()
                    }
                }
            }
        }
        return PickerViews(search, status, recycler, pickAdapter)
    }

    // Modifica di un canale/evento già aggiunto: nome (già scritto, modificabile o cancellabile),
    // categoria e, se vuoi, un altro canale della playlist al posto di quello attuale
    private fun editChannelDialog(ci: Int, ji: Int) {
        val cats = Featured.load(prefs, adminSection)
        val ch = cats.getOrNull(ci)?.channels?.getOrNull(ji) ?: return
        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

        val til = field("Nome $adminNoun")
        til.endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT   // tasto per cancellare tutto (anche col telecomando)
        til.editText!!.apply {
            setText(ch.name)
            setSelectAllOnFocus(true)   // si può scrivere subito per sostituirlo, o cancellarlo con un tasto
        }
        til.placeholderText = ch.name   // se lo lasci vuoto, resta questo nome

        var picked: Channel? = null
        val pk = playlistPicker { p ->
            picked = p
            til.placeholderText = p.name   // se il nome è vuoto, prende il nome del canale scelto
        }
        pk.adapter.select(ch.url)          // il canale attuale risulta già selezionato
        pk.search.hint = "Cambia canale: cerca nella playlist"

        val catLabel = tv("Categoria", 13f, c(MR.attr.colorOnSurfaceVariant)).apply { setPadding(0, dp(16), 0, dp(4)) }
        var pickedCat = ci
        val group = android.widget.RadioGroup(this).apply { orientation = LinearLayout.VERTICAL }
        cats.forEachIndexed { k, cat ->
            group.addView(MaterialRadioButton(this).apply {
                id = View.generateViewId()
                text = cat.name
                isChecked = k == ci
                setOnClickListener { pickedCat = k }
            })
        }

        val listH = (resources.displayMetrics.heightPixels * (if (land) 0.45f else 0.4f)).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(til, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(catLabel)
            addView(group)
            addView(pk.search, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(12) })
            addView(pk.status)
            addView(pk.recycler, LinearLayout.LayoutParams(MATCH, listH))
        }
        val dlg = MaterialAlertDialogBuilder(this)
            .setTitle("Modifica $adminNoun")
            .setView(scroll(box))
            .setPositiveButton("Salva", null)
            .setNegativeButton("Annulla", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val p = picked
                val n = til.editText!!.text.toString().trim().ifEmpty { p?.name ?: ch.name }
                Featured.edit(prefs, adminSection) { l ->
                    val from = l.getOrNull(ci)
                    val dest = l.getOrNull(pickedCat)
                    if (from != null && dest != null && ji < from.channels.size) {
                        val old = from.channels[ji]
                        val logos = ((p?.logos ?: old.logos) + listOfNotNull(Logos.repoUrl(n))).distinct()
                        val upd = old.copy(
                            name = n,
                            rawName = p?.rawName ?: old.rawName,
                            quality = p?.quality ?: old.quality,
                            url = p?.url ?: old.url,
                            category = dest.name,
                            logos = logos,
                            fallbacks = p?.fallbacks ?: old.fallbacks
                        )
                        if (pickedCat == ci) {
                            val chs = from.channels.toMutableList()
                            chs[ji] = upd
                            l[ci] = from.copy(channels = chs)
                        } else {
                            // spostato in un'altra categoria: va in fondo a quella
                            l[ci] = from.copy(channels = from.channels.filterIndexed { k, _ -> k != ji })
                            l[pickedCat] = dest.copy(channels = dest.channels + upd)
                        }
                    }
                }
                dlg.dismiss()
                prefetchLive()   // scarica subito gli stemmi del nuovo evento
                refreshAdmin()
            }
        }
        dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dlg.show()
    }

    // Modifica di un evento automatico (Serie A/B/C o calendario MandraKodi): nome e/o canale. Si ricorda per
    // quell'evento anche dopo gli aggiornamenti; "Ripristina" (se già modificato) lo riporta com'è generato da solo
    private fun editAutoEventDialog(catName: String, ch: Channel) {
        if (!LiveFixtures.isAuto(catName)) return
        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

        val til = field("Nome $adminNoun")
        til.endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
        til.editText!!.apply {
            setText(ch.name)
            setSelectAllOnFocus(true)
        }
        til.placeholderText = ch.name   // se lo lasci vuoto, resta questo nome

        var picked: Channel? = null
        val pk = playlistPicker { p -> picked = p }
        pk.adapter.select(ch.url)          // il canale attuale risulta già selezionato
        pk.search.hint = "Cambia canale: cerca nella playlist"

        val listH = (resources.displayMetrics.heightPixels * (if (land) 0.45f else 0.4f)).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(til, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(pk.search, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(12) })
            addView(pk.status)
            addView(pk.recycler, LinearLayout.LayoutParams(MATCH, listH))
        }
        val edited = LiveFixtures.autoHasOverride(catName, ch.evKey)
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle("Modifica $adminNoun")
            .setView(scroll(box))
            .setPositiveButton("Salva", null)
            .setNegativeButton("Annulla", null)
        if (edited) builder.setNeutralButton("Ripristina", null)
        val dlg = builder.create()
        dlg.setOnShowListener {
            dlg.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val p = picked
                val n = til.editText!!.text.toString().trim().ifEmpty { ch.name }
                LiveFixtures.autoEdit(catName, ch.evKey, if (n != ch.name) n else null, p)
                val upd = ch.copy(
                    name = n,
                    rawName = p?.rawName ?: ch.rawName,
                    quality = p?.quality ?: ch.quality,
                    url = p?.url ?: ch.url,
                    logos = p?.logos ?: ch.logos,
                    fallbacks = if (p != null) {
                        (p.fallbacks + listOf(ch.url) + ch.fallbacks).filter { it.isNotEmpty() && it != p.url }.distinct()
                    } else ch.fallbacks
                )
                autoEvents = autoEvents + (catName to (autoEvents[catName] ?: emptyList()).map { if (it.evKey == ch.evKey) upd else it })
                dlg.dismiss()
                prefetchLive()
                refreshAdmin()
            }
            if (edited) {
                dlg.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener {
                    LiveFixtures.autoReset(catName, ch.evKey)
                    autoEvents = autoEvents - catName    // si rigenera com'è generato da solo
                    dlg.dismiss()
                    refreshAdmin()
                }
            }
        }
        dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dlg.show()
    }

    // Nome (facoltativo) + scelta del canale dalla playlist
    private fun addChannelDialog(ci: Int) {
        if (Featured.load(prefs, adminSection).getOrNull(ci) == null) return
        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val nameField = field("Nome $adminNoun")   // scelto un canale, il suo nome compare in grigio (segnaposto)
        var picked: Channel? = null
        val pk = playlistPicker { ch ->
            picked = ch
            nameField.placeholderText = ch.name
        }
        // In orizzontale nome e ricerca stanno affiancati, così resta spazio per la lista
        val fieldsRow = LinearLayout(this).apply {
            orientation = if (land) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            if (land) {
                addView(nameField, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(12) })
                addView(pk.search, LinearLayout.LayoutParams(0, WRAP, 1f))
            } else {
                addView(nameField, LinearLayout.LayoutParams(MATCH, WRAP))
                addView(pk.search, LinearLayout.LayoutParams(MATCH, WRAP))
            }
        }
        val listH = (resources.displayMetrics.heightPixels * (if (land) 0.45f else 0.4f)).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(fieldsRow, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(pk.status)
            addView(pk.recycler, LinearLayout.LayoutParams(MATCH, listH))
        }
        val dlg = MaterialAlertDialogBuilder(this)
            .setTitle("Aggiungi $adminNoun")
            .setView(scroll(box))
            .setPositiveButton("Aggiungi", null)
            .setNegativeButton("Annulla", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val p = picked
                if (p == null) {
                    toast("Scegli un canale dalla playlist")
                } else {
                    val nm = nameField.editText!!.text.toString().trim().ifEmpty { p.name }
                    Featured.edit(prefs, adminSection) { l ->
                        val cat = l.getOrNull(ci)
                        if (cat != null) {
                            val logos = (p.logos + listOfNotNull(Logos.repoUrl(nm))).distinct()
                            val ch = Channel(nm, p.rawName, p.quality, cat.name, p.url, logos, fallbacks = p.fallbacks)
                            l[ci] = cat.copy(channels = cat.channels + ch)
                        }
                    }
                    dlg.dismiss()
                    prefetchLive()   // scarica subito gli stemmi del nuovo evento
                    refreshAdmin()
                }
            }
        }
        dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dlg.show()
    }

    // --- Esporta / importa con un codice ---

    private fun exportDialog(cats: List<FeaturedCategory>, title: String) {
        val code = Featured.exportCode(cats)
        val n = cats.sumOf { it.channels.size }
        val til = field("Codice")
        til.editText!!.apply {
            setSingleLine(false)
            maxLines = 6
            setText(code)
        }
        val info = tv(
            "${cats.size} categorie · $n canali. Copia il codice e incollalo in \"Importa codice\" su un altro dispositivo. Contiene gli indirizzi dei canali: condividilo solo con chi vuoi.",
            13f, c(MR.attr.colorOnSurfaceVariant)
        ).apply { setPadding(0, 0, 0, dp(8)) }
        showDialog(
            MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setView(scroll(padBox(info, til)))
                .setPositiveButton("Copia") { _, _ ->
                    val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Codice IPTV", code))
                    toast("Codice copiato")
                }
                .setNeutralButton("Condividi") { _, _ ->
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, code)
                    }
                    startActivity(Intent.createChooser(send, "Condividi codice"))
                }
                .setNegativeButton("Chiudi", null)
        )
    }

    private fun importDialog() {
        val til = field("Incolla il codice qui")
        til.editText!!.apply {
            setSingleLine(false)
            maxLines = 6
        }
        // se negli appunti c'è già un codice, lo precompila
        try {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            val clip = cm.primaryClip?.getItemAt(0)?.text?.toString()?.trim()
            if (clip != null && clip.startsWith(Featured.PREFIX)) til.editText!!.setText(clip)
        } catch (_: Exception) {
        }
        val info = tv(
            "\"Aggiungi\" mantiene le categorie attuali (se una esiste già unisce i canali). \"Sostituisci tutto\" cancella quelle attuali.",
            13f, c(MR.attr.colorOnSurfaceVariant)
        ).apply { setPadding(0, 0, 0, dp(8)) }

        fun doImport(replace: Boolean) {
            val imported = Featured.importCode(til.editText!!.text.toString())
            if (imported == null || imported.isEmpty()) {
                toast("Codice non valido")
                return
            }
            Featured.edit(prefs, adminSection) { l ->
                if (replace) {
                    l.clear()
                    l.addAll(imported)
                } else Featured.merge(l, imported)
            }
            refreshAdmin()
            toast("Importate ${imported.size} categorie")
        }

        showDialog(
            MaterialAlertDialogBuilder(this)
                .setTitle("Importa codice")
                .setView(scroll(padBox(info, til)))
                .setPositiveButton("Aggiungi") { _, _ -> doImport(false) }
                .setNeutralButton("Sostituisci tutto") { _, _ ->
                    confirmDelete("Tutte le categorie attuali, sostituite con quelle del codice") { doImport(true) }
                }
                .setNegativeButton("Annulla", null)
        )
    }

    // ---------- Dati salvati ----------

    private fun fallbackPlaylistName(url: String, num: Int): String = try {
        val host = Uri.parse(url).host?.removePrefix("www.")?.trim().orEmpty()
        if (host.isNotEmpty()) host else "Playlist $num"
    } catch (_: Exception) {
        "Playlist $num"
    }

    private fun loadPlaylistEntries(): MutableList<PlaylistEntry> {
        val raw = prefs.getString("playlists", null) ?: return mutableListOf()
        val a = try { JSONArray(raw) } catch (_: Exception) { return mutableListOf() }
        val out = ArrayList<PlaylistEntry>(a.length())
        for (i in 0 until a.length()) {
            val item = a.opt(i) ?: continue
            when (item) {
                is JSONObject -> {
                    val u = item.optString("url").trim()
                    if (u.isEmpty()) continue
                    val n = item.optString("name").trim().ifBlank { fallbackPlaylistName(u, out.size + 1) }
                    out.add(PlaylistEntry(n, u))
                }
                is String -> {
                    val u = item.trim()
                    if (u.isEmpty()) continue
                    out.add(PlaylistEntry(fallbackPlaylistName(u, out.size + 1), u))
                }
            }
        }
        return out
    }

    private fun savePlaylistEntries(l: List<PlaylistEntry>) {
        val a = JSONArray()
        l.forEach { e ->
            a.put(JSONObject().put("name", e.name).put("url", e.url))
        }
        prefs.edit().putString("playlists", a.toString()).apply()
    }

    private fun loadPlaylists(): MutableList<String> =
        loadPlaylistEntries().mapTo(mutableListOf()) { it.url }

    // ---------- Playlist M3U (cache in memoria + su disco) ----------

    private fun cacheFile(url: String) =
        java.io.File(cacheDir, "pl_" + Integer.toHexString(url.hashCode()) + ".m3u")

    private fun playlistRank(url: String) = 1

    // Dalla memoria o dal disco (nessuna rete). Da chiamare fuori dal thread UI.
    private fun cachedPlaylist(url: String): List<Channel>? {
        cache[url]?.let { return it }
        return try {
            val f = cacheFile(url)
            if (f.exists()) f.bufferedReader().use { M3U.parse(it, playlistRank(url)) }.also {
                cache[url] = it
                val lm = f.lastModified()
                if (lm > 0L && !fetchedAt.containsKey(url)) fetchedAt[url] = lm
            } else null
        } catch (e: Exception) {
            null
        }
    }

    // Scarica e salva. Da chiamare fuori dal thread UI.
    // Ultimo motivo di errore del download (mostrato nella barra di stato)
    @Volatile private var lastPlaylistError = ""

    // Scarica un indirizzo direttamente su file temporaneo e fa il parsing riga per riga (basso uso RAM su liste enormi)
    private fun fetchPlaylistOnce(url: String, ua: String, rank: Int, dest: java.io.File): List<Channel>? {
        val tmp = java.io.File(dest.parentFile, dest.name + ".tmp")
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20000
                readTimeout = 60000   // le playlist m3u_plus sono grandi: il server può essere lento
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", ua)
                setRequestProperty("Accept", "*/*")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                lastPlaylistError = when (code) {
                    401, 403 -> "accesso negato ($code): controlla utente/password o se l'abbonamento è attivo"
                    404 -> "indirizzo non trovato (404)"
                    884, 429, 509 -> "server occupato o connessione già in uso ($code)"
                    else -> "risposta del server: $code"
                }
                null
            } else {
                conn.inputStream.use { inp ->
                    tmp.outputStream().use { out ->
                        inp.copyTo(out, 16 * 1024)
                    }
                }
                val list = tmp.bufferedReader().use { M3U.parse(it, rank) }
                if (list.isEmpty()) {
                    tmp.delete()
                    lastPlaylistError = "il server ha risposto ma senza canali (credenziali errate, scadute o linea già in uso)"
                    null
                } else {
                    if (!tmp.renameTo(dest)) {
                        try { tmp.copyTo(dest, overwrite = true) } catch (_: Exception) {}
                        tmp.delete()
                    }
                    list
                }
            }
        } catch (e: java.net.UnknownHostException) {
            tmp.delete()
            lastPlaylistError = "server non raggiungibile (indirizzo sconosciuto)"
            null
        } catch (e: java.net.SocketTimeoutException) {
            tmp.delete()
            lastPlaylistError = "il server non risponde (timeout)"
            null
        } catch (e: Exception) {
            tmp.delete()
            lastPlaylistError = e.javaClass.simpleName + (e.message?.let { ": $it" } ?: "")
            null
        } finally {
            conn?.disconnect()
        }
    }

    // Per i link Xtream (get.php) privilegia sempre l'output HLS (.m3u8).
    // Per qualsiasi altro link (M3U diretto, .m3u8, ecc.) usa solo l'indirizzo così com'è.
    private fun playlistCandidates(url: String): List<String> {
        if (!url.contains("get.php", ignoreCase = true)) return listOf(url)
        val out = linkedSetOf<String>()
        for ((t, o) in listOf(
            "m3u_plus" to "m3u8", "m3u_plus" to "hls",
            "m3u" to "m3u8", "m3u" to "hls",
            "m3u_plus" to "mpegts", "m3u" to "mpegts"
        )) out.add(withFormat(url, t, o))
        out.add(url)
        return out.toList()
    }

    private fun downloadPlaylist(url: String): List<Channel>? {
        val rank = playlistRank(url)
        val dest = cacheFile(url)
        val uas = listOf("VLC/3.0.20 LibVLC/3.0.20", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36")
        var denied = false
        for ((i, cand) in playlistCandidates(url).withIndex()) {
            // se il primo tentativo è "accesso negato" riprova con l'altro User-Agent, altrimenti uno solo per variante
            val list = fetchPlaylistOnce(cand, uas[0], rank, dest)
                ?: if (i == 0 && lastPlaylistError.contains("negato")) fetchPlaylistOnce(cand, uas[1], rank, dest) else null
            if (list != null) {
                lastPlaylistError = ""
                cache[url] = list
                fetchedAt[url] = System.currentTimeMillis()
                return list
            }
            if (lastPlaylistError.contains("negato")) denied = true
            // credenziali rifiutate o server irraggiungibile: inutile provare altri formati
            if (denied || lastPlaylistError.contains("non raggiungibile") || lastPlaylistError.contains("timeout")) break
        }
        return null
    }

    private fun mandraAutoOn() = prefs.getBoolean("mandra_auto", true)

    private fun vegetaAutoOn() = prefs.getBoolean("vegeta_auto", true)

    private var resumeAfterStop = false

    override fun onStart() {
        super.onStart()
        syncSystemBarsChrome()
        if (resumeAfterStop && currentUrl.isNotEmpty()) {
            resumeAfterStop = false
            triedHls = currentUrl.contains(".m3u8", ignoreCase = true)
            start(currentUrl, triedHls)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) syncSystemBarsChrome()
    }

    override fun onStop() {
        super.onStop()
        // In Picture-in-Picture Android mantiene l'activity in stato PAUSED (non STARTED), ma su diverse ROM
        // (Samsung One UI, Xiaomi, transizioni tastiera/split) può invocare onStop transitori mentre la finestra
        // PiP è ancora attiva: non fermare né riavviare mai il player finché il PiP è aperto (evita salti di 5s!).
        if (inPip || isInPictureInPictureMode) return
        val playing = currentUrl.isNotEmpty() && isActivePlayWanted()
        cancelStreamRecovery()
        resumeAfterStop = playing && !isFinishing
        stopActivePlayer()
    }

    override fun onDestroy() {
        if (::screenTransition.isInitialized) screenTransition.cancelAll()
        ui.removeCallbacksAndMessages(null)
        playerCookies.clear()
        player.release()
        super.onDestroy()
    }
}
