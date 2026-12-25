package dev.anomalyy.voyahaudiocenter

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.provider.Settings

/**
 * Wraps access to active device MediaSessions. Android requires an enabled
 * NotificationListenerService to call MediaSessionManager.getActiveSessions().
 */
object MediaState {

    fun listenerEnabled(context: Context): Boolean {
        val flat = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners"
        ) ?: return false
        val expected = ComponentName(context, NotifListener::class.java).flattenToString()
        return flat.split(":").any { it == expected }
    }

    fun listenerSettingsIntent(context: Context): Intent {
        val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(
                Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                ComponentName(context, NotifListener::class.java).flattenToString()
            )
        val intent = if (detail.resolveActivity(context.packageManager) != null) detail
        else Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** All active sessions, unfiltered. Empty if permission is missing. */
    fun rawSessions(context: Context): List<MediaController> {
        if (!listenerEnabled(context)) return emptyList()
        val msm = context.getSystemService(Context.MEDIA_SESSION_SERVICE)
            as? MediaSessionManager ?: return emptyList()
        return try {
            msm.getActiveSessions(ComponentName(context, NotifListener::class.java))
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    /**
     * Filtered media sessions eligible for the UI and widgets.
     * Playing sessions first, deduplicated per package.
     */
    fun mediaSessions(context: Context, visibility: Map<String, Boolean>): List<MediaController> {
        val media = rawSessions(context).filter { c ->
            SessionFilter.isMedia(
                SessionInfo(
                    pkg = c.packageName,
                    usage = c.playbackInfo?.audioAttributes?.usage,
                    hasTitle = c.metadata.hasTitle()
                ),
                visibility
            )
        }
        val sorted = media.sortedByDescending { c ->
            when (c.playbackState?.state) {
                PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING -> 3
                PlaybackState.STATE_PAUSED -> 2
                PlaybackState.STATE_CONNECTING -> 1
                else -> 0
            }
        }
        val seen = mutableSetOf<String>()
        return sorted.filter { seen.add(it.packageName) }
    }

    fun isPlaying(context: Context, pkg: String): Boolean =
        rawSessions(context).any {
            it.packageName == pkg && it.playbackState?.state == PlaybackState.STATE_PLAYING
        }

    fun MediaMetadata?.hasTitle(): Boolean =
        !(this?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: this?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)).isNullOrBlank()
}
