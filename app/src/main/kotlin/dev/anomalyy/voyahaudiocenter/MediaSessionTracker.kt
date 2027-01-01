package dev.anomalyy.voyahaudiocenter

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking

data class CustomActionSnapshot(
    val action: String,
    val name: String,
    val iconRes: Int?,
    val iconDrawable: Drawable?,
    val sourcePkg: String,
)

data class StreamSnapshot(
    val pkg: String,
    val appName: String,
    val appIcon: Drawable?,
    val title: String,
    val artist: String,
    val album: String,
    val cover: Bitmap?,
    val playbackState: Int,
    val positionMs: Long,
    val durationMs: Long,
    val playbackSpeed: Float,
    val lastUpdateTimeMs: Long,
    val actions: Long,
    val customActions: List<CustomActionSnapshot>,
    val isLive: Boolean,
    val isPlaying: Boolean,
    val isAudioFallback: Boolean = false,
) {
    val canSeek: Boolean
        get() = isLive && durationMs > 0L && (actions and PlaybackState.ACTION_SEEK_TO) != 0L
}

data class ProxySnapshot(
    val hasListenerAccess: Boolean = false,
    val streams: List<StreamSnapshot> = emptyList(),
    val active: StreamSnapshot? = null,
    val selectedPkg: String? = null,
    val updatedAtMs: Long = 0L,
)

object MediaSessionTracker {

    private var appContext: Context? = null
    private var sessionsListener: MediaSessionManager.OnActiveSessionsChangedListener? = null
    private var playbackCallback: AudioManager.AudioPlaybackCallback? = null
    private val controllerCallbacks = mutableMapOf<MediaSession.Token, Pair<MediaController, MediaController.Callback>>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pushUpdate = Runnable { reallyPushUpdate() }

    private val _stateFlow = MutableStateFlow(ProxySnapshot())
    val stateFlow: StateFlow<ProxySnapshot> = _stateFlow.asStateFlow()

    @Volatile
    var selectedPkg: String? = null
        private set

    @Volatile
    var selectedAtMs: Long = 0L
        private set

    private val iconCache = mutableMapOf<String, Drawable?>()
    private val labelCache = mutableMapOf<String, String>()

    fun start(ctx: Context) {
        val app = ctx.applicationContext
        if (appContext != null) {
            refresh(app)
            return
        }

        val msm = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return
        val component = ComponentName(app, NotifListener::class.java)

        val listener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            rebind(controllers ?: emptyList())
            scheduleUpdate()
        }

        val initialControllers = try {
            msm.addOnActiveSessionsChangedListener(listener, component, mainHandler)
            msm.getActiveSessions(component)
        } catch (_: SecurityException) {
            try { msm.removeOnActiveSessionsChangedListener(listener) } catch (_: Exception) {}
            _stateFlow.value = ProxySnapshot(hasListenerAccess = false, updatedAtMs = SystemClock.elapsedRealtime())
            return
        }

        val am = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val pbCb = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
                scheduleUpdate()
            }
        }
        try {
            am?.registerAudioPlaybackCallback(pbCb, mainHandler)
            playbackCallback = pbCb
        } catch (_: Exception) {}

        appContext = app
        sessionsListener = listener
        rebind(initialControllers)
        scheduleUpdate()
    }

    fun stop() {
        val app = appContext ?: return
        val msm = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
        sessionsListener?.let { msm?.removeOnActiveSessionsChangedListener(it) }
        sessionsListener = null

        val am = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        playbackCallback?.let {
            try { am?.unregisterAudioPlaybackCallback(it) } catch (_: Exception) {}
        }
        playbackCallback = null

        controllerCallbacks.values.forEach { (controller, cb) -> safeUnregister(controller, cb) }
        controllerCallbacks.clear()

        mainHandler.removeCallbacks(pushUpdate)
        appContext = null
    }

    fun refresh(ctx: Context) {
        val app = ctx.applicationContext
        if (appContext == null && MediaState.listenerEnabled(app)) {
            start(app)
            return
        }
        if (appContext != null) {
            val msm = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
            val component = ComponentName(app, NotifListener::class.java)
            try {
                rebind(msm?.getActiveSessions(component).orEmpty())
            } catch (_: SecurityException) {}
        }
        reallyPushUpdate(app)
    }

    fun selectSource(ctx: Context, pkg: String) {
        selectedPkg = pkg
        selectedAtMs = System.currentTimeMillis()
        refresh(ctx)
        MediaWidgetProvider.requestUpdate(ctx)
    }

    internal fun setSnapshotForTesting(snapshot: ProxySnapshot) {
        _stateFlow.value = snapshot
    }

    fun playPause(ctx: Context, targetPkg: String? = null) {
        val pkg = targetPkg ?: _stateFlow.value.active?.pkg ?: return
        val controller = findLiveController(ctx, pkg)
        if (controller != null) {
            val state = controller.playbackState?.state
            val isPlaying = state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING
            if (isPlaying) {
                try { controller.transportControls.pause() } catch (_: Exception) {}
            } else {
                try { controller.transportControls.play() } catch (_: Exception) {}
            }
            if (!NotifListener.fireTransport(pkg, NotifListener.Transport.PLAY_PAUSE, isPlaying)) {
                // fallback handled by controller call above
            }
            scheduleUpdate()
            return
        }
        // Fallback: remembered or audio-only stream
        val active = _stateFlow.value.active
        if (active?.isAudioFallback == true) {
            dispatchMediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            scheduleUpdate()
            return
        }
        // Nur wenn der User es erlaubt, öffnet Play die beendete App; sonst startet
        // der Wiederstart-Versuch die Wiedergabe im Hintergrund (siehe [Resumer]).
        val openOnFail = runBlocking { SettingsRepo(ctx).readGlobalConfig().openAppOnResumeFail }
        Resumer.resume(ctx, pkg) { outcome ->
            if (outcome == Resumer.Outcome.OPEN_APP && openOnFail) {
                openSourceApp(ctx, pkg)
            }
            scheduleUpdate()
        }
    }

    fun next(ctx: Context, targetPkg: String? = null) {
        val pkg = targetPkg ?: _stateFlow.value.active?.pkg ?: return
        val controller = findLiveController(ctx, pkg)
        if (controller != null) {
            try { controller.transportControls.skipToNext() } catch (_: Exception) {}
            scheduleUpdate()
        } else if (_stateFlow.value.active?.isAudioFallback == true) {
            dispatchMediaKey(ctx, KeyEvent.KEYCODE_MEDIA_NEXT)
            scheduleUpdate()
        }
    }

    fun previous(ctx: Context, targetPkg: String? = null) {
        val pkg = targetPkg ?: _stateFlow.value.active?.pkg ?: return
        val controller = findLiveController(ctx, pkg)
        if (controller != null) {
            try { controller.transportControls.skipToPrevious() } catch (_: Exception) {}
            scheduleUpdate()
        } else if (_stateFlow.value.active?.isAudioFallback == true) {
            dispatchMediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            scheduleUpdate()
        }
    }

    fun seekTo(ctx: Context, positionMs: Long, targetPkg: String? = null) {
        val pkg = targetPkg ?: _stateFlow.value.active?.pkg ?: return
        val controller = findLiveController(ctx, pkg) ?: return
        try {
            controller.transportControls.seekTo(positionMs.coerceAtLeast(0L))
        } catch (_: Exception) {}
        scheduleUpdate()
    }

    fun sendCustomAction(ctx: Context, action: String, targetPkg: String? = null) {
        val pkg = targetPkg ?: _stateFlow.value.active?.pkg ?: return
        val controller = findLiveController(ctx, pkg) ?: return
        try {
            controller.transportControls.sendCustomAction(action, null)
        } catch (_: Exception) {}
        scheduleUpdate()
    }

    fun openSourceApp(ctx: Context, pkg: String) {
        try {
            val intent = ctx.packageManager.getLaunchIntentForPackage(pkg)
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (intent != null) ctx.startActivity(intent)
        } catch (_: Exception) {}
    }

    private fun findLiveController(ctx: Context, pkg: String): MediaController? =
        controllerCallbacks.values.map { it.first }.firstOrNull { it.packageName == pkg }
            ?: MediaState.rawSessions(ctx).firstOrNull { it.packageName == pkg }

    private fun dispatchMediaKey(ctx: Context, keyCode: Int) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val now = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
    }

    private fun safeUnregister(controller: MediaController, cb: MediaController.Callback) {
        try { controller.unregisterCallback(cb) } catch (_: Exception) {}
    }

    private fun rebind(controllers: List<MediaController>) {
        val incomingTokens = controllers.map { it.sessionToken }.toSet()

        val staleTokens = controllerCallbacks.keys.filterNot { it in incomingTokens }
        staleTokens.forEach { token ->
            controllerCallbacks.remove(token)?.let { (controller, cb) -> safeUnregister(controller, cb) }
        }

        for (controller in controllers) {
            val token = controller.sessionToken
            if (token in controllerCallbacks) continue
            val cb = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) = scheduleUpdate()
                override fun onMetadataChanged(metadata: MediaMetadata?) = scheduleUpdate()
                override fun onSessionDestroyed() {
                    controllerCallbacks.remove(token)?.let { (c, callback) -> safeUnregister(c, callback) }
                    scheduleUpdate()
                }
            }
            try {
                controller.registerCallback(cb, mainHandler)
                controllerCallbacks[token] = controller to cb
            } catch (_: Exception) {}
        }
    }

    private fun scheduleUpdate() {
        mainHandler.removeCallbacks(pushUpdate)
        mainHandler.postDelayed(pushUpdate, DEBOUNCE_MS)
    }

    private fun reallyPushUpdate() {
        val app = appContext ?: return
        reallyPushUpdate(app)
        MediaWidgetProvider.requestUpdate(app)
    }

    private fun reallyPushUpdate(app: Context) {
        val hasAccess = MediaState.listenerEnabled(app)
        val config = runBlocking { SettingsRepo(app).readGlobalConfig() }
        val liveControllers = if (hasAccess) controllerCallbacks.values.map { it.first } else emptyList()
        if (hasAccess) {
            MediaMemory.sync(app, liveControllers, keepDetails = config.rememberLast)
        }

        val filteredControllers = if (hasAccess) MediaState.mediaSessions(app, config.appVisibility) else emptyList()
        val streams = mutableListOf<StreamSnapshot>()
        val seen = mutableSetOf<String>()

        for (c in filteredControllers) {
            seen.add(c.packageName)
            streams.add(snapshotFromController(app, c))
        }

        // Add remembered streams that aren't currently live
        if (config.rememberLast) {
            for (rem in MediaMemory.all(app)) {
                if (rem.pkg in seen) continue
                if (!SessionFilter.isVisible(rem.pkg, config.appVisibility)) continue
                seen.add(rem.pkg)
                streams.add(snapshotFromRemembered(app, rem))
            }
        }

        // Fallback: if no live MediaSession is playing, check AudioManager for active USAGE_MEDIA playback
        val anyPlaying = streams.any { it.isPlaying }
        if (!anyPlaying) {
            detectAudioFallback(app, config.appVisibility, seen)?.let { fallback ->
                streams.add(0, fallback)
            }
        }

        // Pick active stream
        val liveInfo = filteredControllers.map { c ->
            LiveInfo(
                pkg = c.packageName,
                playing = c.playbackState?.state == PlaybackState.STATE_PLAYING,
                playingSince = MediaMemory.all(app).firstOrNull { it.pkg == c.packageName }?.playingSince ?: 0L
            )
        }
        val rememberedPkgs = MediaMemory.all(app)
            .filter { SessionFilter.isVisible(it.pkg, config.appVisibility) }
            .map { it.pkg }
        val picked = SourcePicker.pick(
            live = liveInfo,
            remembered = rememberedPkgs,
            selected = selectedPkg,
            selectedAt = selectedAtMs,
            preferred = config.preferredApp
        )
        val active = when (picked) {
            is Source.Live -> streams.firstOrNull { it.pkg == picked.pkg }
            is Source.Remembered -> streams.firstOrNull { it.pkg == picked.pkg }
            Source.None -> streams.firstOrNull()
        } ?: streams.firstOrNull()

        _stateFlow.value = ProxySnapshot(
            hasListenerAccess = hasAccess,
            streams = streams,
            active = active,
            selectedPkg = selectedPkg,
            updatedAtMs = SystemClock.elapsedRealtime()
        )
    }

    private fun detectAudioFallback(
        app: Context,
        visibility: Map<String, Boolean>,
        alreadySeen: Set<String>
    ): StreamSnapshot? {
        val am = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
        val configs = try { am.activePlaybackConfigurations } catch (_: Exception) { return null }
        configs.firstOrNull { cfg ->
            cfg.audioAttributes.usage == AudioAttributes.USAGE_MEDIA
        } ?: return null

        // Package name isn't exposed publicly on AudioPlaybackConfiguration, so show generic active audio stream
        val fallbackPkg = "android.media.fallback"
        if (fallbackPkg in alreadySeen) return null
        return StreamSnapshot(
            pkg = fallbackPkg,
            appName = "Audio Stream",
            appIcon = null,
            title = app.getString(R.string.idle_title),
            artist = "Active media playback (no MediaSession)",
            album = "",
            cover = null,
            playbackState = PlaybackState.STATE_PLAYING,
            positionMs = 0L,
            durationMs = 0L,
            playbackSpeed = 1f,
            lastUpdateTimeMs = SystemClock.elapsedRealtime(),
            actions = PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS,
            customActions = emptyList(),
            isLive = false,
            isPlaying = true,
            isAudioFallback = true,
        )
    }

    private fun snapshotFromController(app: Context, c: MediaController): StreamSnapshot {
        val md = c.metadata
        val ps = c.playbackState
        val pkg = c.packageName
        val appName = getAppLabel(app, pkg)
        val rawTitle = md?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
        val title = rawTitle?.takeIf { it.isNotBlank() } ?: appName
        val artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
            ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: if (rawTitle.isNullOrBlank()) app.getString(R.string.idle_artist) else ""
        val album = md?.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty()
        val cover = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        val state = ps?.state ?: PlaybackState.STATE_NONE
        val isPlaying = state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING
        val customActions = ps?.customActions.orEmpty().mapNotNull { ca ->
            val name = ca.action.toString()
            val polish = CuratedActions.polish(name)
            val foreignIcon = if (polish == null) loadForeignDrawable(app, pkg, ca.icon) else null
            CustomActionSnapshot(
                action = name,
                name = ca.name?.toString().orEmpty(),
                iconRes = polish?.icon,
                iconDrawable = foreignIcon,
                sourcePkg = pkg,
            )
        }
        return StreamSnapshot(
            pkg = pkg,
            appName = appName,
            appIcon = getAppIcon(app, pkg),
            title = title,
            artist = artist,
            album = album,
            cover = cover,
            playbackState = state,
            positionMs = ps?.position?.coerceAtLeast(0L) ?: 0L,
            durationMs = md?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L,
            playbackSpeed = ps?.playbackSpeed ?: 0f,
            lastUpdateTimeMs = ps?.lastPositionUpdateTime ?: SystemClock.elapsedRealtime(),
            actions = ps?.actions ?: 0L,
            customActions = customActions,
            isLive = true,
            isPlaying = isPlaying,
        )
    }

    private fun snapshotFromRemembered(app: Context, rem: Remembered): StreamSnapshot {
        val appName = getAppLabel(app, rem.pkg)
        return StreamSnapshot(
            pkg = rem.pkg,
            appName = appName,
            appIcon = getAppIcon(app, rem.pkg),
            title = rem.title.ifBlank { appName },
            artist = rem.artist,
            album = "",
            cover = MediaMemory.cover(app, rem.pkg),
            playbackState = PlaybackState.STATE_PAUSED,
            positionMs = rem.positionMs.coerceAtLeast(0L),
            durationMs = rem.durationMs.coerceAtLeast(0L),
            playbackSpeed = 0f,
            lastUpdateTimeMs = SystemClock.elapsedRealtime(),
            actions = PlaybackState.ACTION_PLAY,
            customActions = emptyList(),
            isLive = false,
            isPlaying = false,
        )
    }

    private fun getAppLabel(app: Context, pkg: String): String {
        labelCache[pkg]?.let { return it }
        val resolved = try {
            val info = app.packageManager.getApplicationInfo(pkg, 0)
            app.packageManager.getApplicationLabel(info).toString()
        } catch (_: Exception) { null }
        val friendly = SessionFilter.friendlySourceName(pkg, resolved)
        labelCache[pkg] = friendly
        return friendly
    }

    private fun getAppIcon(app: Context, pkg: String): Drawable? {
        if (iconCache.containsKey(pkg)) return iconCache[pkg]
        val icon = try {
            app.packageManager.getApplicationIcon(pkg)
        } catch (_: Exception) { null }
        iconCache[pkg] = icon
        return icon
    }

    private fun loadForeignDrawable(app: Context, pkg: String, resId: Int): Drawable? {
        if (resId == 0) return null
        return try {
            app.createPackageContext(pkg, 0).getDrawable(resId)
        } catch (_: Exception) { null }
    }

    private const val DEBOUNCE_MS = 100L
}
