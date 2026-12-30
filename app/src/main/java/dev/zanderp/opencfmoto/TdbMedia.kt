// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-27).
// Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.view.KeyEvent
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * Android only lets an app read "what is playing" if the rider allowed it as a notification listener. The song
 * title only needs that permission, not the link: we leave at once, so that Android neither sends us any
 * notification nor keeps the app alive for it.
 *
 * One exception: while our dashboard is on the bike, we stay to read the guidance of Google Maps ([TdbNav]).
 * It is the only notification we look at. Conversations are refused in the manifest: from Android 12 on, the
 * system does not even hand them to us.
 */
class TdbMediaAccess : NotificationListenerService() {
    override fun onListenerConnected() {
        if (!TdbNav.wants(this)) {
            leave()
            return
        }
        TdbNav.connected(this)
        // Guidance started before we came: Maps may stay a minute without touching it.
        try { activeNotifications?.forEach { TdbNav.onPosted(this, it) } } catch (_: Exception) {}
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) = TdbNav.onPosted(this, sbn)

    override fun onNotificationRemoved(sbn: StatusBarNotification?) = TdbNav.onRemoved(sbn)

    override fun onListenerDisconnected() = TdbNav.disconnected(this)

    fun leave() {
        try { requestUnbind() } catch (_: Exception) {}
    }
}

/** What the phone is playing (Spotify, YouTube Music, a podcast app…) and the basic controls. */
object TdbMedia {
    private const val STEPS = 10
    private const val COVER_PX = 320f

    @Volatile private var declared: Boolean? = null

    /**
     * False when this build has no notification listener in its manifest (see src/debug): then there is nothing the
     * rider could allow, and the page says so instead of sending them to an Android setting without us in it.
     */
    fun possible(context: Context): Boolean = declared ?: try {
        context.packageManager.getServiceInfo(ComponentName(context, TdbMediaAccess::class.java), 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }.also { declared = it }

    fun allowed(context: Context): Boolean {
        val list = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: return false
        val me = ComponentName(context, TdbMediaAccess::class.java)
        return list.split(":").any { ComponentName.unflattenFromString(it) == me }
    }

    /**
     * The playing session first, else the most recent one. Null without the permission. Our own session
     * is left out: with a bike connected [MediaButtonBridge] pretends to be a player ("Android Auto
     * control", always playing) to receive the handlebar buttons, and would hide the rider's music.
     */
    private fun controller(context: Context): MediaController? {
        if (!allowed(context)) return null
        return try {
            val manager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            val all = manager.getActiveSessions(ComponentName(context, TdbMediaAccess::class.java))
                .filter { it.packageName != context.packageName }
            all.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: all.firstOrNull()
        } catch (_: SecurityException) {
            null // the permission was just removed
        }
    }

    /** `{"ok":permission,"no":true when this build cannot ask for it,"t":title,"a":artist,"app":name,"art":cover id,"on":playing,"vol":0..10}` */
    fun json(context: Context): String {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val (volume, max) = MediaButtonBridge.volumeLevels(context)
        val out = JSONObject()
            .put("ok", allowed(context))
            .put("no", !possible(context))
            .put("vol", Math.round(volume * STEPS / max.coerceAtLeast(1).toFloat()))
        val c = controller(context)
        if (c == null) return out.put("on", audio.isMusicActive).toString()
        val meta = c.metadata
        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
        val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
        return out
            .put("t", title.orEmpty().take(80))
            .put("a", artist.orEmpty().take(80))
            .put("app", appName(context, c.packageName))
            .put("art", coverId(title.orEmpty() + "|" + artist.orEmpty() + "|" + c.packageName, meta))
            .put("on", c.playbackState?.state == PlaybackState.STATE_PLAYING)
            .toString()
    }

    /** Cover of the current track, small, in memory only. Both pages ask for it by its id (see [TdbTiles]). */
    @Volatile private var cover: Pair<String, ByteArray>? = null
    private var coverKey = ""

    fun cover(id: String): ByteArray? = cover?.takeIf { it.first == id }?.second

    /** Worked out once per track: a player may send the title first and the picture a second later. */
    private fun coverId(track: String, meta: MediaMetadata?): String = try {
        val picture = meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        val key = track + "|" + (picture?.width ?: 0) + "x" + (picture?.height ?: 0)
        if (key != coverKey) {
            coverKey = key
            cover = picture?.let { small(it) }?.let { Integer.toHexString(it.contentHashCode()) to it }
        }
        cover?.first.orEmpty()
    } catch (_: Exception) {
        ""
    }

    private fun small(picture: Bitmap): ByteArray {
        val k = minOf(1f, COVER_PX / maxOf(picture.width, picture.height, 1).toFloat())
        val scaled = Bitmap.createScaledBitmap(
            picture, maxOf(1, (picture.width * k).toInt()), maxOf(1, (picture.height * k).toInt()), true,
        )
        return ByteArrayOutputStream().also { scaled.compress(Bitmap.CompressFormat.JPEG, 84, it) }.toByteArray()
    }

    private fun appName(context: Context, pkg: String): String = try {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) {
        "" // hidden by Android's package visibility rules: the page then shows the artist alone
    }

    /**
     * "play" (toggle), "next" or "prev". Speaks to the player itself when we may: a media key would come
     * back to our own session while the handlebar buttons are captured. Without the permission, a media
     * key is all there is, like the buttons of a headset.
     */
    fun key(context: Context, what: String) {
        controller(context)?.let { player ->
            val controls = player.transportControls
            when (what) {
                "next" -> controls.skipToNext()
                "prev" -> controls.skipToPrevious()
                else -> if (player.playbackState?.state == PlaybackState.STATE_PLAYING) controls.pause() else controls.play()
            }
            return
        }
        val code = when (what) {
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        }
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    /** Goes through [MediaButtonBridge]: it reads volume changes as handlebar presses while it is listening. */
    fun volume(context: Context, step: Int) {
        val max = MediaButtonBridge.volumeLevels(context).second
        MediaButtonBridge.setVolume(context, Math.round(step.coerceIn(0, STEPS) * max / STEPS.toFloat()))
    }
}
