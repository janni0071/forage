package forage.android

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * The embedded page's video (the private vault's site) as a Media3 player, so it can be Android's
 * media session for background play: what the page reports ([state]: where it is, how long, paused)
 * is what the notification and lock screen show, and their play, pause and seek go to the page.
 */
@OptIn(UnstableApi::class)
class EmbeddedPlayer(
    looper: Looper,
    private val metadata: MediaMetadata,
    private val playPause: () -> Unit,
    private val seekTo: (seconds: Double) -> Unit,
) : SimpleBasePlayer(looper) {
    /** As the page last said; each change updates the controls. */
    var state: EmbedState = EmbedState()
        set(value) {
            if (field == value) return
            field = value
            invalidateState()
        }

    override fun getState(): State {
        val now = state
        val item = MediaItemData.Builder("embedded")
            .setMediaMetadata(metadata)
            .setDurationUs(if (now.duration > 0) (now.duration * 1_000_000).toLong() else C.TIME_UNSET)
            .setIsSeekable(now.duration > 0)
            .build()
        val playing = !now.paused
        return State.Builder()
            .setAvailableCommands(
                Player.Commands.Builder().addAll(
                    COMMAND_PLAY_PAUSE, COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, COMMAND_GET_CURRENT_MEDIA_ITEM,
                    COMMAND_GET_METADATA, COMMAND_GET_TIMELINE,
                ).build()
            )
            .setPlaylist(listOf(item))
            .setPlayWhenReady(playing, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(STATE_READY)
            // Moves on by itself while playing, between the page's reports.
            .setContentPositionMs(PositionSupplier.getExtrapolating((now.seconds * 1000).toLong(), if (playing) 1f else 0f))
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (playWhenReady == state.paused) playPause()
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        seekTo(positionMs / 1000.0)
        return Futures.immediateVoidFuture()
    }
}
