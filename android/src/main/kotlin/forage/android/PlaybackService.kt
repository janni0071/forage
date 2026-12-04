package forage.android

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture

/**
 * Background play: the player that's playing a stream in Forage, as Android's media session, so it
 * carries on with Forage out of sight or the screen off, with its controls in the notification and
 * on the lock screen (Media3 shows them and keeps the service in the foreground while it plays).
 *
 * The player itself stays the video surface's ([AndroidVideoSurface]); the service only presents
 * it, taking up each new one ([show]) and letting go when there's none. Never for the private
 * vault: its player isn't shown here, and pauses as Forage goes out of sight.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        current?.let(::use)
    }

    /** Presents [player], or (null) nothing: the session goes, and with it the controls. */
    private fun use(player: Player?) {
        val existing = session
        when {
            player == null -> {
                existing?.release()
                session = null
                stopSelf()
            }
            existing == null -> session = MediaSession.Builder(this, player)
                // Tapping the controls brings Forage back, to the video's page.
                .setSessionActivity(
                    PendingIntent.getActivity(
                        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    )
                )
                .build()
            existing.player !== player -> existing.player = player
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** Forage swiped away from the recent apps: the sound stops with it unless it's playing. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        session?.release()
        session = null
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        private var current: Player? = null
        private var instance: PlaybackService? = null
        private var controller: ListenableFuture<MediaController>? = null

        /**
         * Shows [player] as what Forage plays, starting the service (by connecting to it, as
         * Media3 wants) the first time; null when it stops, which lets the service go.
         */
        fun show(context: Context, player: Player?) {
            current = player
            instance?.use(player)
            if (player != null && controller == null) {
                val app = context.applicationContext
                controller = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
            }
            if (player == null) {
                controller?.let(MediaController::releaseFuture)
                controller = null
            }
        }
    }
}
