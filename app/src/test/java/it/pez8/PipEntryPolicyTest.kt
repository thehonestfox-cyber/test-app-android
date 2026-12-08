package it.pez8

import androidx.media3.common.Player
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PipEntryPolicyTest {
    private fun allowed(
        fromButton: Boolean = false,
        visible: Boolean = true,
        hasStream: Boolean = true,
        state: Int = Player.STATE_READY,
        playing: Boolean = state == Player.STATE_READY,
        wantsPlay: Boolean = true,
        previouslyPlayed: Boolean = false
    ) = PipEntryPolicy.allowsEntry(fromButton, visible, hasStream, state, playing, wantsPlay, previouslyPlayed)

    @Test fun navigationPagesAndEmptyPlayerCannotEnter() {
        for (button in listOf(false, true)) {
            assertFalse(allowed(fromButton = button, visible = false))
            assertFalse(allowed(fromButton = button, hasStream = false))
            assertFalse(allowed(fromButton = button, state = Player.STATE_IDLE))
            assertFalse(allowed(fromButton = button, state = Player.STATE_ENDED))
        }
    }

    @Test fun leavingTheAppRequiresActivePlayback() {
        assertTrue(allowed())
        assertFalse(allowed(playing = false, wantsPlay = false))
        assertFalse(allowed(playing = false)) // Soppresso dal sistema o senza riproduzione effettiva.
        assertFalse(allowed(state = Player.STATE_BUFFERING)) // Prima di aver avviato la diretta.
        assertTrue(allowed(state = Player.STATE_BUFFERING, previouslyPlayed = true))
        assertFalse(allowed(state = Player.STATE_BUFFERING, previouslyPlayed = true, wantsPlay = false))
    }

    @Test fun buttonCanMoveAPausedPlayerOrLoadingStream() {
        assertTrue(allowed(fromButton = true, playing = false, wantsPlay = false))
        assertTrue(allowed(fromButton = true, state = Player.STATE_BUFFERING))
    }
}
