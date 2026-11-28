package it.mio.iptv

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout

/**
 * Motore VLC (LibVLC) integrato per dirette IPTV (.ts / .m3u8):
 * - demuxer e codec FFmpeg nativi (gestisce bene flussi broadcast 1080i/50fps, AC3/EAC3/MP2, HEVC)
 * - riconnessione HTTP integrata (:http-reconnect=true) senza interrompere la superficie video
 * - buffer di rete stabile da 2.5s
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
    @Volatile var wantsPlay = false
        private set
    @Volatile var isBuffering = false
        private set
    @Volatile var isPlayingNow = false
        private set
    @Volatile var isEndedOrError = true
        private set
    private var lastVideoTrack = -1

    private fun ensureInit(): MediaPlayer? {
        mediaPlayer?.let { return it }
        return try {
            val args = arrayListOf(
                "--no-video-title-show",
                "--http-reconnect",
                "--network-caching=2500",
                "--live-caching=2500",
                "--file-caching=2000",
                "--drop-late-frames",
                "--skip-frames",
                "--avcodec-fast"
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

    private fun markPlaying() {
        reachedFirstPlay = true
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
        attachIfNeeded(mp)
        val myGen = ++gen
        wantsPlay = true
        reachedFirstPlay = false
        isPlayingNow = false
        isBuffering = true
        isEndedOrError = false
        lastVideoTrack = -1
        callbacks.onBufferingChanged(true)

        mp.setEventListener { ev ->
            val type = ev.type
            val buf = ev.buffering
            val vout = ev.voutCount
            ui.post {
                if (myGen != gen) return@post
                when (type) {
                    MediaPlayer.Event.Opening -> {
                        if (!isBuffering) {
                            isBuffering = true
                            callbacks.onBufferingChanged(true)
                        }
                    }
                    MediaPlayer.Event.Buffering -> {
                        if (buf >= 99.5f) {
                            if (wantsPlay) markPlaying()
                        } else if (reachedFirstPlay && !isBuffering) {
                            // Notifica un nuovo buffering solo dopo l'avvio reale (evita falsi scatti iniziali)
                            isBuffering = true
                            callbacks.onBufferingChanged(true)
                        }
                    }
                    MediaPlayer.Event.Vout -> {
                        if (vout > 0 && wantsPlay) markPlaying()
                    }
                    MediaPlayer.Event.TimeChanged -> {
                        if (wantsPlay && (!reachedFirstPlay || isBuffering)) markPlaying()
                    }
                    MediaPlayer.Event.Playing -> {
                        // In LibVLC Event.Playing arriva spesso prima del riempimento buffer iniziale:
                        // aggiorna subito se siamo già usciti dal buffering iniziale (es. ripresa da pausa)
                        if (reachedFirstPlay && wantsPlay) markPlaying()
                    }
                    MediaPlayer.Event.Paused -> {
                        isBuffering = false
                        isPlayingNow = false
                        callbacks.onBufferingChanged(false)
                        callbacks.onPlayingChanged(false)
                    }
                    MediaPlayer.Event.Stopped -> {
                        isBuffering = false
                        isPlayingNow = false
                        isEndedOrError = true
                        callbacks.onBufferingChanged(false)
                        callbacks.onPlayingChanged(false)
                    }
                    MediaPlayer.Event.EndReached -> {
                        isBuffering = false
                        isPlayingNow = false
                        isEndedOrError = true
                        callbacks.onBufferingChanged(false)
                        callbacks.onPlayingChanged(false)
                        if (wantsPlay) callbacks.onEndReached()
                    }
                    MediaPlayer.Event.EncounteredError -> {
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
            media.addOption(":network-caching=2500")
            media.addOption(":live-caching=2500")
            media.addOption(":http-reconnect=true")
            if (userAgent.isNotBlank()) media.addOption(":http-user-agent=$userAgent")
            if (!referer.isNullOrBlank()) media.addOption(":http-referrer=$referer")
            mp.media = media
            media.release()
            mp.play()
            true
        } catch (_: Throwable) {
            wantsPlay = false
            isBuffering = false
            false
        }
    }

    fun pause() {
        wantsPlay = false
        try {
            val mp = mediaPlayer ?: return
            if (mp.isPlaying) mp.pause()
        } catch (_: Throwable) {
        }
    }

    fun resume() {
        wantsPlay = true
        try {
            val mp = mediaPlayer ?: return
            mp.play()
        } catch (_: Throwable) {
        }
    }

    fun stop() {
        gen++
        wantsPlay = false
        reachedFirstPlay = false
        isBuffering = false
        isPlayingNow = false
        isEndedOrError = true
        try {
            mediaPlayer?.setEventListener(null)
            mediaPlayer?.stop()
        } catch (_: Throwable) {
        }
    }

    fun isSeekable(): Boolean = try {
        mediaPlayer?.isSeekable == true && (mediaPlayer?.length ?: 0L) > 0L
    } catch (_: Throwable) {
        false
    }

    fun seekBy(deltaMs: Long) {
        try {
            val mp = mediaPlayer ?: return
            if (!mp.isSeekable || mp.length <= 0L) return
            val target = (mp.time + deltaMs).coerceAtLeast(0L)
            mp.time = target
        } catch (_: Throwable) {
        }
    }

    fun setVideoDisabled(off: Boolean) {
        try {
            val mp = mediaPlayer ?: return
            if (off) {
                val cur = mp.videoTrack
                if (cur >= 0) lastVideoTrack = cur
                mp.videoTrack = -1
            } else {
                if (lastVideoTrack >= 0) {
                    mp.videoTrack = lastVideoTrack
                } else {
                    val tracks = mp.videoTracks
                    val first = tracks?.firstOrNull { it.id >= 0 }
                    if (first != null) mp.videoTrack = first.id
                }
            }
        } catch (_: Throwable) {
        }
    }

    fun release() {
        stop()
        try {
            if (attached) {
                mediaPlayer?.detachViews()
                attached = false
            }
        } catch (_: Throwable) {
        }
        try { mediaPlayer?.release() } catch (_: Throwable) {}
        try { libVlc?.release() } catch (_: Throwable) {}
        mediaPlayer = null
        libVlc = null
    }
}
