package it.pez8

import androidx.media3.common.Player

internal object PipEntryPolicy {
    fun allowsEntry(
        fromButton: Boolean,
        playerVisible: Boolean,
        hasStream: Boolean,
        playbackState: Int,
        isPlaying: Boolean,
        playWhenReady: Boolean,
        hasPlayedCurrentStream: Boolean
    ): Boolean {
        if (!playerVisible || !hasStream) return false
        if (fromButton) return playbackState == Player.STATE_READY || playbackState == Player.STATE_BUFFERING
        // Un breve buffering non deve interrompere lo spostamento in PiP di una diretta già avviata.
        return playWhenReady && (
            (playbackState == Player.STATE_READY && isPlaying) ||
                (playbackState == Player.STATE_BUFFERING && hasPlayedCurrentStream)
        )
    }
}
