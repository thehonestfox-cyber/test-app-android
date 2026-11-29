package it.mio.iptv

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout

/**
 * Motore VLC (LibVLC) integrato per dirette IPTV (.ts / .m3u8):
 * - demuxer e codec FFmpeg nativi (gestisce bene flussi broadcast 1080i/50fps, AC3/EAC3/MP2, HEVC)
 * - buffer live solido (4,5 s) + riconnessione HTTP integrata (:http-reconnect=true)
 * - stop pulito prima di ogni cambio media + detach/re-attach del SurfaceView
 * - filtro anti-falsi-buffering + rilevazione freeze silente se il video resta congelato
 */
class VlcEngine(
    private val context: Context,
    private val videoLayout: VLCVideoLayout,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onBufferingChanged(buffering: Boolean)
        fun onPlayingChanged(playing: Boolean)
        fun onEndReached()
        fun onError()
    }

    private val ui = Handler(Looper.getMainLooper())
    private var libVlc: LibVLC? = null
    private var mediaPlayer: MediaPlayer? = null
    private var attached = false
    private var gen = 0
    private var reachedFirstPlay = false
    private var lastTimeMs = -1L
    private var lastProgressAt = 0L
    private var stallConfirmRun: Runnable? = null
    private var freezeCheckRun: Runnable? = null

    @Volatile var wantsPlay = false
        private set
    @Volatile var isBuffering = false
        private set
    @Volatile var isPlayingNow = false
        private set
    @Volatile var isEndedOrError = true
        private set

    private fun ensureInit(): MediaPlayer? {
        mediaPlayer?.let { return it }
        return try {
            val args = arrayListOf(
                "--no-video-title-show",
                "--network-caching=4500",
                "--live-caching=4500",
                "--drop-late-frames"
            )
            val vlc = LibVLC(context.applicationContext, args)
            val mp = MediaPlayer(vlc)
            mp.videoScale = MediaPlayer.ScaleType.SURFACE_BEST_FIT
            libVlc = vlc
            mediaPlayer = mp
            attachIfNeeded(mp)
            mp
        } catch (_: Throwable) {
            null
        }
    }

    private fun attachIfNeeded(mp: MediaPlayer) {
        if (attached) return
        try {
            // subtitles = false, textureView = false (usa SurfaceView hardware per la massima fluidità)
            mp.attachViews(videoLayout, null, false, false)
            attached = true
        } catch (_: Throwable) {
        }
    }

    private fun cancelStallConfirm() {
        stallConfirmRun?.let { ui.removeCallbacks(it) }
        stallConfirmRun = null
    }

    private fun stopFreezeWatch() {
        freezeCheckRun?.let { ui.removeCallbacks(it) }
        freezeCheckRun = null
    }

    private fun startFreezeWatch(myGen: Int) {
        stopFreezeWatch()
        val r = object : Runnable {
            override fun run() {
                if (myGen != gen || !wantsPlay || isEndedOrError) {
                    freezeCheckRun = null
                    return
                }
                if (reachedFirstPlay && isPlayingNow && !isBuffering && lastProgressAt > 0L) {
                    val stalledFor = SystemClock.elapsedRealtime() - lastProgressAt
                    if (stalledFor >= 8_000L) {
                        // Video congelato senza evento Buffering da LibVLC: attiva subito il recovery
                        isBuffering = true
                        callbacks.onBufferingChanged(true)
                    }
                }
                ui.postDelayed(this, 2_500L)
            }
        }
        freezeCheckRun = r
        ui.postDelayed(r, 5_000L)
    }

    private fun markPlaying() {
        cancelStallConfirm()
        reachedFirstPlay = true
        lastProgressAt = SystemClock.elapsedRealtime()
        if (isBuffering) {
            isBuffering = false
            callbacks.onBufferingChanged(false)
        }
        if (!isPlayingNow) {
            isPlayingNow = true
            callbacks.onPlayingChanged(true)
        }
    }

    fun play(url: String, userAgent: String, referer: String?): Boolean {
        val mp = ensureInit() ?: return false
        cancelStallConfirm()
        stopFreezeWatch()
        val myGen = ++gen

        // Ferma SEMPRE il flusso precedente prima di caricare il nuovo media (evita stalli Vout / scatti di 2s)
        try {
            mp.setEventListener(null)
            mp.stop()
        } catch (_: Throwable) {
        }
        attachIfNeeded(mp)

        wantsPlay = true
        reachedFirstPlay = false
        lastTimeMs = -1L
        lastProgressAt = 0L
        isPlayingNow = false
        isBuffering = true
        isEndedOrError = false
        callbacks.onBufferingChanged(true)
        startFreezeWatch(myGen)

        mp.setEventListener { ev ->
            val type = ev.type
            val buf = ev.buffering
            val vout = ev.voutCount
            val timeChanged = ev.timeChanged
            ui.post {
                if (myGen != gen) return@post
                when (type) {
                    MediaPlayer.Event.Opening -> {
                        if (!reachedFirstPlay && !isBuffering) {
                            isBuffering = true
                            callbacks.onBufferingChanged(true)
                        }
                    }
                    MediaPlayer.Event.Buffering -> {
                        if (buf >= 99.5f) {
                            if (wantsPlay) markPlaying()
                        } else if (reachedFirstPlay && !isBuffering && stallConfirmRun == null) {
                            // LibVLC invia brevi eventi Buffering durante il normale cambio segmento HLS/TS:
                            // conferma il blocco solo se il video resta davvero fermo per almeno 1,5 s.
                            val r = Runnable {
                                stallConfirmRun = null
                                if (myGen != gen || !wantsPlay || isBuffering) return@Runnable
                                isBuffering = true
                                callbacks.onBufferingChanged(true)
                            }
                            stallConfirmRun = r
                            ui.postDelayed(r, 1_500L)
                        }
                    }
                    MediaPlayer.Event.Vout -> {
                        if (vout > 0 && wantsPlay) markPlaying()
                    }
                    MediaPlayer.Event.TimeChanged -> {
                        if (wantsPlay && timeChanged != lastTimeMs) {
                            lastTimeMs = timeChanged
                            lastProgressAt = SystemClock.elapsedRealtime()
                            cancelStallConfirm()
                            if (!reachedFirstPlay || isBuffering || !isPlayingNow) markPlaying()
                        }
                    }
                    MediaPlayer.Event.Playing -> {
                        if (reachedFirstPlay && wantsPlay) markPlaying()
                    }
                    MediaPlayer.Event.Paused -> {
                        cancelStallConfirm()
                        stopFreezeWatch()
                        isBuffering = false
                        isPlayingNow = false
                        callbacks.onBufferingChanged(false)
                        callbacks.onPlayingChanged(false)
                    }
                    MediaPlayer.Event.Stopped -> {
                        cancelStallConfirm()
                        stopFreezeWatch()
                        isBuffering = false
                        isPlayingNow = false
                        isEndedOrError = true
                        callbacks.onBufferingChanged(false)
                        callbacks.onPlayingChanged(false)
                    }
                    MediaPlayer.Event.EndReached -> {
                        cancelStallConfirm()
                        stopFreezeWatch()
                        isBuffering = false
                        isPlayingNow = false
                        isEndedOrError = true
                        callbacks.onBufferingChanged(false)
                        callbacks.onPlayingChanged(false)
                        if (wantsPlay) callbacks.onEndReached()
                    }
                    MediaPlayer.Event.EncounteredError -> {
                        cancelStallConfirm()
                        stopFreezeWatch()
                        isBuffering = false
                        isPlayingNow = false
                        isEndedOrError = true
                        callbacks.onBufferingChanged(false)
                        callbacks.onPlayingChanged(false)
                        if (wantsPlay) callbacks.onError()
                    }
                }
            }
        }

        return try {
            val vlc = libVlc ?: return false
            val media = Media(vlc, Uri.parse(url))
            media.setHWDecoderEnabled(true, false)
            // Buffer da 4,5 s per assorbire sbalzi dei segmenti HLS/TS live ad alto bitrate
            media.addOption(":network-caching=4500")
            media.addOption(":live-caching=4500")
            media.addOption(":http-reconnect=true")
            media.addOption(":http-continuous=true")
            if (userAgent.isNotBlank()) media.addOption(":http-user-agent=$userAgent")
            if (!referer.isNullOrBlank()) media.addOption(":http-referrer=$referer")
            mp.media = media
            media.release()
            mp.play()
            true
        } catch (_: Throwable) {
            wantsPlay = false
            isBuffering = false
            stopFreezeWatch()
            false
        }
    }

    fun pause() {
        cancelStallConfirm()
        stopFreezeWatch()
        wantsPlay = false
        try {
            val mp = mediaPlayer ?: return
            if (mp.isPlaying) mp.pause()
        } catch (_: Throwable) {
        }
    }

    fun resume() {
        wantsPlay = true
        lastProgressAt = SystemClock.elapsedRealtime()
        startFreezeWatch(gen)
        try {
            val mp = mediaPlayer ?: return
            mp.play()
        } catch (_: Throwable) {
        }
    }

    fun stop() {
        gen++
        cancelStallConfirm()
        stopFreezeWatch()
        wantsPlay = false
        reachedFirstPlay = false
        lastTimeMs = -1L
        lastProgressAt = 0L
        isBuffering = false
        isPlayingNow = false
        isEndedOrError = true
        try {
            mediaPlayer?.setEventListener(null)
            mediaPlayer?.stop()
        } catch (_: Throwable) {
        }
    }

    /** Ferma e scollega il SurfaceView prima di nascondere vlcLayout (evita blocco video al rientro su VLC). */
    fun detach() {
        stop()
        try {
            if (attached) {
                mediaPlayer?.detachViews()
                attached = false
            }
        } catch (_: Throwable) {
        }
    }

    fun isSeekable(): Boolean = try {
        mediaPlayer?.isSeekable == true && (mediaPlayer?.length ?: 0L) > 0L
    } catch (_: Throwable) {
        false
    }

    fun release() {
        detach()
        try { mediaPlayer?.release() } catch (_: Throwable) {}
        try { libVlc?.release() } catch (_: Throwable) {}
        mediaPlayer = null
        libVlc = null
    }
}
