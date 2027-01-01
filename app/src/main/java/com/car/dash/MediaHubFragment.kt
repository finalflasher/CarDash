package com.car.dash

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Parcelable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.util.Log
import android.util.LruCache
import android.view.GestureDetector
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.LayerDrawable
import java.io.File
import java.util.concurrent.ConcurrentHashMap

import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.MediaSession
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.net.URL
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(UnstableApi::class)
class MediaHubFragment : Fragment() {

    private var currentTab = MediaSourceType.KINO
    private lateinit var player: ExoPlayer
    private var mainPlayerListener: Player.Listener? = null
    private var shadowPlayer: ExoPlayer? = null
    private var shadowTimeoutRunnable: Runnable? = null

    private fun releaseShadowPlayer() {
        shadowTimeoutRunnable?.let { uiHandler.removeCallbacks(it) }
        shadowTimeoutRunnable = null
        try { shadowPlayer?.stop() } catch (_: Exception) {}
        try { shadowPlayer?.release() } catch (_: Exception) {}
        shadowPlayer = null
    }

    /**
     * Zero-lag background resolution switcher:
     * Keeps the active ExoPlayer playing uninterrupted while a muted shadow ExoPlayer
     * buffers the new resolution in the background, then swaps PlayerView seamlessly once ready.
     * Falls back gracefully to normal switch if the headunit hits a hardware MediaCodec limit.
     */
    private fun performSeamlessShadowSwap(
        mediaSource: MediaSource,
        onSwapped: () -> Unit
    ) {
        val ctx = context ?: return
        if (!isAdded || !::player.isInitialized) return
        releaseShadowPlayer()

        val activeAtStart = currentPlayingEntry
        val fallbackDirect = {
            if (isAdded && currentPlayingEntry === activeAtStart) {
                val posMs = player.currentPosition.coerceAtLeast(0L)
                val wasPlaying = player.playWhenReady
                player.setMediaSource(mediaSource)
                player.prepare()
                if (posMs > 1000L) player.seekTo(posMs)
                player.playWhenReady = wasPlaying
                onSwapped()
            }
        }

        try {
            val preloadPos = (player.currentPosition + 1_400L).coerceAtLeast(0L)
            val shadowLoadControl = DefaultLoadControl.Builder()
                .setBufferDurationsMs(8_000, 30_000, 450, 1_200)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build()
            val shadow = ExoPlayer.Builder(ctx)
                .setLoadControl(shadowLoadControl)
                .build()
            shadowPlayer = shadow
            shadow.volume = 0f
            shadow.trackSelectionParameters = player.trackSelectionParameters
            shadow.setMediaSource(mediaSource)
            shadow.seekTo(preloadPos)
            shadow.playWhenReady = false
            shadow.prepare()

            var completed = false
            val timeoutR = Runnable {
                if (!completed) {
                    completed = true
                    releaseShadowPlayer()
                }
            }
            shadowTimeoutRunnable = timeoutR
            uiHandler.postDelayed(timeoutR, 12_000L)

            shadow.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (completed) return
                    if (playbackState == Player.STATE_READY) {
                        completed = true
                        shadowTimeoutRunnable?.let { uiHandler.removeCallbacks(it) }
                        shadowTimeoutRunnable = null
                        if (!isAdded || currentPlayingEntry !== activeAtStart) {
                            releaseShadowPlayer()
                            return
                        }
                        val old = player
                        val exactPos = old.currentPosition.coerceAtLeast(0L)
                        val wasPlaying = old.playWhenReady
                        val curVol = old.volume
                        shadow.removeListener(this)
                        mainPlayerListener?.let {
                            try { old.removeListener(it) } catch (_: Exception) {}
                            shadow.addListener(it)
                        }
                        shadow.seekTo(exactPos)
                        shadow.volume = curVol
                        shadow.playWhenReady = wasPlaying
                        if (::playerView.isInitialized) {
                            playerView.player = shadow
                        }
                        player = shadow
                        shadowPlayer = null
                        context?.let { attachSwcMediaSession(it, shadow) }
                        try { old.stop() } catch (_: Exception) {}
                        try { old.release() } catch (_: Exception) {}
                        onSwapped()
                    }
                }

                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    if (completed) return
                    completed = true
                    releaseShadowPlayer()
                    fallbackDirect()
                }
            })
        } catch (_: Exception) {
            releaseShadowPlayer()
            fallbackDirect()
        }
    }
    private var mediaSession: MediaSession? = null
    private lateinit var playerView: PlayerView
    private lateinit var videoContainer: FrameLayout
    private lateinit var videoTopRightRow: LinearLayout
    private lateinit var btnInPlayerFullscreen: ImageButton
    private lateinit var btnVersionSwitch: Button
    private lateinit var btnAudioTrack: Button
    private lateinit var btnAspectMode: Button
    private lateinit var gestureHudText: TextView
    private var lastKinoBaseClean: String = ""
    private var lastKinoIsDash: Boolean = false
    private var lastKinoHeaders: Map<String, String> = emptyMap()
    private var lastKinoProgHeight: Int = 0
    private var lastKinoQualityTag: String = "HD"
    private var aspectModeIdx = 0

    // Official Music Card: Big 1:1 Square Album Art -> Title/Artist -> Time+SeekBar -> Prev/Play/Next
    private lateinit var musicControlCard: LinearLayout
    private lateinit var musicArt: ImageView
    private lateinit var musicTitle: TextView
    private lateinit var musicArtist: TextView
    private lateinit var musicTimeCur: TextView
    private lateinit var musicTimeTotal: TextView
    private lateinit var musicSeek: SeekBar
    private lateinit var btnMusicPrev: ImageButton
    private lateinit var btnMusicPlayPause: ImageButton
    private lateinit var btnMusicNext: ImageButton
    private lateinit var btnMusicShuffle: ImageButton
    private lateinit var btnMusicLyrics: ImageButton
    private lateinit var btnMusicLike: ImageButton
    private lateinit var btnMusicDislike: ImageButton
    private lateinit var lyricsPanelScroll: ScrollView
    private lateinit var lyricsPanelBox: LinearLayout
    private var isMusicShuffleEnabled: Boolean = false
    private var isLyricsPanelOpen: Boolean = false
    private var lyricsFetchJob: Job? = null
    private var currentLyricsResult: LyricsResult? = null
    private var lastHighlightedLyricIdx: Int = -1
    private var activeGuestGenreKey: String? = null

    // Collapsible Compact Mini-Player Bar (Music & YouTube swipe-up mode: Thumbnail left + Controls & Seek right)
    private lateinit var compactPlayerCard: LinearLayout
    private lateinit var compactThumbSlot: FrameLayout
    private lateinit var compactArt: ImageView
    private lateinit var compactTitle: TextView
    private lateinit var compactTimeCur: TextView
    private lateinit var compactTimeTotal: TextView
    private lateinit var compactSeek: SeekBar
    private lateinit var btnCompactPrev: ImageButton
    private lateinit var btnCompactPlayPause: ImageButton
    private lateinit var btnCompactNext: ImageButton
    private lateinit var btnCompactExpand: Button
    private lateinit var compactRestoreChip: LinearLayout
    private lateinit var compactRestoreText: TextView
    private lateinit var collapsibleHeaderWrap: LinearLayout
    private lateinit var collapsibleShelfWrap: LinearLayout
    private lateinit var shelfPillsRow: LinearLayout
    private lateinit var kinoContinuePill: Button
    private lateinit var driveFitPill: Button
    private var expandedShelfKey: String? = null
    private var userCollapsedDriveFitInNav: Boolean = false
    private var continueShelfReady = false
    private var driveFitShelfReady = false
    private var continuePillBaseLabel = "Continue"
    private var driveFitPillBaseLabel = "Fits Drive"
    private var compactSlideAnim: ValueAnimator? = null
    private var isFeedCompactMode = false
    private var lastCompactToggleMs = 0L
    private var lastMusicArtBmp: Bitmap? = null

    // Account Sync Status Pill & Dedicated Music Playlists Panel
    private lateinit var accountStatusRow: LinearLayout
    private lateinit var accountDotView: View
    private lateinit var accountStatusText: TextView
    private lateinit var accountActionBtn: Button
    private lateinit var musicModeRow: LinearLayout
    private lateinit var btnMusicForYou: Button
    private lateinit var btnMusicPlaylistsTab: Button
    private lateinit var activePlaylistHeaderRow: LinearLayout
    private lateinit var btnPlaylistBack: Button
    private lateinit var activePlaylistHeaderTitle: TextView
    private lateinit var musicPlaylistsPanel: ScrollView
    private lateinit var musicPlaylistsListBox: LinearLayout
    private lateinit var offlineMixPanel: ScrollView
    private lateinit var offlineMixBox: LinearLayout
    private var musicShowOfflineMixPanel: Boolean = false
    private var offlineMixDownloadJob: Job? = null
    private var musicShowPlaylistsPanel = false
    private var musicShowHistoryChip = false
    private val tabPersonalizedState = mutableMapOf<MediaSourceType, Boolean>()
    private var kinoSearchQuery: String = ""
    private var kinoActiveSeries: MediaEntry? = null
    private var kinoActiveSeasonNum: Int? = null
    private var kinoActiveMovieCollection: MediaEntry? = null
    private lateinit var kinoBreadcrumbRow: LinearLayout
    private lateinit var btnKinoBack: Button
    private lateinit var kinoBreadcrumbTitle: TextView
    private val kinoSeriesMetaCache = mutableMapOf<String, KinoSeriesMeta>()
    private val tabScrollStates = mutableMapOf<MediaSourceType, Parcelable?>()
    private var kinoRootScrollState: Parcelable? = null
    private var kinoSeasonsScrollState: Parcelable? = null
    private var hasInitializedTab = false
    private lateinit var kinoUpNextCapsule: LinearLayout
    private lateinit var kinoUpNextTitle: TextView
    private lateinit var kinoUpNextPlayBtn: Button
    private var upNextDismissedForUrl: String? = null

    private lateinit var mediaRoot: LinearLayout
    private lateinit var tabBarRef: LinearLayout
    private lateinit var searchBar: LinearLayout
    private lateinit var inputBox: EditText
    private lateinit var suggestBox: LinearLayout
    private lateinit var playlistChipsScroll: HorizontalScrollView
    private lateinit var playlistChipsRow: LinearLayout
    private lateinit var searchIconBtn: ImageButton
    private lateinit var micBtn: ImageButton
    private lateinit var statusText: TextView
    private lateinit var continueWatchingBox: LinearLayout
    private lateinit var continueWatchingLabel: TextView
    private lateinit var continueWatchingRow: LinearLayout
    private lateinit var driveFitBox: LinearLayout
    private lateinit var driveFitLabel: TextView
    private lateinit var driveFitRow: LinearLayout
    private var currentVideoAspectRatio: Float = 16f / 9f
    private var activeNavEtaMin: Int = 0
    private var activeNavDestName: String = ""
    private lateinit var recycler: RecyclerView
    private lateinit var listAdapter: SimpleMediaAdapter
    private val thumbCache = LruCache<String, Bitmap>(140)
    private lateinit var btnMusic: Button
    private lateinit var btnYt: Button
    private lateinit var btnKino: Button

    private val tabCache = mutableMapOf<MediaSourceType, List<MediaEntry>>()
    private val playlistCache = mutableMapOf<MediaSourceType, List<MediaPlaylist>>()
    private var activePlaylistBrowseId: String? = null
    private var currentPlayingList: List<MediaEntry> = emptyList()
    private var currentPlayingIndex: Int = -1
    private var currentPlayingEntry: MediaEntry? = null
    private var currentPlayingUrl: String? = null
    private var previewMusicEntry: MediaEntry? = null
    private var activePlayJob: Job? = null
    private var upNextRadioJob: Job? = null
    private var pendingResSwitchJob: Job? = null
    private var lastAppliedVideoCapH: Int = 0
    private var kinoBgJob: Job? = null
    private var feedLoadJob: Job? = null
    private var suggestJob: Job? = null
    private var suppressSuggest = false
    private var isFullscreen = false
    private var lastMediaSplitPct: Float = 50f
    private var lastIsSplitMode: Boolean = true
    private var isPanelTheatreMode: Boolean = false
    private var panelTheatreAnim: ValueAnimator? = null
    private var isPanelResizing: Boolean = false
    private var lastSeekIconRes: Int = 0
    private var lastSeekPosSec: Int = -1
    private var lastSeekMaxSec: Int = -1
    private var lastSeekCurStr: String = ""
    private var lastSeekTotStr: String = ""
    private var isTrackLoading: Boolean = false
    private var wasPlayingBeforeAccOff: Boolean = false
    private var prefetchJob: Job? = null
    private val streamUrlCache = ConcurrentHashMap<String, Pair<Long, YtPlayableStream>>()

    private fun getOrCreateMediaCache(ctx: Context): SimpleCache? {
        synchronized(MediaHubFragment::class.java) {
            if (sharedMediaCache != null) return sharedMediaCache
            return try {
                val dir = File(ctx.applicationContext.filesDir, "vektor_media_cache").apply { if (!exists()) mkdirs() }
                val evictor = LeastRecentlyUsedCacheEvictor(600L * 1024L * 1024L)
                val db = StandaloneDatabaseProvider(ctx.applicationContext)
                SimpleCache(dir, evictor, db).also { sharedMediaCache = it }
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun styleSlimSeekBar(ctx: Context, seek: SeekBar) {
        val p = AppConfig.getPalette(ctx)
        val trackH = AppConfig.dp(ctx, 3, false).coerceAtLeast(3)
        val thumbSz = AppConfig.dp(ctx, 13, false).coerceAtLeast(12)
        val radius = trackH * 0.5f

        val bgTrack = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(if (p.isDark) 0x3DFFFFFF else 0x330F172A)
            setSize(-1, trackH)
        }
        val progTrack = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(p.primary)
            setSize(-1, trackH)
        }
        val clipProg = ClipDrawable(progTrack, Gravity.START, ClipDrawable.HORIZONTAL)
        val layers = LayerDrawable(arrayOf(bgTrack, clipProg)).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
            setLayerHeight(0, trackH)
            setLayerGravity(0, Gravity.CENTER_VERTICAL)
            setLayerHeight(1, trackH)
            setLayerGravity(1, Gravity.CENTER_VERTICAL)
        }
        val thumbDrawable = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(p.primary)
            setStroke(AppConfig.dp(ctx, 2, false), if (p.isDark) Color.WHITE else p.surface)
            setSize(thumbSz, thumbSz)
        }
        seek.progressDrawable = layers
        seek.thumb = thumbDrawable
        seek.splitTrack = false
        val padH = AppConfig.dp(ctx, 8, false)
        val padV = AppConfig.dp(ctx, 10, false)
        seek.setPadding(padH, padV, padH, padV)
        seek.minimumHeight = AppConfig.dp(ctx, 26, false)
    }

    @Volatile private var playRequestGen: Long = 0L

    private fun setTrackLoadingState(loading: Boolean, entry: MediaEntry? = null, sourceHint: String = "320 kbps") {
        isTrackLoading = loading
        if (!isAdded) return
        if (loading && entry != null) {
            if (::musicTitle.isInitialized) {
                musicTitle.animate().cancel()
                musicTitle.text = entry.title
                musicTitle.alpha = 0.50f
                musicTitle.translationX = 16f
                musicTitle.animate().alpha(1f).translationX(0f).setDuration(150L).start()
            }
            if (::musicArtist.isInitialized) {
                val baseArtist = entry.subtitle.trim().ifBlank { "Music" }
                musicArtist.text = "Loading $sourceHint • $baseArtist"
            }
            if (::compactTitle.isInitialized) {
                compactTitle.animate().cancel()
                compactTitle.text = "⏳ ${entry.title}"
                compactTitle.alpha = 0.55f
                compactTitle.translationX = 12f
                compactTitle.animate().alpha(1f).translationX(0f).setDuration(150L).start()
            }
            if (::musicSeek.isInitialized) musicSeek.progress = 0
            if (::compactSeek.isInitialized) compactSeek.progress = 0
            if (::musicTimeCur.isInitialized) musicTimeCur.text = "0:00"
            if (::compactTimeCur.isInitialized) compactTimeCur.text = "0:00"
            if (::btnMusicPlayPause.isInitialized) {
                VektorIcons.set(btnMusicPlayPause, R.drawable.ic_media)
                btnMusicPlayPause.alpha = 0.55f
            }
            if (::btnCompactPlayPause.isInitialized) {
                VektorIcons.set(btnCompactPlayPause, R.drawable.ic_media)
                btnCompactPlayPause.alpha = 0.55f
            }
            showTransientStatus("Loading next ($sourceHint): ${entry.title}")
        } else {
            if (::musicArtist.isInitialized && entry != null) {
                val baseArtist = entry.subtitle.trim()
                musicArtist.text = if (sourceHint.isNotBlank() && baseArtist.isNotBlank()) {
                    "$baseArtist • $sourceHint"
                } else if (sourceHint.isNotBlank()) {
                    sourceHint
                } else {
                    baseArtist
                }
            }
            if (::compactTitle.isInitialized && entry != null) {
                compactTitle.text = entry.title
                compactTitle.alpha = 1f
            }
            if (::btnMusicPlayPause.isInitialized) btnMusicPlayPause.alpha = 1f
            if (::btnCompactPlayPause.isInitialized) btnCompactPlayPause.alpha = 1f
        }
    }

    private var isReverseDucked = false
    private var isFocusDucked = false
    private var isNavDucked = false

    private fun targetDuckVolume(): Float = when {
        isReverseDucked || isFocusDucked -> 0.22f
        isNavDucked -> 0.25f
        else -> 1.0f
    }

    private fun applyDuckVolumeImmediate() {
        if (!::player.isInitialized) return
        navVoiceDuckAnim?.cancel()
        player.volume = targetDuckVolume()
    }

    fun setReverseAudioDuck(inReverse: Boolean) {
        isReverseDucked = inReverse
        applyDuckVolumeImmediate()
    }

    fun onAccPowerChanged(accOn: Boolean) {
        if (!::player.isInitialized) return
        if (!accOn) {
            wasPlayingBeforeAccOff = player.isPlaying
            saveCurrentResume()
            if (player.isPlaying) player.pause()
            context?.let { VektorPlaybackService.stop(it) }
        } else if (wasPlayingBeforeAccOff) {
            wasPlayingBeforeAccOff = false
            requestMediaAudioFocus()
            player.play()
        }
    }

    private fun scheduleNextTrackPrefetch(audioOnly: Boolean) {
        prefetchJob?.cancel()
        if (currentPlayingList.size < 2 || currentPlayingIndex < 0) return
        val nextIdx = (currentPlayingIndex + 1) % currentPlayingList.size
        val nextEntry = currentPlayingList.getOrNull(nextIdx) ?: return
        if (nextEntry.sourceType != MediaSourceType.YT_MUSIC && nextEntry.sourceType != MediaSourceType.YOUTUBE) return
        val cacheKey = "${nextEntry.url}|$audioOnly"
        val existing = streamUrlCache[cacheKey]
        if (existing != null && System.currentTimeMillis() - existing.first < 90 * 60_000L) return

        prefetchJob = lifecycleScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(900L)
            val appCtx = context?.applicationContext ?: return@launch
            if (!isAdded) return@launch
            try {
                // Prefetch JioSaavn 320 kbps FIRST for instant Next-song playback!
                var st: YtPlayableStream? = null
                if (audioOnly && nextEntry.sourceType == MediaSourceType.YT_MUSIC) {
                    st = JioSaavnExtractor.resolve320Stream(nextEntry.title, nextEntry.subtitle)
                }
                if (st == null) {
                    val desiredMaxH = if (audioOnly) 360 else computeDesiredVideoMaxHeight()
                    st = YtExtractor.getPlayableStream(
                        appCtx,
                        nextEntry.url,
                        audioOnly = audioOnly,
                        maxHeight = desiredMaxH
                    )
                }
                if (st != null) {
                    streamUrlCache[cacheKey] = System.currentTimeMillis() to st
                }
                if (audioOnly && nextEntry.sourceType == MediaSourceType.YT_MUSIC) {
                    LyricsManager.fetchLyrics(appCtx, nextEntry.title, nextEntry.subtitle, nextEntry.url, (nextEntry.durationMs / 1000L).toInt())
                }
            } catch (_: Exception) {}
        }
    }
    private var lastMiniTitleSent: String? = null
    private var lastMiniPlayingSent: Boolean? = null
    private var lastMiniHasMediaSent: Boolean? = null
    private val resizeRelayoutRunnable = Runnable {
        if (!isAdded || !::mediaRoot.isInitialized) return@Runnable
        if (::videoContainer.isInitialized && videoContainer.isVisible) {
            updateVideoContainerAspectHeight()
            if (!isPanelResizing) {
                applyAdaptiveVideoResolutionCap(allowVariantReload = true)
            }
        }
    }
    private var playerPanelExpanded = false
    private lateinit var btnCollapseVideo: ImageButton
    private lateinit var btnCollapseMusic: ImageButton
    private lateinit var btnMusicRadio: ImageButton
    private lateinit var btnVideoRadio: ImageButton
    private var isRadioMixActive: Boolean = false
    private val playBackStack = ArrayList<MediaEntry>()
    private val playForwardStack = ArrayList<MediaEntry>()
    private var lyricsFetchedRealDurForUrl: String? = null
    private var kinoProgressiveFallbackAttempted = false
    private var radioFetching = false
    private var lastPeriodicResumeSaveMs = 0L

    // Automatic backup-stream retry state for YouTube / Music
    private val failedStreamUrls = mutableSetOf<String>()
    private var lastLoadedStream: YtPlayableStream? = null
    private var ytAutoRetryCount = 0

    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var pausedByTransientFocusLoss = false

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (!::player.isInitialized) return@OnAudioFocusChangeListener
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> { isFocusDucked = true; applyDuckVolumeImmediate() }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                if (player.isPlaying) {
                    pausedByTransientFocusLoss = true
                    player.pause()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                pausedByTransientFocusLoss = false
                player.pause()
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                isFocusDucked = false
                applyDuckVolumeImmediate()
                if (pausedByTransientFocusLoss) {
                    pausedByTransientFocusLoss = false
                    player.play()
                }
            }
        }
    }

    private val uiHandler = Handler(Looper.getMainLooper())
    private val hideGestureHudRunnable = Runnable {
        if (::gestureHudText.isInitialized) gestureHudText.isVisible = false
    }

    private val seekTick = object : Runnable {
        override fun run() {
            val playing = ::player.isInitialized && player.isPlaying
            if (::player.isInitialized && ::musicSeek.isInitialized && (musicControlCard.isVisible || compactPlayerCard.isVisible)) {
                val dur = player.duration.coerceAtLeast(1L)
                val pos = player.currentPosition.coerceAtLeast(0L)
                val maxSec = (dur / 1000L).toInt().coerceAtLeast(1)
                val posSec = (pos / 1000L).toInt()
                val iconRes = if (playing) R.drawable.ic_pause else R.drawable.ic_media
                val iconChanged = iconRes != lastSeekIconRes
                val secChanged = posSec != lastSeekPosSec || maxSec != lastSeekMaxSec
                if (secChanged) {
                    lastSeekPosSec = posSec
                    lastSeekMaxSec = maxSec
                    lastSeekCurStr = formatTimeMs(pos)
                    lastSeekTotStr = if (player.duration > 0) formatTimeMs(dur) else "--:--"
                }
                if (iconChanged) lastSeekIconRes = iconRes

                if (musicControlCard.isVisible) {
                    if (currentPlayingEntry?.sourceType == MediaSourceType.YT_MUSIC) {
                        if (secChanged) {
                            if (musicSeek.max != maxSec) musicSeek.max = maxSec
                            musicSeek.progress = posSec
                            musicTimeCur.text = lastSeekCurStr
                            musicTimeTotal.text = lastSeekTotStr
                        }
                        if (isLyricsPanelOpen) syncLyricsHighlight(pos)
                        if (iconChanged) VektorIcons.set(btnMusicPlayPause, iconRes)
                    } else if (musicSeek.progress != 0 || musicTimeCur.text != "0:00") {
                        musicSeek.progress = 0
                        musicTimeCur.text = "0:00"
                        musicTimeTotal.text = "--:--"
                        VektorIcons.set(btnMusicPlayPause, R.drawable.ic_media)
                    }
                }
                if (compactPlayerCard.isVisible) {
                    if (secChanged) {
                        if (compactSeek.max != maxSec) compactSeek.max = maxSec
                        compactSeek.progress = posSec
                        compactTimeCur.text = lastSeekCurStr
                        compactTimeTotal.text = lastSeekTotStr
                    }
                    if (iconChanged) VektorIcons.set(btnCompactPlayPause, iconRes)
                }
            }
            // Periodic 15-second shared auto-save across all formats of the active Kino movie
            if (isAdded && playing && currentPlayingEntry?.sourceType == MediaSourceType.KINO) {
                val now = System.currentTimeMillis()
                val activeEntry = currentPlayingEntry
                if (activeEntry != null && player.currentPosition > 5000L && now - lastPeriodicResumeSaveMs >= 15_000L) {
                    lastPeriodicResumeSaveMs = now
                    saveEntryResume(activeEntry, player.currentPosition, player.duration.coerceAtLeast(0L))
                }
            }
            if (playing && currentPlayingEntry?.sourceType == MediaSourceType.KINO) {
                updateKinoUpNextCapsule()
            }
            notifyMiniPlayerState()
            val tickMs = when {
                playing && isLyricsPanelOpen && musicControlCard.isVisible -> 240L
                playing -> 900L
                else -> 1800L
            }
            uiHandler.postDelayed(this, tickMs)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        audioManager = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        YtExtractor.refreshAuth(ctx)

        // Stutter-proof audio & snappy-start buffer profile (15s-50s buffer + 5s back-buffer)
        val fastLoadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 50_000, 450, 1_500)
            .setBackBuffer(5_000, true)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val exoAudioAttrs = androidx.media3.common.AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        lifecycleScope.launch(Dispatchers.IO) { getOrCreateMediaCache(ctx.applicationContext) }
        player = ExoPlayer.Builder(ctx)
            .setLoadControl(fastLoadControl)
            .setAudioAttributes(exoAudioAttrs, false)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
            .apply {
                trackSelectionParameters = trackSelectionParameters
                    .buildUpon()
                    .setPreferredAudioLanguages("hi", "hin", "en")
                    .setMaxAudioBitrate(Int.MAX_VALUE)
                    .setMaxAudioChannelCount(Int.MAX_VALUE)
                    .build()
                val l = object : Player.Listener {
                    override fun onVideoSizeChanged(videoSize: VideoSize) {
                        if (videoSize.width > 0 && videoSize.height > 0) {
                            val ratio = (videoSize.width.toFloat() * videoSize.pixelWidthHeightRatio) / videoSize.height.toFloat()
                            if (ratio in 0.55f..3.6f && abs(ratio - currentVideoAspectRatio) > 0.01f) {
                                currentVideoAspectRatio = ratio
                                updateVideoContainerAspectHeight()
                            }
                        }
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) {
                            setTrackLoadingState(false)
                            val dur = player.duration
                            val active = currentPlayingEntry
                            if (isAdded && active != null && dur >= 20_000L && active.sourceType == MediaSourceType.YT_MUSIC) {
                                active.durationMs = dur
                                if (isLyricsPanelOpen && lyricsFetchedRealDurForUrl != active.url) {
                                    fetchAndRenderLyricsForCurrentTrack()
                                }
                            }
                            if (isAdded && active != null && dur >= 30_000L) {
                                if (active.sourceType == MediaSourceType.KINO) {
                                    val activeVer = active.versions.getOrNull(active.activeVersionIdx) ?: active.versions.firstOrNull()
                                    val baseClean = (activeVer?.baseMediaUrl ?: active.baseMediaUrl).substringBefore("=").trim()
                                    if (baseClean.isNotBlank() && AppConfig.getKinoCachedDurationMs(requireContext(), baseClean) < 30_000L) {
                                        AppConfig.saveKinoCachedDurationMs(requireContext(), baseClean, dur)
                                        active.durationMs = dur
                                        active.durationLabel = KinoParser.formatDurationLabel(dur)
                                        activeVer?.let {
                                            it.durationMs = dur
                                            it.durationLabel = active.durationLabel
                                        }
                                        tabCache[MediaSourceType.KINO]?.let { list ->
                                            val regrouped = KinoParser.groupMultiVersions(requireContext(), list)
                                            tabCache[MediaSourceType.KINO] = regrouped
                                            if (currentTab == MediaSourceType.KINO) {
                                                val st = recycler.layoutManager?.onSaveInstanceState()
                                                syncActiveKinoDrillDown(regrouped)
                                                if (kinoSearchQuery.isBlank()) renderKinoGridState(scrollToTop = false)
                                                if (st != null) recycler.post { if (isAdded && currentTab == MediaSourceType.KINO) recycler.layoutManager?.onRestoreInstanceState(st) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (playbackState == Player.STATE_ENDED) handleTrackEnded()
                        notifyMiniPlayerState()
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        val iconRes = if (isPlaying) R.drawable.ic_pause else R.drawable.ic_media
                        if (::btnMusicPlayPause.isInitialized) VektorIcons.set(btnMusicPlayPause, iconRes)
                        if (::btnCompactPlayPause.isInitialized) VektorIcons.set(btnCompactPlayPause, iconRes)
                        context?.let { c ->
                            if (isPlaying) {
                                val e = currentPlayingEntry
                                val title = e?.title?.takeIf { it.isNotBlank() } ?: "Vektor Media"
                                val sub = e?.subtitle?.takeIf { it.isNotBlank() } ?: "Playing in background"
                                VektorPlaybackService.startOrUpdate(c, title, sub)
                            } else {
                                saveCurrentResume()
                            }
                        }
                        notifyMiniPlayerState()
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        val entry = currentPlayingEntry ?: return
                        if (entry.sourceType == MediaSourceType.KINO && !kinoProgressiveFallbackAttempted) {
                            kinoProgressiveFallbackAttempted = true
                            val baseClean = entry.baseMediaUrl.substringBefore("=").trim()
                            val fallbackUrl = if (baseClean.startsWith("https://lh3.googleusercontent.com")) "$baseClean=m37" else entry.url
                            val dsf = buildDataSourceFactory(
                                mapOf("Origin" to "https://photos.google.com", "Referer" to "https://photos.google.com/"),
                                TurboNetwork.CHROME_DESKTOP_UA
                            )
                            player.setMediaSource(ProgressiveMediaSource.Factory(dsf).createMediaSource(MediaItem.fromUri(fallbackUrl)))
                            player.prepare()
                            player.play()
                            showTransientStatus(null)
                        } else if ((entry.sourceType == MediaSourceType.YOUTUBE || entry.sourceType == MediaSourceType.YT_MUSIC) && ytAutoRetryCount < 3) {
                            ytAutoRetryCount++
                            Log.w("VektorYT", "ExoPlayer error=${error.errorCodeName} src=${lastLoadedStream?.sourceLabel} retry=${ytAutoRetryCount}/3")
                            lastLoadedStream?.let { s ->
                                failedStreamUrls.add(s.videoUrl)
                                s.audioUrl?.let { failedStreamUrls.add(it) }
                            }
                            showTransientStatus("Switching backup stream (${ytAutoRetryCount}/3)...")
                            val myRetryGen = playRequestGen
                            activePlayJob?.cancel()
                            activePlayJob = lifecycleScope.launch {
                                try {
                                    playYouTubeOrMusicNative(entry, audioOnly = entry.sourceType == MediaSourceType.YT_MUSIC, myGen = myRetryGen)
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (e: Exception) {
                                    if (isAdded && myRetryGen == playRequestGen) showTransientStatus("Playback error: ${e.localizedMessage}")
                                }
                            }
                        } else {
                            Log.e("VektorYT", "Final ExoPlayer failure: ${error.errorCodeName} msg=${error.message}")
                            showTransientStatus("Stream unavailable (${error.errorCodeName}) — tap retry or next")
                        }
                    }
                }
                mainPlayerListener = l
                addListener(l)
            }

        attachSwcMediaSession(ctx, player)

        val swipeCollapseTriggerPx = AppConfig.dp(ctx, 22, false).toFloat()
        val hitRectTmp = Rect()
        fun isPointInsideView(v: View?, rawX: Float, rawY: Float): Boolean {
            if (v == null || !v.isVisible) return false
            v.getGlobalVisibleRect(hitRectTmp)
            return hitRectTmp.contains(rawX.roundToInt(), rawY.roundToInt())
        }

        mediaRoot = object : LinearLayout(ctx) {
            private var downX = 0f
            private var downY = 0f
            private var downRawX = 0f
            private var downRawY = 0f
            private var skipGesture = false
            private var startedInCompactBar = false

            override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
                if (isFullscreen) {
                    return super.onInterceptTouchEvent(ev)
                }
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = ev.x
                        downY = ev.y
                        downRawX = ev.rawX
                        downRawY = ev.rawY
                        // Never interfere with top tab buttons, SeekBar scrubbing, OR video volume/brightness vertical swipes
                        val inTabs = ::tabBarRef.isInitialized && isPointInsideView(tabBarRef, downRawX, downRawY)
                        val inSeek = (::musicSeek.isInitialized && isPointInsideView(musicSeek, downRawX, downRawY)) ||
                            (::compactSeek.isInitialized && isPointInsideView(compactSeek, downRawX, downRawY))
                        val inVideo = ::videoContainer.isInitialized && videoContainer.isVisible &&
                            !isFeedCompactMode && isPointInsideView(videoContainer, downRawX, downRawY)
                        skipGesture = inTabs || inSeek || inVideo
                        startedInCompactBar = (::compactPlayerCard.isInitialized && isPointInsideView(compactPlayerCard, downRawX, downRawY)) ||
                            (::compactRestoreChip.isInitialized && isPointInsideView(compactRestoreChip, downRawX, downRawY))
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (!skipGesture) {
                            val dx = abs(ev.x - downX)
                            val dyUp = downY - ev.y // positive when finger moves upward
                            // Ignore horizontal swipes (e.g. horizontal carousels or seekbar drags)
                            if (abs(dyUp) > swipeCollapseTriggerPx && abs(dyUp) > dx * 1.25f) {
                                if (!isFeedCompactMode && dyUp > swipeCollapseTriggerPx) {
                                    setFeedCompactMode(true, fromScroll = true)
                                    downY = ev.y
                                } else if (isFeedCompactMode && dyUp < -swipeCollapseTriggerPx * 1.2f) {
                                    val activeScroller: View = if (currentTab == MediaSourceType.YT_MUSIC && musicShowPlaylistsPanel && activePlaylistBrowseId == null) {
                                        musicPlaylistsPanel
                                    } else {
                                        recycler
                                    }
                                    if (startedInCompactBar || !activeScroller.canScrollVertically(-1)) {
                                        setFeedCompactMode(false, fromScroll = true)
                                        downY = ev.y
                                    }
                                }
                            }
                        }
                    }
                }
                return super.onInterceptTouchEvent(ev)
            }
        }.apply { orientation = LinearLayout.VERTICAL }

        val tabBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tabBarRef = tabBar
        btnMusic = makeCompactBtn(ctx, "Music") { switchTab(MediaSourceType.YT_MUSIC) }
        btnYt = makeCompactBtn(ctx, "YouTube") { switchTab(MediaSourceType.YOUTUBE) }
        btnKino = makeCompactBtn(ctx, "Kino") { switchTab(MediaSourceType.KINO) }

        val gap = AppConfig.dp(ctx, 6, false)
        tabBar.addView(btnMusic, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = gap })
        tabBar.addView(btnYt, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = gap })
        tabBar.addView(btnKino, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        searchBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(AppConfig.dp(ctx, 4, false), AppConfig.dp(ctx, 2, false), AppConfig.dp(ctx, 4, false), AppConfig.dp(ctx, 2, false))
        }
        searchIconBtn = ImageButton(ctx).apply {
            VektorIcons.set(this, R.drawable.ic_search)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = ColorDrawable(Color.TRANSPARENT)
            setOnClickListener {
                hideKeyboard(inputBox)
                suggestBox.isVisible = false
                handleSearchOrLoad()
            }
        }
        inputBox = EditText(ctx).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            background = ColorDrawable(Color.TRANSPARENT)
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            setOnEditorActionListener { v, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    hideKeyboard(v)
                    suggestBox.isVisible = false
                    handleSearchOrLoad()
                    true
                } else false
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val rawTxt = s?.toString().orEmpty()
                    (searchBar.findViewWithTag<View>("media_clear_btn"))?.isVisible = rawTxt.isNotEmpty()
                    if (suppressSuggest) return
                    val q = rawTxt.trim()
                    if (currentTab == MediaSourceType.KINO) {
                        kinoSearchQuery = q
                        filterKinoLibrary(q)
                        return
                    }
                    if (q.isEmpty()) {
                        suggestJob?.cancel()
                        suggestBox.isVisible = false
                        activePlaylistBrowseId = null
                        loadDefaultFeedForTab(isMusic = currentTab == MediaSourceType.YT_MUSIC)
                    } else {
                        scheduleSuggestions(q)
                    }
                }
            })
        }
        val mediaClearBtn = TextView(ctx).apply {
            tag = "media_clear_btn"
            text = "✕"
            gravity = Gravity.CENTER
            textSize = AppConfig.sp(ctx, 14f)
            setTextColor(0xFF94A3B8.toInt())
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            setOnClickListener {
                inputBox.setText("")
                suggestBox.isVisible = false
            }
        }
        micBtn = ImageButton(ctx).apply {
            VektorIcons.set(this, R.drawable.ic_mic)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = ColorDrawable(Color.TRANSPARENT)
            minimumWidth = AppConfig.dp(ctx, 24, false)
            minimumHeight = AppConfig.dp(ctx, 24, false)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                (activity as? MainActivity)?.startVoiceInput { spoken ->
                    suppressSuggest = true
                    inputBox.setText(spoken)
                    mediaClearBtn.isVisible = spoken.isNotEmpty()
                    suppressSuggest = false
                    suggestBox.isVisible = false
                    handleSearchOrLoad()
                }
            }
        }

        val sbIconSz = AppConfig.dp(ctx, 24, true)
        searchBar.addView(inputBox, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        searchBar.addView(mediaClearBtn, LinearLayout.LayoutParams(sbIconSz, sbIconSz).apply { marginEnd = AppConfig.dp(ctx, 3, false) })
        searchBar.addView(micBtn, LinearLayout.LayoutParams(sbIconSz, sbIconSz).apply { marginEnd = AppConfig.dp(ctx, 3, false) })
        searchBar.addView(searchIconBtn, LinearLayout.LayoutParams(sbIconSz, sbIconSz))

        suggestBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }

        // Personalized Account Playlists Strip (shown on Music & YouTube tabs when logged in)
        playlistChipsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        playlistChipsScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            addView(playlistChipsRow, ViewGroup.LayoutParams(-2, -2))
        }

        videoContainer = FrameLayout(ctx).apply {
            clipToOutline = true
            visibility = View.GONE
        }
        playerView = PlayerView(ctx).apply {
            this.player = this@MediaHubFragment.player
            useController = true
            controllerShowTimeoutMs = 3000
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            setBackgroundColor(Color.BLACK)
        }

        gestureHudText = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = AppConfig.getTypeface(ctx, extraBold = true)
            background = AppConfig.roundedBg(ctx, 0xCC000000.toInt(), 16)
            setPadding(AppConfig.dp(ctx, 16, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 16, false), AppConfig.dp(ctx, 8, false))
            visibility = View.GONE
        }

        val doubleTapDetector = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                val w = playerView.width.coerceAtLeast(1)
                val delta = if (e.x < w / 2f) -10_000L else 10_000L
                val target = (player.currentPosition + delta).coerceAtLeast(0L)
                player.seekTo(target)
                showGestureHud(if (delta > 0) "+10s ⏩" else "⏪ -10s")
                return true
            }
        })

        val touchSlop = ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()
        var swipeStartX = 0f
        var swipeStartY = 0f
        var swipeLocked = false
        var swipeIsLeft = false
        var swipeInitBrightness = 0.5f
        var swipeInitVolume = 5
        var swipeMaxVolume = 15

        playerView.setOnTouchListener { _, ev ->
            if (isFeedCompactMode && !isFullscreen && ::compactThumbSlot.isInitialized && playerView.parent === compactThumbSlot) {
                if (ev.actionMasked == MotionEvent.ACTION_UP) {
                    setFeedCompactMode(false, fromScroll = false)
                }
                return@setOnTouchListener true
            }
            doubleTapDetector.onTouchEvent(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    swipeStartX = ev.x
                    swipeStartY = ev.y
                    swipeLocked = false
                    swipeIsLeft = ev.x < (playerView.width.coerceAtLeast(1) * 0.5f)
                    val curBr = activity?.window?.attributes?.screenBrightness ?: -1f
                    swipeInitBrightness = if (curBr in 0.01f..1f) curBr else 0.55f
                    val am = audioManager
                    swipeMaxVolume = am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 15
                    swipeInitVolume = am?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: (swipeMaxVolume / 2)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.x - swipeStartX
                    val dy = swipeStartY - ev.y // upward = positive
                    if (!swipeLocked && abs(dy) > touchSlop * 1.4f && abs(dy) > abs(dx) * 1.5f) {
                        swipeLocked = true
                        playerView.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (swipeLocked) {
                        val h = playerView.height.coerceAtLeast(160).toFloat()
                        val fracDelta = dy / (h * 0.72f)
                        if (swipeIsLeft) {
                            val nextBr = (swipeInitBrightness + fracDelta).coerceIn(0.05f, 1.0f)
                            activity?.window?.let { win ->
                                val lp = win.attributes
                                lp.screenBrightness = nextBr
                                win.attributes = lp
                            }
                            showGestureHud("☀ Brightness ${(nextBr * 100f).roundToInt()}%")
                        } else {
                            val am = audioManager
                            if (am != null) {
                                val nextVol = (swipeInitVolume + fracDelta * swipeMaxVolume).roundToInt().coerceIn(0, swipeMaxVolume)
                                am.setStreamVolume(AudioManager.STREAM_MUSIC, nextVol, 0)
                                val pct = ((nextVol.toFloat() / swipeMaxVolume.toFloat()) * 100f).roundToInt()
                                showGestureHud("🔊 Volume $pct%")
                            }
                        }
                        return@setOnTouchListener true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val consumed = swipeLocked
                    swipeLocked = false
                    if (consumed) return@setOnTouchListener true
                }
            }
            false
        }

        btnVersionSwitch = Button(ctx).apply {
            text = "4K ▾"
            isAllCaps = false
            textSize = 11.5f
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            background = AppConfig.roundedBg(ctx, AppConfig.getPalette(ctx).primary, 12)
            setTextColor(AppConfig.getPalette(ctx).onPrimary)
            setPadding(AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 5, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 5, false))
            visibility = View.GONE
            setOnClickListener {
                val active = currentPlayingEntry
                if (active != null && active.sourceType == MediaSourceType.KINO && active.versions.size >= 2) {
                    val curPos = if (::player.isInitialized) player.currentPosition.coerceAtLeast(0L) else 0L
                    showKinoVersionPicker(active, switchAtPosMs = curPos)
                }
            }
        }

        btnAspectMode = Button(ctx).apply {
            text = "Fit"
            isAllCaps = false
            textSize = 11.5f
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            background = AppConfig.roundedBg(ctx, 0x99000000.toInt(), 12)
            setTextColor(Color.WHITE)
            setPadding(AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 5, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 5, false))
            setOnClickListener { cycleAspectMode() }
        }

        btnAudioTrack = Button(ctx).apply {
            text = "Audio"
            isAllCaps = false
            textSize = 11.5f
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            background = AppConfig.roundedBg(ctx, 0x99000000.toInt(), 12)
            setTextColor(Color.WHITE)
            setPadding(AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 5, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 5, false))
            setOnClickListener { cycleAudioTrack() }
        }

        videoTopRightRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        videoTopRightRow.addView(btnVersionSwitch, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 6, false) })
        videoTopRightRow.addView(btnAspectMode, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 6, false) })
        videoTopRightRow.addView(btnAudioTrack, LinearLayout.LayoutParams(-2, -2))

        btnInPlayerFullscreen = ImageButton(ctx).apply {
            VektorIcons.set(this, R.drawable.ic_fullscreen)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = AppConfig.roundedBg(ctx, 0x88000000.toInt(), 12)
            setColorFilter(Color.WHITE)
            setOnClickListener { toggleFullscreen() }
        }
        btnCollapseVideo = ImageButton(ctx).apply {
            VektorIcons.set(this, R.drawable.ic_close)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = AppConfig.roundedBg(ctx, 0x88000000.toInt(), 12)
            setColorFilter(Color.WHITE)
            setOnClickListener { collapsePlayerPanel(stopVideo = true) }
        }
        btnVideoRadio = ImageButton(ctx).apply {
            VektorIcons.set(this, R.drawable.ic_radio)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            val rPad = AppConfig.dp(ctx, 6, false)
            setPadding(rPad, rPad, rPad, rPad)
            background = AppConfig.roundedBg(ctx, 0x88000000.toInt(), 12)
            setColorFilter(Color.WHITE)
            contentDescription = "Start Mix / Radio"
            setOnClickListener { startRadioMixFromCurrent() }
        }

        videoContainer.addView(playerView, FrameLayout.LayoutParams(-1, -1))
        videoContainer.addView(gestureHudText, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        videoTopRightRow.addView(
            btnVideoRadio,
            LinearLayout.LayoutParams(AppConfig.dp(ctx, 34, false), AppConfig.dp(ctx, 34, false)).apply {
                marginStart = AppConfig.dp(ctx, 6, false)
            }
        )
        videoContainer.addView(
            videoTopRightRow,
            FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
                val m = AppConfig.dp(ctx, 10, false)
                setMargins(m, m, m, m)
            }
        )
        videoContainer.addView(
            btnCollapseVideo,
            FrameLayout.LayoutParams(AppConfig.dp(ctx, 34, false), AppConfig.dp(ctx, 34, false), Gravity.TOP or Gravity.START).apply {
                val m = AppConfig.dp(ctx, 10, false)
                setMargins(m, m, m, m)
            }
        )
        videoContainer.addView(
            btnInPlayerFullscreen,
            FrameLayout.LayoutParams(AppConfig.dp(ctx, 38, false), AppConfig.dp(ctx, 38, false), Gravity.BOTTOM or Gravity.END).apply {
                val m = AppConfig.dp(ctx, 10, false)
                setMargins(m, m, m, m)
            }
        )

        // Kino TV v4.9.0 Web Series Last-15s "Up Next" Auto-Play Capsule
        kinoUpNextCapsule = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            background = AppConfig.roundedBg(ctx, 0xE60F172A.toInt(), 16, 0x8838BDF8.toInt())
            val ph = AppConfig.dp(ctx, 10, false)
            val pv = AppConfig.dp(ctx, 6, false)
            setPadding(ph, pv, ph, pv)
        }
        kinoUpNextTitle = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 11.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        kinoUpNextPlayBtn = Button(ctx).apply {
            text = "Play Now"
            isAllCaps = false
            textSize = 11f
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            background = AppConfig.roundedBg(ctx, AppConfig.getPalette(ctx).primary, 10)
            setTextColor(AppConfig.getPalette(ctx).onPrimary)
            setPadding(AppConfig.dp(ctx, 9, false), AppConfig.dp(ctx, 4, false), AppConfig.dp(ctx, 9, false), AppConfig.dp(ctx, 4, false))
            setOnClickListener {
                kinoUpNextCapsule.isVisible = false
                swcNext()
            }
        }
        val btnUpNextCancel = Button(ctx).apply {
            text = "✕"
            isAllCaps = false
            textSize = 11f
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setTextColor(0xFFCBD5E1.toInt())
            background = AppConfig.roundedBg(ctx, 0x44FFFFFF, 10)
            setPadding(AppConfig.dp(ctx, 7, false), AppConfig.dp(ctx, 4, false), AppConfig.dp(ctx, 7, false), AppConfig.dp(ctx, 4, false))
            setOnClickListener {
                upNextDismissedForUrl = currentPlayingUrl
                kinoUpNextCapsule.isVisible = false
            }
        }
        kinoUpNextCapsule.addView(kinoUpNextTitle, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = AppConfig.dp(ctx, 8, false) })
        kinoUpNextCapsule.addView(kinoUpNextPlayBtn, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 6, false) })
        kinoUpNextCapsule.addView(btnUpNextCancel, LinearLayout.LayoutParams(-2, -2))
        videoContainer.addView(
            kinoUpNextCapsule,
            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                setMargins(AppConfig.dp(ctx, 12, false), 0, AppConfig.dp(ctx, 56, false), AppConfig.dp(ctx, 12, false))
            }
        )

        // Sync Fit, Audio, Version, Fullscreen & Close buttons automatically with ExoPlayer's play/pause & seek bar visibility!
        playerView.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
            setVideoOverlayControlsVisible(visibility == View.VISIBLE && !isPanelTheatreMode, animate = true)
        })
        setVideoOverlayControlsVisible(true, animate = false)

        val swipeUpThreshold = AppConfig.dp(ctx, 32, false).toFloat()
        val swipeHorizThreshold = AppConfig.dp(ctx, 56, false).toFloat()
        musicControlCard = object : LinearLayout(ctx) {
            private var downX = 0f
            private var downY = 0f
            private var startedInLyrics = false
            private var startedInSeek = false
            private var swipeTriggered = false
            private var lastTapMs = 0L

            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = ev.rawX
                        downY = ev.rawY
                        swipeTriggered = false
                        startedInLyrics = isLyricsPanelOpen && ::lyricsPanelScroll.isInitialized && lyricsPanelScroll.isVisible && run {
                            val loc = IntArray(2)
                            lyricsPanelScroll.getLocationOnScreen(loc)
                            ev.rawX >= loc[0] && ev.rawX <= loc[0] + lyricsPanelScroll.width &&
                                ev.rawY >= loc[1] && ev.rawY <= loc[1] + lyricsPanelScroll.height
                        }
                        startedInSeek = ::musicSeek.isInitialized && run {
                            val loc = IntArray(2)
                            musicSeek.getLocationOnScreen(loc)
                            ev.rawY >= loc[1] - 18 && ev.rawY <= loc[1] + musicSeek.height + 18
                        }
                    }
                    MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                        val dyUp = downY - ev.rawY
                        val dx = ev.rawX - downX
                        val dxAbs = kotlin.math.abs(dx)
                        val dyAbs = kotlin.math.abs(dyUp)
                        if (!swipeTriggered && !startedInSeek) {
                            val allowUp = !startedInLyrics || !lyricsPanelScroll.canScrollVertically(1)
                            if (!isFeedCompactMode && allowUp && dyUp >= swipeUpThreshold && dyUp > dxAbs * 1.15f) {
                                swipeTriggered = true
                                setFeedCompactMode(true, fromScroll = false)
                                val cancel = MotionEvent.obtain(ev)
                                cancel.action = MotionEvent.ACTION_CANCEL
                                super.dispatchTouchEvent(cancel)
                                cancel.recycle()
                                return true
                            }
                            if (ev.actionMasked == MotionEvent.ACTION_UP && dxAbs >= swipeHorizThreshold && dxAbs > dyAbs * 1.35f) {
                                swipeTriggered = true
                                if (dx < 0f) swcNext() else swcPrev()
                                val cancel = MotionEvent.obtain(ev)
                                cancel.action = MotionEvent.ACTION_CANCEL
                                super.dispatchTouchEvent(cancel)
                                cancel.recycle()
                                return true
                            }
                        }
                        if (ev.actionMasked == MotionEvent.ACTION_UP && !swipeTriggered && !startedInSeek && !startedInLyrics && dxAbs < 14f && dyAbs < 14f) {
                            val now = System.currentTimeMillis()
                            if (now - lastTapMs in 40L..320L) {
                                lastTapMs = 0L
                                swcPlayPause()
                            } else {
                                lastTapMs = now
                            }
                        }
                    }
                }
                return super.dispatchTouchEvent(ev)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
            isClickable = true
        }
        musicArt = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            VektorIcons.set(this, R.drawable.ic_music_note)
            clipToOutline = true
        }
        musicTitle = TextView(ctx).apply {
            text = "Search & Tap a Song"
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        musicArtist = TextView(ctx).apply {
            text = "Music • Autoplay Radio"
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        val seekRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        musicTimeCur = TextView(ctx).apply { text = "0:00" }
        musicTimeTotal = TextView(ctx).apply { text = "--:--" }
        musicSeek = SeekBar(ctx).apply {
            styleSlimSeekBar(ctx, this)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser && ::player.isInitialized) player.seekTo(p * 1000L)
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        seekRow.addView(musicTimeCur)
        seekRow.addView(musicSeek, LinearLayout.LayoutParams(0, -2, 1f))
        seekRow.addView(musicTimeTotal)

        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        btnMusicShuffle = makeMusicIcon(ctx, R.drawable.ic_shuffle) {
            isMusicShuffleEnabled = !isMusicShuffleEnabled
            refreshShuffleLyricsBtnStyles()
            if (isMusicShuffleEnabled && currentPlayingList.size > 2) {
                val active = currentPlayingEntry
                val rest = currentPlayingList.filter { it.url != active?.url }.shuffled()
                currentPlayingList = if (active != null) listOf(active) + rest else rest
                currentPlayingIndex = 0
                showTransientStatus("Shuffle ON • Queue Mixed")
            } else {
                showTransientStatus(if (isMusicShuffleEnabled) "Shuffle ON" else "Shuffle OFF")
            }
        }
        btnMusicDislike = makeMusicIcon(ctx, R.drawable.ic_thumb_down) {
            val key = (currentPlayingEntry ?: previewMusicEntry)?.url.orEmpty()
            if (key.isNotBlank()) {
                val cur = AppConfig.getTrackReaction(ctx, key)
                val next = if (cur == -1) 0 else -1
                AppConfig.setTrackReaction(ctx, key, next)
                refreshShuffleLyricsBtnStyles()
                if (next == -1) { showTransientStatus("Disliked • Skipping..."); swcNext() }
            }
        }
        btnMusicPrev = makeMusicIcon(ctx, R.drawable.ic_prev) { swcPrev() }
        btnMusicPlayPause = makeMusicIcon(ctx, R.drawable.ic_media) { swcPlayPause() }
        btnMusicNext = makeMusicIcon(ctx, R.drawable.ic_next) { swcNext() }
        btnMusicLike = makeMusicIcon(ctx, R.drawable.ic_thumb_up) {
            val key = (currentPlayingEntry ?: previewMusicEntry)?.url.orEmpty()
            if (key.isNotBlank()) {
                val cur = AppConfig.getTrackReaction(ctx, key)
                val next = if (cur == 1) 0 else 1
                AppConfig.setTrackReaction(ctx, key, next)
                refreshShuffleLyricsBtnStyles()
                showTransientStatus(if (next == 1) "Liked song" else "Removed like")
            }
        }
        btnMusicLyrics = makeMusicIcon(ctx, R.drawable.ic_lyrics) {
            isLyricsPanelOpen = !isLyricsPanelOpen
            refreshShuffleLyricsBtnStyles()
            if (::lyricsPanelScroll.isInitialized) {
                lyricsPanelScroll.isVisible = isLyricsPanelOpen
                musicArt.isVisible = !isLyricsPanelOpen
                val targetH = if (isLyricsPanelOpen) {
                    val avail = ((mediaRoot.height.takeIf { it > 200 } ?: AppConfig.dp(ctx, 560, false)) * 0.28f).toInt()
                    avail.coerceIn(AppConfig.dp(ctx, 132, false), AppConfig.dp(ctx, 210, false))
                } else AppConfig.dp(ctx, 128, false)
                (lyricsPanelScroll.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                    lp.height = targetH
                    lyricsPanelScroll.layoutParams = lp
                }
            }
            if (isLyricsPanelOpen) fetchAndRenderLyricsForCurrentTrack()
        }
        val mBtnSz = AppConfig.dp(ctx, 40)
        val mGap = AppConfig.dp(ctx, 10)
        btnRow.addView(btnMusicDislike, LinearLayout.LayoutParams(mBtnSz, mBtnSz).apply { marginEnd = mGap })
        btnRow.addView(btnMusicPrev, LinearLayout.LayoutParams(mBtnSz, mBtnSz).apply { marginEnd = mGap })
        btnRow.addView(btnMusicPlayPause, LinearLayout.LayoutParams(AppConfig.dp(ctx, 50), AppConfig.dp(ctx, 50)).apply { marginEnd = mGap })
        btnRow.addView(btnMusicNext, LinearLayout.LayoutParams(mBtnSz, mBtnSz).apply { marginEnd = mGap })
        btnRow.addView(btnMusicLike, LinearLayout.LayoutParams(mBtnSz, mBtnSz))

        lyricsPanelBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 10, false))
        }
        lyricsPanelScroll = ScrollView(ctx).apply {
            visibility = View.GONE
            isVerticalScrollBarEnabled = false
            addView(lyricsPanelBox, ViewGroup.LayoutParams(-1, -2))
        }

        val musicTopHeader = FrameLayout(ctx)
        val artSz = AppConfig.dp(ctx, 96)
        musicTopHeader.addView(musicArt, FrameLayout.LayoutParams(artSz, artSz, Gravity.CENTER_HORIZONTAL))
        val hdrBtnSz = AppConfig.dp(ctx, 44, false)
        val hdrPad = AppConfig.dp(ctx, 10, false)
        btnMusicShuffle.setPadding(hdrPad, hdrPad, hdrPad, hdrPad)
        btnMusicLyrics.setPadding(hdrPad, hdrPad, hdrPad, hdrPad)
        musicTopHeader.addView(lyricsPanelScroll, FrameLayout.LayoutParams(-1, AppConfig.dp(ctx, 140, false), Gravity.CENTER_HORIZONTAL).apply {
            topMargin = AppConfig.dp(ctx, 50, false)
            marginStart = AppConfig.dp(ctx, 4, false)
            marginEnd = AppConfig.dp(ctx, 4, false)
        })
        // Shuffle + Lyrics paired together on top-left (2x tap area), Close (×) separate on top-right
        musicTopHeader.addView(
            btnMusicShuffle,
            FrameLayout.LayoutParams(hdrBtnSz, hdrBtnSz, Gravity.TOP or Gravity.START)
        )
        musicTopHeader.addView(
            btnMusicLyrics,
            FrameLayout.LayoutParams(hdrBtnSz, hdrBtnSz, Gravity.TOP or Gravity.START).apply {
                marginStart = AppConfig.dp(ctx, 52, false)
            }
        )
        btnMusicRadio = ImageButton(ctx).apply {
            VektorIcons.set(this, R.drawable.ic_radio)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(hdrPad, hdrPad, hdrPad, hdrPad)
            contentDescription = "Start Mix / Radio"
            setOnClickListener { startRadioMixFromCurrent() }
        }
        musicTopHeader.addView(
            btnMusicRadio,
            FrameLayout.LayoutParams(hdrBtnSz, hdrBtnSz, Gravity.TOP or Gravity.END).apply {
                marginEnd = hdrBtnSz + AppConfig.dp(ctx, 8, false)
            }
        )
        btnCollapseMusic = ImageButton(ctx).apply {
            VektorIcons.set(this, R.drawable.ic_close)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(hdrPad, hdrPad, hdrPad, hdrPad)
            setOnClickListener { collapsePlayerPanel(stopVideo = false) }
        }
        musicTopHeader.addView(
            btnCollapseMusic,
            FrameLayout.LayoutParams(hdrBtnSz, hdrBtnSz, Gravity.TOP or Gravity.END)
        )
        musicControlCard.addView(musicTopHeader, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 6, false) })
        musicControlCard.addView(musicTitle, LinearLayout.LayoutParams(-1, -2))
        musicControlCard.addView(musicArtist, LinearLayout.LayoutParams(-1, -2))
        musicControlCard.addView(seekRow, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = AppConfig.dp(ctx, 6, false)
            bottomMargin = AppConfig.dp(ctx, 6, false)
        })
        musicControlCard.addView(btnRow)
        // Swipe UP handled globally in musicControlCard.dispatchTouchEvent (covers buttons + all empty space)

        statusText = TextView(ctx).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        continueWatchingBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        continueWatchingLabel = TextView(ctx).apply {
            text = "Continue Watching"
            maxLines = 1
        }
        continueWatchingRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val cwScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(continueWatchingRow, ViewGroup.LayoutParams(-2, -2))
        }
        continueWatchingBox.addView(continueWatchingLabel)
        continueWatchingBox.addView(cwScroll, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 4, false) })

        listAdapter = SimpleMediaAdapter(ctx, lifecycleScope, thumbCache) { list, index ->
            val chosen = list.getOrNull(index) ?: return@SimpleMediaAdapter
            val isKinoContainer = chosen.sourceType == MediaSourceType.KINO &&
                (chosen.url.startsWith("__kino_season__:") ||
                    (chosen.isSeriesCollection && chosen.collectionItems.isNotEmpty()) ||
                    (chosen.isMovieCollection && chosen.collectionItems.isNotEmpty()))
            if (!isKinoContainer) {
                currentPlayingList = list
                currentPlayingIndex = index
            }
            if (chosen.sourceType == MediaSourceType.KINO) {
                openKinoEntry(chosen)
            } else {
                playEntry(chosen)
            }
        }
        recycler = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            adapter = listAdapter
            setHasFixedSize(true)
            setItemViewCacheSize(40)
            overScrollMode = View.OVER_SCROLL_NEVER
            isNestedScrollingEnabled = false
            itemAnimator = null
            recycledViewPool.setMaxRecycledViews(0, 48)
            recycledViewPool.setMaxRecycledViews(1, 32)
        }

        driveFitBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        driveFitLabel = TextView(ctx).apply {
            text = "Fits Your Drive"
            maxLines = 1
        }
        driveFitRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val dfScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(driveFitRow, ViewGroup.LayoutParams(-2, -2))
        }
        driveFitBox.addView(driveFitLabel)
        driveFitBox.addView(dfScroll, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 4, false) })

        // Account Sync Indicator Row (YouTube & Music)
        accountStatusRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 4, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 4, false))
        }
        accountDotView = View(ctx)
        accountStatusText = TextView(ctx).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        accountActionBtn = Button(ctx).apply {
            text = "Sign In"
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 3, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 3, false))
            setOnClickListener {
                val hasCookies = AppConfig.hasYouTubeCookieAuth(ctx)
                val isSynced = tabPersonalizedState[currentTab] == true
                if (hasCookies && isSynced) {
                    tabCache.remove(currentTab)
                    playlistCache.remove(currentTab)
                    loadDefaultFeedForTab(isMusic = currentTab == MediaSourceType.YT_MUSIC)
                } else {
                    (activity as? MainActivity)?.requestGoogleAccountLogin(forceSwitch = hasCookies)
                }
            }
        }
        accountStatusRow.addView(accountDotView, LinearLayout.LayoutParams(AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 8, false)).apply {
            marginEnd = AppConfig.dp(ctx, 7, false)
        })
        accountStatusRow.addView(accountStatusText, LinearLayout.LayoutParams(0, -2, 1f).apply {
            marginEnd = AppConfig.dp(ctx, 6, false)
        })
        accountStatusRow.addView(accountActionBtn, LinearLayout.LayoutParams(-2, -2))

        // Music Dedicated Mode Switcher: For You | Your Playlists
        musicModeRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        btnMusicForYou = makeCompactBtn(ctx, "For You") {
            musicShowPlaylistsPanel = false
            activePlaylistBrowseId = null
            if (isFeedCompactMode) setFeedCompactMode(false, fromScroll = false)
            updateMusicModeView()
        }
        btnMusicPlaylistsTab = makeCompactBtn(ctx, "Playlists") {
            musicShowPlaylistsPanel = true
            activePlaylistBrowseId = null
            if (isFeedCompactMode) setFeedCompactMode(false, fromScroll = false)
            updateMusicModeView()
        }
        musicModeRow.addView(btnMusicForYou, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = gap })
        musicModeRow.addView(btnMusicPlaylistsTab, LinearLayout.LayoutParams(0, -2, 1f))

        // Active Playlist Header Bar (Back + Playlist Title)
        activePlaylistHeaderRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 4, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 4, false))
        }
        btnPlaylistBack = makeCompactBtn(ctx, "← Back") {
            activePlaylistBrowseId = null
            if (currentTab == MediaSourceType.YT_MUSIC) {
                updateMusicModeView()
            } else {
                activePlaylistHeaderRow.isVisible = false
                renderPlaylistChips(currentTab)
                listAdapter.submit(tabCache[currentTab].orEmpty())
            }
        }.apply {
            background = AppConfig.floatingSurfaceBg(ctx, AppConfig.getPalette(ctx), 999)
            setPadding(AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 5, false), AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 5, false))
        }
        activePlaylistHeaderTitle = TextView(ctx).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        activePlaylistHeaderRow.addView(btnPlaylistBack, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 8, false) })
        activePlaylistHeaderRow.addView(activePlaylistHeaderTitle, LinearLayout.LayoutParams(0, -2, 1f))

        // Kino Inline Drill-Down Breadcrumb Bar (TV-Style Series -> Seasons -> Episodes inside same grid!)
        kinoBreadcrumbRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(AppConfig.dp(ctx, 3, false), 0, AppConfig.dp(ctx, 10, false), 0)
        }
        btnKinoBack = makeCompactBtn(ctx, "← Back") {
            navigateKinoBack()
        }
        kinoBreadcrumbTitle = TextView(ctx).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
        }
        kinoBreadcrumbRow.addView(btnKinoBack, LinearLayout.LayoutParams(-2, AppConfig.dp(ctx, 26, true)).apply { marginEnd = AppConfig.dp(ctx, 8, false) })
        kinoBreadcrumbRow.addView(kinoBreadcrumbTitle, LinearLayout.LayoutParams(0, -2, 1f))

        // Dedicated Full Playlists Panel for Music Tab
        musicPlaylistsListBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, AppConfig.dp(ctx, 4, false), 0, AppConfig.dp(ctx, 12, false))
        }
        offlineMixBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val pad = AppConfig.dp(ctx, 10, false)
            setPadding(pad, AppConfig.dp(ctx, 6, false), pad, AppConfig.dp(ctx, 16, false))
        }
        offlineMixPanel = ScrollView(ctx).apply {
            visibility = View.GONE
            addView(offlineMixBox, ViewGroup.LayoutParams(-1, -2))
        }
        musicPlaylistsPanel = ScrollView(ctx).apply {
            visibility = View.GONE
            addView(musicPlaylistsListBox, ViewGroup.LayoutParams(-1, -2))
            setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
                if (isFullscreen || currentTab != MediaSourceType.YT_MUSIC) return@setOnScrollChangeListener
                val thresh = AppConfig.dp(ctx, 18, false)
                if (scrollY > oldScrollY && scrollY >= thresh && !isFeedCompactMode) {
                    setFeedCompactMode(true, fromScroll = true)
                } else if (scrollY <= 4 && oldScrollY > 4 && isFeedCompactMode) {
                    setFeedCompactMode(false, fromScroll = true)
                }
            }
        }

        // Compact Mini-Player Bar (shown when user swipes up on Music or YouTube list!)
        compactPlayerCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            val ph = AppConfig.dp(ctx, 8, false)
            val pv = AppConfig.dp(ctx, 7, false)
            setPadding(ph, pv, ph, pv)
        }
        val onCompactBarOpenAction: () -> Unit = {
            if (!isFeedCompactMode && currentTab != MediaSourceType.YT_MUSIC && currentPlayingEntry?.sourceType == MediaSourceType.YT_MUSIC) {
                switchTab(MediaSourceType.YT_MUSIC)
            } else {
                setFeedCompactMode(false, fromScroll = false)
            }
        }
        compactThumbSlot = FrameLayout(ctx).apply {
            clipToOutline = true
            setOnClickListener { onCompactBarOpenAction() }
        }
        compactArt = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            VektorIcons.set(this, R.drawable.ic_music_note)
        }
        compactThumbSlot.addView(compactArt, FrameLayout.LayoutParams(-1, -1))

        val compactRightCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        val compactTopRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        compactTitle = TextView(ctx).apply {
            text = "Now Playing"
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setOnClickListener { onCompactBarOpenAction() }
        }
        btnCompactPrev = makeMusicIcon(ctx, R.drawable.ic_prev) { swcPrev() }
        btnCompactPlayPause = makeMusicIcon(ctx, R.drawable.ic_media) { swcPlayPause() }
        btnCompactNext = makeMusicIcon(ctx, R.drawable.ic_next) { swcNext() }
        btnCompactExpand = Button(ctx).apply {
            text = "▲"
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            textSize = 11f
            setPadding(AppConfig.dp(ctx, 7, false), AppConfig.dp(ctx, 2, false), AppConfig.dp(ctx, 7, false), AppConfig.dp(ctx, 2, false))
            setOnClickListener { onCompactBarOpenAction() }
        }
        val cBtnSz = AppConfig.dp(ctx, 30, false)
        val cPlaySz = AppConfig.dp(ctx, 34, false)
        compactTopRow.addView(compactTitle, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = AppConfig.dp(ctx, 6, false) })
        compactTopRow.addView(btnCompactPrev, LinearLayout.LayoutParams(cBtnSz, cBtnSz).apply { marginEnd = AppConfig.dp(ctx, 4, false) })
        compactTopRow.addView(btnCompactPlayPause, LinearLayout.LayoutParams(cPlaySz, cPlaySz).apply { marginEnd = AppConfig.dp(ctx, 4, false) })
        compactTopRow.addView(btnCompactNext, LinearLayout.LayoutParams(cBtnSz, cBtnSz).apply { marginEnd = AppConfig.dp(ctx, 5, false) })
        compactTopRow.addView(btnCompactExpand, LinearLayout.LayoutParams(-2, AppConfig.dp(ctx, 28, false)))

        val compactSeekRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        compactTimeCur = TextView(ctx).apply { text = "0:00" }
        compactTimeTotal = TextView(ctx).apply { text = "--:--" }
        compactSeek = SeekBar(ctx).apply {
            styleSlimSeekBar(ctx, this)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser && ::player.isInitialized) player.seekTo(p * 1000L)
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        compactSeekRow.addView(compactTimeCur)
        compactSeekRow.addView(compactSeek, LinearLayout.LayoutParams(0, -2, 1f))
        compactSeekRow.addView(compactTimeTotal)

        compactRightCol.addView(compactTopRow, LinearLayout.LayoutParams(-1, -2))
        compactRightCol.addView(compactSeekRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 2, false) })

        compactPlayerCard.addView(
            compactThumbSlot,
            LinearLayout.LayoutParams(AppConfig.dp(ctx, 54, false), AppConfig.dp(ctx, 54, false)).apply {
                marginEnd = AppConfig.dp(ctx, 9, false)
            }
        )
        compactPlayerCard.addView(compactRightCol, LinearLayout.LayoutParams(0, -2, 1f))

        // Slim restore pill when compact mode is active with no track playing
        compactRestoreChip = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 4, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 4, false))
            setOnClickListener { setFeedCompactMode(false, fromScroll = false) }
        }
        compactRestoreText = TextView(ctx).apply {
            text = "▼ Show Search & Recently Played"
            maxLines = 1
        }
        compactRestoreChip.addView(compactRestoreText)

        // Attach swipe-up / scroll collapse & expand behavior for Music & YouTube lists!
        var dragAccumDy = 0
        val collapseScrollThresh = AppConfig.dp(ctx, 10, false)
        recycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    dragAccumDy = 0
                }
            }

            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (isFullscreen) return
                if (dy > 0) {
                    dragAccumDy += dy
                    if (!isFeedCompactMode && dragAccumDy >= collapseScrollThresh) {
                        setFeedCompactMode(true, fromScroll = true)
                    }
                } else if (dy < 0) {
                    dragAccumDy = 0
                    if (isFeedCompactMode && !rv.canScrollVertically(-1)) {
                        setFeedCompactMode(false, fromScroll = true)
                    }
                }
            }
        })

        // Single sleek horizontal pill row: Continue/Recent + Fits Your Drive (all minimised by default)
        kinoContinuePill = Button(ctx).apply {
            text = "Continue ▾"
            isAllCaps = false
            visibility = View.GONE
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(AppConfig.dp(ctx, 11, false), AppConfig.dp(ctx, 5, false), AppConfig.dp(ctx, 11, false), AppConfig.dp(ctx, 5, false))
            setOnClickListener {
                expandedShelfKey = if (expandedShelfKey == "continue") null else "continue"
                syncShelfPillsVisibility()
            }
        }
        driveFitPill = Button(ctx).apply {
            text = "Fits Drive ▾"
            isAllCaps = false
            visibility = View.GONE
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(AppConfig.dp(ctx, 11, false), AppConfig.dp(ctx, 5, false), AppConfig.dp(ctx, 11, false), AppConfig.dp(ctx, 5, false))
            setOnClickListener {
                expandedShelfKey = if (expandedShelfKey == "drivefit") null else "drivefit"
                if (activeNavEtaMin > 0) {
                    userCollapsedDriveFitInNav = (expandedShelfKey != "drivefit")
                }
                syncShelfPillsVisibility()
            }
        }
        shelfPillsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            addView(kinoContinuePill, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 8, false) })
            addView(driveFitPill, LinearLayout.LayoutParams(-2, -2))
        }

        // Clipping slide wrappers for true physical swipe-up / swipe-down motion (zero fade/disappear!)
        val uniformGap = AppConfig.dp(ctx, 6, false)
        collapsibleHeaderWrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = true
            clipToPadding = true
            addView(searchBar, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = uniformGap })
            addView(suggestBox, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = uniformGap })
            addView(playlistChipsScroll, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = uniformGap })
            addView(activePlaylistHeaderRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = uniformGap })
        }
        collapsibleShelfWrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = true
            clipToPadding = true
            addView(statusText, LinearLayout.LayoutParams(-1, -2))
            addView(shelfPillsRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = uniformGap })
            addView(driveFitBox, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = uniformGap })
            addView(continueWatchingBox, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = uniformGap })
        }

        mediaRoot.addView(tabBar, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = uniformGap })
        mediaRoot.addView(musicModeRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = uniformGap })
        mediaRoot.addView(collapsibleHeaderWrap, LinearLayout.LayoutParams(-1, -2))
        mediaRoot.addView(compactRestoreChip, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = uniformGap })
        mediaRoot.addView(compactPlayerCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = uniformGap })
        mediaRoot.addView(videoContainer, LinearLayout.LayoutParams(-1, AppConfig.dp(ctx, 210, false)).apply { bottomMargin = uniformGap })
        mediaRoot.addView(musicControlCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = uniformGap })
        statusText.isVisible = false
        mediaRoot.addView(collapsibleShelfWrap, LinearLayout.LayoutParams(-1, -2))
        mediaRoot.addView(kinoBreadcrumbRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 6, false) })
        mediaRoot.addView(musicPlaylistsPanel, LinearLayout.LayoutParams(-1, 0, 1.0f))
        mediaRoot.addView(offlineMixPanel, LinearLayout.LayoutParams(-1, 0, 1.0f))
        mediaRoot.addView(recycler, LinearLayout.LayoutParams(-1, 0, 1.0f))

        // Coalesced zero-stutter video window scaling on layout change (zero work while Music is playing!)
        mediaRoot.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                if (::videoContainer.isInitialized && videoContainer.isVisible) {
                    mediaRoot.removeCallbacks(resizeRelayoutRunnable)
                    mediaRoot.post(resizeRelayoutRunnable)
                }
            }
        }

        // Pull any active navigation ETA from MainActivity
        (activity as? MainActivity)?.let { act ->
            activeNavEtaMin = act.activeNavEtaMinutes
            activeNavDestName = act.activeNavDestName
        }

        applyAppearance()
        // Always open Audio Music tab first in compact mini panel with last played playlist below
        switchTab(MediaSourceType.YT_MUSIC)
        val savedPlId = AppConfig.getLastMusicPlaylistId(ctx)
        val savedPlTitle = AppConfig.getLastMusicPlaylistTitle(ctx).ifBlank { "Playlist" }
        mediaRoot.post {
            if (!isAdded || currentTab != MediaSourceType.YT_MUSIC) return@post
            setFeedCompactMode(true, fromScroll = false)
            if (savedPlId == "__OFFLINE_DOWNLOADS__") {
                activePlaylistBrowseId = "__OFFLINE_DOWNLOADS__"
                musicShowPlaylistsPanel = false
                musicShowOfflineMixPanel = false
                val dlItems = OfflineMusicManager.listDownloadedEntries(ctx)
                if (dlItems.isNotEmpty()) {
                    listAdapter.submit(dlItems)
                    if (currentPlayingList.isEmpty()) currentPlayingList = dlItems
                    renderPlaylistChips(MediaSourceType.YT_MUSIC)
                    showTransientStatus(null)
                }
            } else if (savedPlId.isNotBlank()) {
                openAccountPlaylist(MediaSourceType.YT_MUSIC, MediaPlaylist(title = savedPlTitle, subtitle = "", browseId = savedPlId))
            }
        }
        uiHandler.removeCallbacks(seekTick)
        uiHandler.post(seekTick)
        if (AppConfig.isAutoResumeEnabled(ctx)) {
            uiHandler.postDelayed({
                if (!isAdded || currentPlayingEntry != null) return@postDelayed
                val c = context ?: return@postDelayed
                val last = AppConfig.getLastPlayedMedia(c) ?: return@postDelayed
                val savedPosMs = AppConfig.getLastMediaPosMs(c)
                val wasPlaying = AppConfig.getLastMediaWasPlaying(c)
                if (last.sourceType == MediaSourceType.YT_MUSIC) {
                    val idxInCur = currentPlayingList.indexOfFirst { it.url == last.url }
                    if (idxInCur >= 0) {
                        currentPlayingIndex = idxInCur
                    } else if (currentPlayingList.isEmpty()) {
                        currentPlayingList = listOf(last)
                        currentPlayingIndex = 0
                    }
                    playEntry(last, forcedSeekMs = savedPosMs.takeIf { it > 2000L }, autoPlay = wasPlaying)
                    mediaRoot.post {
                        if (isAdded && currentTab == MediaSourceType.YT_MUSIC) {
                            setFeedCompactMode(true, fromScroll = false)
                        }
                    }
                } else if (savedPlId.isBlank() && wasPlaying) {
                    if (currentTab != last.sourceType) switchTab(last.sourceType)
                    currentPlayingList = listOf(last)
                    currentPlayingIndex = 0
                    playEntry(last, forcedSeekMs = savedPosMs.takeIf { it > 2000L }, autoPlay = true)
                }
            }, 900L)
        }
        return mediaRoot
    }

    private fun showGestureHud(msg: String) {
        if (!::gestureHudText.isInitialized) return
        gestureHudText.text = msg
        gestureHudText.isVisible = true
        uiHandler.removeCallbacks(hideGestureHudRunnable)
        uiHandler.postDelayed(hideGestureHudRunnable, 950L)
    }

    fun setPanelResizing(resizing: Boolean) {
        if (isPanelResizing == resizing) return
        isPanelResizing = resizing
        if (!resizing && isAdded && ::mediaRoot.isInitialized) {
            if (::videoContainer.isInitialized && videoContainer.isVisible) {
                mediaRoot.removeCallbacks(resizeRelayoutRunnable)
                mediaRoot.postDelayed(resizeRelayoutRunnable, 50L)
            }
            recycler.post { updateDynamicGridColumns() }
        }
    }

    private fun updateDynamicGridColumns(tab: MediaSourceType = currentTab) {
        if (!isAdded || !::recycler.isInitialized) return
        val ctx = requireContext()
        val pxW = (recycler.width.takeIf { it > 120 }
            ?: mediaRoot.width.takeIf { it > 120 }
            ?: (resources.displayMetrics.widthPixels * (lastMediaSplitPct / 100f)).roundToInt())
        val dpW = pxW / resources.displayMetrics.density
        val spans = when (tab) {
            MediaSourceType.KINO -> (dpW / 155f).toInt().coerceIn(2, 5)
            MediaSourceType.YOUTUBE -> (dpW / 240f).toInt().coerceIn(1, 3)
            MediaSourceType.YT_MUSIC -> (dpW / 205f).toInt().coerceIn(1, 3)
        }
        val curLm = recycler.layoutManager as? GridLayoutManager
        if (curLm == null || curLm.spanCount != spans) {
            recycler.layoutManager = GridLayoutManager(ctx, spans)
        }
    }

    fun onMediaSplitWidthChanged(mediaWeightPct: Float, isSplitMode: Boolean) {
        lastMediaSplitPct = mediaWeightPct
        lastIsSplitMode = isSplitMode
        if (!isAdded || !::mediaRoot.isInitialized) return
        evaluatePanelTheatreMode(animate = true)
        recycler.post { updateDynamicGridColumns() }
    }

    private fun shouldUsePanelTheatreMode(wantVideoOverride: Boolean? = null): Boolean {
        if (isFullscreen || !lastIsSplitMode) return false
        val activeEntry = currentPlayingEntry
        val hasVideo = wantVideoOverride
            ?: (playerPanelExpanded && activeEntry != null && activeEntry.sourceType != MediaSourceType.YT_MUSIC)
        if (!hasVideo) return false
        // Smoothly enter Theatre Mode (centered widescreen video + black bars) when resized past half screen
        return if (isPanelTheatreMode) lastMediaSplitPct > 50.5f else lastMediaSplitPct > 52.0f
    }

    private fun evaluatePanelTheatreMode(animate: Boolean) {
        if (!isAdded || !::mediaRoot.isInitialized) return
        val shouldEnter = shouldUsePanelTheatreMode()
        if (shouldEnter != isPanelTheatreMode) {
            setPanelTheatreMode(shouldEnter, animate)
        }
    }

    private fun getPanelTheatreChromeViews(): List<View> {
        if (!::mediaRoot.isInitialized) return emptyList()
        val out = mutableListOf<View>()
        for (i in 0 until mediaRoot.childCount) {
            val child = mediaRoot.getChildAt(i)
            if (child !== videoContainer) out.add(child)
        }
        return out
    }

    private fun makeTheatreSurfaceBg(ctx: Context, fillColor: Int, strokeColor: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = AppConfig.dp(ctx, 16, false).toFloat()
            setColor(fillColor)
            setStroke(AppConfig.dp(ctx, 1, false), strokeColor)
        }
    }

    private fun glideVideoVerticallyFrom(oldTop: Int) {
        if (!isAdded || !::mediaRoot.isInitialized || !::videoContainer.isInitialized || oldTop < 0) return
        val observer = mediaRoot.viewTreeObserver
        observer.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (mediaRoot.viewTreeObserver.isAlive) {
                    mediaRoot.viewTreeObserver.removeOnPreDrawListener(this)
                }
                if (!isAdded || !videoContainer.isVisible) return true
                val dy = (oldTop - videoContainer.top).toFloat()
                if (abs(dy) > 2f) {
                    videoContainer.animate().cancel()
                    videoContainer.translationY = dy
                    videoContainer.animate()
                        .translationY(0f)
                        .setDuration(260L)
                        .setInterpolator(PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f))
                        .start()
                }
                return true
            }
        })
    }

    private fun setPanelTheatreMode(enter: Boolean, animate: Boolean) {
        if (!isAdded || !::mediaRoot.isInitialized || !::videoContainer.isInitialized) return
        panelTheatreAnim?.cancel()
        panelTheatreAnim = null
        compactSlideAnim?.cancel()
        compactSlideAnim = null
        videoContainer.animate().cancel()

        val chromeViews = getPanelTheatreChromeViews()
        chromeViews.forEach { it.animate().cancel() }

        isPanelTheatreMode = enter
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val allowAnim = animate && AppConfig.isSmoothAnimations(ctx) && mediaRoot.width > 0

        if (enter) {
            ensurePlayerViewHost(compact = false)
            videoContainer.isVisible = true
            videoContainer.alpha = 1f
            playerView.controllerAutoShow = false
            playerView.hideController()
            setVideoOverlayControlsVisible(false, animate = allowAnim)
            if (::kinoUpNextCapsule.isInitialized) kinoUpNextCapsule.isVisible = false
            if (::gestureHudText.isInitialized) gestureHudText.isVisible = false

            fun applyFinalTheatreLayout(oldTop: Int, glide: Boolean) {
                if (!isAdded || !isPanelTheatreMode) return
                chromeViews.forEach { v ->
                    v.isVisible = false
                    v.alpha = 1f
                }
                mediaRoot.gravity = Gravity.CENTER_VERTICAL
                mediaRoot.setPadding(0, 0, 0, 0)
                mediaRoot.clipToOutline = true
                mediaRoot.background = makeTheatreSurfaceBg(ctx, Color.BLACK, Color.TRANSPARENT)
                videoContainer.background = ColorDrawable(Color.BLACK)
                updateVideoContainerAspectHeight()
                if (glide && oldTop >= 0) {
                    glideVideoVerticallyFrom(oldTop)
                } else {
                    videoContainer.translationY = 0f
                }
            }

            if (!allowAnim) {
                applyFinalTheatreLayout(-1, glide = false)
                return
            }

            val visibleChrome = chromeViews.filter { it.isVisible }
            val startPadH = mediaRoot.paddingLeft
            val startPadV = mediaRoot.paddingTop
            val argb = ArgbEvaluator()
            var cancelled = false
            panelTheatreAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 240L
                interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    if (!isAdded) return@addUpdateListener
                    val t = anim.animatedValue as Float
                    val inv = 1f - t
                    val fill = argb.evaluate(t, p.surface, Color.BLACK) as Int
                    val stroke = argb.evaluate(t, p.outline, Color.TRANSPARENT) as Int
                    mediaRoot.background = makeTheatreSurfaceBg(ctx, fill, stroke)
                    val curPadH = (startPadH * inv).roundToInt()
                    val curPadV = (startPadV * inv).roundToInt()
                    mediaRoot.setPadding(curPadH, curPadV, curPadH, curPadV)
                    visibleChrome.forEach { it.alpha = inv }
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationCancel(animation: Animator) {
                        cancelled = true
                    }
                    override fun onAnimationEnd(animation: Animator) {
                        if (panelTheatreAnim === animation) panelTheatreAnim = null
                        if (cancelled || !isAdded || !isPanelTheatreMode) return
                        val oldTop = videoContainer.top
                        applyFinalTheatreLayout(oldTop, glide = true)
                    }
                })
                start()
            }
        } else {
            val oldTop = if (videoContainer.isVisible) videoContainer.top else -1
            playerView.controllerAutoShow = true
            mediaRoot.gravity = Gravity.TOP
            val pad = AppConfig.dp(ctx, 10)
            val padV = AppConfig.dp(ctx, 8)
            mediaRoot.setPadding(pad, padV, pad, padV)
            videoContainer.background = AppConfig.roundedBg(ctx, Color.BLACK, 12)

            if (::tabBarRef.isInitialized) tabBarRef.isVisible = true
            collapsibleHeaderWrap.isVisible = !isFeedCompactMode
            collapsibleShelfWrap.isVisible = !isFeedCompactMode
            if (::kinoBreadcrumbRow.isInitialized) {
                kinoBreadcrumbRow.isVisible = (currentTab == MediaSourceType.KINO && isKinoDrilledIn())
            }
            updateMusicModeView()
            updatePlayerPanelVisibility(animate = false, syncTheatre = false)
            if (videoContainer.isVisible) {
                updateVideoContainerAspectHeight()
            }

            if (!allowAnim) {
                mediaRoot.background = AppConfig.surfaceBg(ctx, p, 16)
                chromeViews.forEach { it.alpha = 1f }
                videoContainer.translationY = 0f
                return
            }

            val visibleChrome = chromeViews.filter { it.isVisible }
            visibleChrome.forEach { it.alpha = 0f }
            if (oldTop >= 0 && videoContainer.isVisible) {
                glideVideoVerticallyFrom(oldTop)
            } else {
                videoContainer.translationY = 0f
            }

            val argb = ArgbEvaluator()
            var cancelled = false
            panelTheatreAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 240L
                interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    if (!isAdded) return@addUpdateListener
                    val t = anim.animatedValue as Float
                    val fill = argb.evaluate(t, Color.BLACK, p.surface) as Int
                    val stroke = argb.evaluate(t, Color.TRANSPARENT, p.outline) as Int
                    mediaRoot.background = makeTheatreSurfaceBg(ctx, fill, stroke)
                    visibleChrome.forEach { it.alpha = t }
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationCancel(animation: Animator) {
                        cancelled = true
                    }
                    override fun onAnimationEnd(animation: Animator) {
                        if (panelTheatreAnim === animation) panelTheatreAnim = null
                        if (cancelled || !isAdded || isPanelTheatreMode) return
                        mediaRoot.background = AppConfig.surfaceBg(ctx, p, 16)
                        chromeViews.forEach { it.alpha = 1f }
                    }
                })
                start()
            }
        }
    }

    private fun computeTargetVideoHeightPx(): Int {
        if (!isAdded || !::mediaRoot.isInitialized) return 0
        val panelW = (mediaRoot.width - mediaRoot.paddingLeft - mediaRoot.paddingRight)
        if (panelW <= 0) return AppConfig.dp(requireContext(), 190, false)
        val ctx = requireContext()
        val panelH = (mediaRoot.height - mediaRoot.paddingTop - mediaRoot.paddingBottom).coerceAtLeast(360)
        val ratio = currentVideoAspectRatio.coerceIn(0.65f, 3.2f)
        val exactH = (panelW.toFloat() / ratio).roundToInt()
        val minH = AppConfig.dp(ctx, 104, false)
        val maxH = if (isPanelTheatreMode) {
            panelH.coerceAtLeast(minH + 24)
        } else {
            (panelH * 0.56f).roundToInt().coerceAtLeast(minH + 24)
        }
        return exactH.coerceIn(minH, maxH)
    }

    private fun updateVideoContainerAspectHeight() {
        if (!isAdded || isFullscreen || !::videoContainer.isInitialized || !::mediaRoot.isInitialized) return
        if (!videoContainer.isVisible) return
        val panelW = (mediaRoot.width - mediaRoot.paddingLeft - mediaRoot.paddingRight)
        if (panelW <= 0) return
        val ctx = requireContext()
        val targetH = computeTargetVideoHeightPx()
        val targetBottomMargin = if (isPanelTheatreMode) 0 else AppConfig.dp(ctx, 4, false)
        val lp = videoContainer.layoutParams as? LinearLayout.LayoutParams
        if (lp == null || lp.height != targetH || lp.weight != 0f || lp.bottomMargin != targetBottomMargin) {
            videoContainer.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                targetH,
                0f
            ).apply {
                bottomMargin = targetBottomMargin
            }
        }
        if (!isPanelResizing) {
            applyAdaptiveVideoResolutionCap(allowVariantReload = true)
        }
    }

    /**
     * Scales video quality smoothly to match the visible player size:
     * - Compact mini-player or narrow side panel -> 360p..480p
     * - Widened side panel -> 720p MAX (never >720p in side panel)
     * - Fullscreen -> 1080p
     */
    private fun setVideoOverlayControlsVisible(visible: Boolean, animate: Boolean) {
        if (!isAdded || !::videoTopRightRow.isInitialized || !::btnCollapseVideo.isInitialized || !::btnInPlayerFullscreen.isInitialized) return
        val views = listOf<View>(videoTopRightRow, btnCollapseVideo, btnInPlayerFullscreen)
        val allowAnim = animate && AppConfig.isSmoothAnimations(requireContext())
        for (v in views) {
            v.animate().cancel()
            if (visible) {
                if (!v.isVisible) {
                    v.alpha = 0f
                    v.isVisible = true
                }
                if (allowAnim) {
                    v.animate().alpha(1f).setDuration(160L).withEndAction(null).start()
                } else {
                    v.alpha = 1f
                }
            } else {
                if (allowAnim && v.isVisible) {
                    v.animate().alpha(0f).setDuration(200L).withEndAction {
                        if (isAdded) v.isVisible = false
                    }.start()
                } else {
                    v.alpha = 0f
                    v.isVisible = false
                }
            }
        }
    }

    private fun computeDesiredVideoMaxHeight(): Int {
        if (isFullscreen) {
            val baseFs = if (currentPlayingEntry?.sourceType == MediaSourceType.KINO) 2160 else 1080
            val ctx = context ?: return baseFs
            return if (AppConfig.isAutoVideoQualityByNetwork(ctx)) {
                minOf(baseFs, AppConfig.getNetworkCapMaxHeight(ctx))
            } else {
                baseFs
            }
        }
        if (isFeedCompactMode && currentTab != MediaSourceType.KINO) return 360
        if (!isAdded || !::mediaRoot.isInitialized) return 480
        val screenW = resources.displayMetrics.widthPixels.coerceAtLeast(1)
        val panelW = (mediaRoot.width - mediaRoot.paddingLeft - mediaRoot.paddingRight)
            .takeIf { it > 40 } ?: (screenW * 0.45f).roundToInt()
        val panelFrac = panelW.toFloat() / screenW.toFloat()
        val ratio = currentVideoAspectRatio.coerceIn(0.65f, 3.2f)
        val effH = (if (::videoContainer.isInitialized && videoContainer.height > 40) {
            videoContainer.height
        } else {
            (panelW.toFloat() / ratio).roundToInt()
        })
        val layoutCap = when {
            panelFrac <= 0.34f || effH <= 360 -> 360
            panelFrac <= 0.54f || effH <= 460 -> 480
            else -> 720
        }
        val ctx = context ?: return layoutCap
        return if (AppConfig.isAutoVideoQualityByNetwork(ctx)) {
            minOf(layoutCap, AppConfig.getNetworkCapMaxHeight(ctx))
        } else {
            layoutCap
        }
    }

    private fun applyAdaptiveVideoResolutionCap(allowVariantReload: Boolean = true) {
        if (!isAdded || !::player.isInitialized || isPanelResizing) return
        val activeEntryCheck = currentPlayingEntry
        if (activeEntryCheck == null || activeEntryCheck.sourceType == MediaSourceType.YT_MUSIC || !::videoContainer.isInitialized || !videoContainer.isVisible) {
            return
        }
        val capH = computeDesiredVideoMaxHeight()
        val capW = when (capH) {
            360 -> 640
            480 -> 854
            720 -> 1280
            1080 -> 1920
            else -> 3840
        }
        val vpW = if (isFullscreen) resources.displayMetrics.widthPixels else (mediaRoot.width - mediaRoot.paddingLeft - mediaRoot.paddingRight).coerceAtLeast(320)
        val vpH = if (isFullscreen) resources.displayMetrics.heightPixels else (if (::videoContainer.isInitialized && videoContainer.height > 40) videoContainer.height else (vpW * 9 / 16)).coerceAtLeast(180)
        val capChanged = (capH != lastAppliedVideoCapH)
        if (capChanged) {
            lastAppliedVideoCapH = capH
            player.trackSelectionParameters = player.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
                .setMaxVideoSize(capW, capH)
                .setViewportSize(vpW, vpH, false)
                .build()
        }

        val active = currentPlayingEntry ?: return

        // Kino adaptive scaling: DASH adapts live via trackSelectionParameters above; Progressive Google Photos switches =m18 / =m22 / =m37 smoothly!
        if (active.sourceType == MediaSourceType.KINO) {
            if (lastKinoIsDash) {
                if (capChanged && ::statusText.isInitialized) {
                    val resTag = if (capH >= 2160) "Max" else "${capH}p"
                    showTransientStatus(null)
                }
                return
            }
            if (!allowVariantReload || !lastKinoBaseClean.startsWith("https://lh3.googleusercontent.com")) return
            val targetProgH = when {
                capH <= 360 -> 360
                capH <= 720 -> 720
                else -> 1080
            }
            if (targetProgH == lastKinoProgHeight) return
            val baseSnap = lastKinoBaseClean
            val headersSnap = lastKinoHeaders
            pendingResSwitchJob?.cancel()
        releaseShadowPlayer()
            pendingResSwitchJob = lifecycleScope.launch {
                delay(450L)
                if (!isAdded || currentPlayingEntry !== active || lastKinoIsDash || lastKinoBaseClean != baseSnap) return@launch
                val latestCap = computeDesiredVideoMaxHeight()
                val latestProgH = when {
                    latestCap <= 360 -> 360
                    latestCap <= 720 -> 720
                    else -> 1080
                }
                if (latestProgH == lastKinoProgHeight) return@launch
                val latestSuffix = when (latestProgH) {
                    360 -> "=m18"
                    720 -> "=m22"
                    else -> "=m37"
                }
                val nextUrl = "$baseSnap$latestSuffix"
                val dsf = buildDataSourceFactory(headersSnap, TurboNetwork.CHROME_DESKTOP_UA)
                val nextSrc = ProgressiveMediaSource.Factory(dsf).createMediaSource(MediaItem.fromUri(nextUrl))
                performSeamlessShadowSwap(nextSrc) {
                    lastKinoProgHeight = latestProgH
                    showTransientStatus(null)
                }
            }
            return
        }

        // For non-HLS YouTube Adaptive streams that expose a discrete quality ladder, smoothly swap variant on tier change
        if (!allowVariantReload) return
        val stream = lastLoadedStream ?: return
        if (active.sourceType != MediaSourceType.YOUTUBE || stream.isHls || stream.audioUrl.isNullOrBlank() || stream.videoVariants.size < 2) {
            return
        }
        val targetH = stream.videoVariants.keys.filter { it <= capH }.maxOrNull()
            ?: stream.videoVariants.keys.minOrNull()
            ?: return
        if (targetH == stream.selectedHeight) return
        val nextVideoUrl = stream.videoVariants[targetH] ?: return

        pendingResSwitchJob?.cancel()
        pendingResSwitchJob = lifecycleScope.launch {
            delay(450L)
            if (!isAdded || currentPlayingEntry !== active) return@launch
            val latestCap = computeDesiredVideoMaxHeight()
            val latestH = stream.videoVariants.keys.filter { it <= latestCap }.maxOrNull()
                ?: stream.videoVariants.keys.minOrNull()
                ?: return@launch
            val latestUrl = stream.videoVariants[latestH] ?: return@launch
            if (latestH == lastLoadedStream?.selectedHeight) return@launch

            val dsf = buildDataSourceFactory(stream.headers, stream.userAgent)
            val vSrc = ProgressiveMediaSource.Factory(dsf).createMediaSource(MediaItem.fromUri(latestUrl))
            val aSrc = ProgressiveMediaSource.Factory(dsf).createMediaSource(MediaItem.fromUri(stream.audioUrl))
            val updated = stream.copy(
                videoUrl = latestUrl,
                selectedHeight = latestH,
                sourceLabel = "${stream.sourceLabel.substringBefore(":")}:${latestH}p"
            )
            performSeamlessShadowSwap(MergingMediaSource(vSrc, aSrc)) {
                lastLoadedStream = updated
                showTransientStatus(null)
            }
        }
    }

    fun onNavigationEtaUpdated(remainingMinutes: Int, destName: String) {
        val wasIdle = activeNavEtaMin <= 0
        activeNavEtaMin = remainingMinutes.coerceAtLeast(0)
        activeNavDestName = destName
        if (activeNavEtaMin <= 0) {
            userCollapsedDriveFitInNav = false
            if (expandedShelfKey == "drivefit") expandedShelfKey = null
        } else if (wasIdle) {
            userCollapsedDriveFitInNav = false
            expandedShelfKey = "drivefit"
        }
        if (isAdded) {
            uiHandler.post {
                refreshDriveFitShelf()
                if (currentTab == MediaSourceType.KINO) {
                    refreshKinoContinueWatching(tabCache[MediaSourceType.KINO].orEmpty())
                }
            }
        }
    }

    private fun syncShelfPillsVisibility() {
        if (!isAdded || !::shelfPillsRow.isInitialized) return
        val simpleMedia = isAdded && AppConfig.isCarPlaySimpleMedia(requireContext())
        val blocked = simpleMedia || isFeedCompactMode ||
            (currentTab == MediaSourceType.KINO && (isKinoDrilledIn() || kinoSearchQuery.isNotBlank()))
        if (blocked) {
            shelfPillsRow.isVisible = false
            kinoContinuePill.isVisible = false
            driveFitPill.isVisible = false
            continueWatchingBox.isVisible = false
            driveFitBox.isVisible = false
            return
        }
        val showCont = continueShelfReady
        val showFit = driveFitShelfReady
        if (expandedShelfKey == "continue" && !showCont) expandedShelfKey = null
        if (expandedShelfKey == "drivefit" && !showFit) expandedShelfKey = null

        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)

        kinoContinuePill.isVisible = showCont
        if (showCont) {
            val exp = expandedShelfKey == "continue"
            kinoContinuePill.text = "$continuePillBaseLabel ${if (exp) "▴" else "▾"}"
            kinoContinuePill.background = if (exp) AppConfig.roundedBg(ctx, p.primary, 10) else AppConfig.roundedBg(ctx, p.surfaceContainer, 10, p.outline)
            kinoContinuePill.setTextColor(if (exp) p.onPrimary else p.textPrimary)
            kinoContinuePill.textSize = AppConfig.sp(ctx, 11.5f)
            kinoContinuePill.typeface = tfBold
        }

        driveFitPill.isVisible = showFit
        if (showFit) {
            val exp = expandedShelfKey == "drivefit"
            driveFitPill.text = "$driveFitPillBaseLabel ${if (exp) "▴" else "▾"}"
            driveFitPill.background = if (exp) AppConfig.roundedBg(ctx, p.primary, 10) else AppConfig.roundedBg(ctx, p.surfaceContainer, 10, p.outline)
            driveFitPill.setTextColor(if (exp) p.onPrimary else p.textPrimary)
            driveFitPill.textSize = AppConfig.sp(ctx, 11.5f)
            driveFitPill.typeface = tfBold
        }

        shelfPillsRow.isVisible = showCont || showFit
        continueWatchingBox.isVisible = showCont && expandedShelfKey == "continue"
        driveFitBox.isVisible = showFit && expandedShelfKey == "drivefit"
    }

    private fun refreshDriveFitShelf() {
        if (!isAdded || !::driveFitBox.isInitialized) return
        if (isKinoDrilledIn()) {
            driveFitShelfReady = false
            syncShelfPillsVisibility()
            return
        }
        if (activeNavEtaMin <= 0 || currentTab == MediaSourceType.YT_MUSIC || isFeedCompactMode || (currentTab == MediaSourceType.KINO && kinoSearchQuery.isNotBlank())) {
            driveFitShelfReady = false
            syncShelfPillsVisibility()
            return
        }
        val ctx = requireContext()
        val maxFitMs = (activeNavEtaMin + 5L) * 60_000L
        val exactCandidates = mutableListOf<Pair<MediaEntry, Long>>()
        val nearCandidates = mutableListOf<Pair<MediaEntry, Long>>()
        val seenUrls = HashSet<String>()

        if (currentTab == MediaSourceType.KINO) {
            val allKino = KinoParser.flattenAllKinoItems(tabCache[MediaSourceType.KINO].orEmpty())
            for (item in allKino) {
                if (!seenUrls.add(item.url)) continue
                val dur = item.durationMs.takeIf { it >= 60_000L } ?: getEntryResumeDuration(ctx, item)
                val pos = getEntryResumePosition(ctx, item)
                if (dur >= 60_000L) {
                    val rem = (dur - pos).coerceAtLeast(60_000L)
                    if (rem <= maxFitMs) {
                        exactCandidates.add(item to rem)
                    } else {
                        nearCandidates.add(item to rem)
                    }
                } else if (item.seasonNum > 0 && item.episodeNum > 0) {
                    // Web series episodes typically run ~35-50m: prioritize them while MPD duration probes resolve
                    nearCandidates.add(item to 0L)
                }
            }
            if (exactCandidates.isEmpty() && nearCandidates.isEmpty()) {
                // Fallback to shortest/resumed Kino items while durations are still probing
                allKino.take(6).forEach { item -> nearCandidates.add(item to 0L) }
            }
        } else if (currentTab == MediaSourceType.YOUTUBE) {
            val ytPool = tabCache[MediaSourceType.YOUTUBE].orEmpty() + AppConfig.getMediaHistory(ctx, isMusic = false)
            for (item in ytPool) {
                if (!seenUrls.add(item.url)) continue
                val dur = item.durationMs
                if (dur in 60_000L..maxFitMs) {
                    exactCandidates.add(item to dur)
                }
            }
        }

        val isExactMode = exactCandidates.isNotEmpty()
        val sorted: List<Pair<MediaEntry, Long>> = if (isExactMode) {
            exactCandidates.sortedByDescending { it.second }.take(8)
        } else {
            val withDur = nearCandidates.filter { it.second > 0L }.sortedBy { it.second }
            val withoutDur = nearCandidates.filter { it.second <= 0L }
            (withDur + withoutDur).take(8)
        }

        if (sorted.isEmpty()) {
            driveFitShelfReady = false
            syncShelfPillsVisibility()
            return
        }

        val p = AppConfig.getPalette(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)
        val destPart = if (activeNavDestName.isNotBlank()) " to ${activeNavDestName.take(16)}" else ""
        driveFitLabel.text = if (isExactMode) {
            "Fits Drive$destPart (${activeNavEtaMin}m left)"
        } else {
            "Drive Picks$destPart (${activeNavEtaMin}m left)"
        }
        driveFitLabel.setTextColor(p.textSecondary)
        driveFitLabel.textSize = AppConfig.sp(ctx, 12f)
        driveFitLabel.typeface = tfBold
        driveFitRow.removeAllViews()

        val cardW = AppConfig.dp(ctx, 152, false)
        val thumbH = AppConfig.dp(ctx, 84, false)
        val playList = sorted.map { it.first }

        sorted.forEachIndexed { idx, (entry, effMs) ->
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = AppConfig.roundedBg(ctx, p.surfaceContainer, 14, p.outline)
                setPadding(AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 6, false))
                setOnClickListener {
                    currentPlayingList = playList
                    currentPlayingIndex = idx
                    if (entry.sourceType == MediaSourceType.KINO) openKinoEntry(entry) else playEntry(entry)
                }
            }
            val thumbWrap = FrameLayout(ctx).apply {
                clipToOutline = true
                background = AppConfig.roundedBg(ctx, 0xFF0F172A.toInt(), 10)
            }
            val iv = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                VektorIcons.set(this, R.drawable.ic_media)
            }
            val durPill = TextView(ctx).apply {
                val lbl = YtExtractor.formatDurationShort(effMs).ifBlank { entry.durationLabel }
                text = when {
                    isExactMode && lbl.isNotBlank() -> "✓ $lbl"
                    lbl.isNotBlank() -> "$lbl"
                    entry.seasonNum > 0 -> "S${entry.seasonNum}E${entry.episodeNum}"
                    else -> entry.qualityBadge.ifBlank { "Watch" }
                }
                setTextColor(Color.WHITE)
                textSize = 9.5f
                typeface = tfBold
                background = AppConfig.roundedBg(ctx, 0xD90B1018.toInt(), 7, 0x33FFFFFF)
                setPadding(AppConfig.dp(ctx, 5, false), AppConfig.dp(ctx, 2, false), AppConfig.dp(ctx, 5, false), AppConfig.dp(ctx, 2, false))
            }
            thumbWrap.addView(iv, FrameLayout.LayoutParams(-1, -1))
            thumbWrap.addView(durPill, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                val m = AppConfig.dp(ctx, 5, false)
                setMargins(m, m, m, m)
            })

            val titleTv = TextView(ctx).apply {
                text = entry.title
                setTextColor(p.textPrimary)
                textSize = AppConfig.sp(ctx, 11f)
                typeface = tfBold
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            card.addView(thumbWrap, LinearLayout.LayoutParams(-1, thumbH))
            card.addView(titleTv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 4, false) })
            driveFitRow.addView(card, LinearLayout.LayoutParams(cardW, -2).apply {
                marginEnd = AppConfig.dp(ctx, 8, false)
            })
            loadThumbIntoView(lifecycleScope, thumbCache, iv, entry.thumbUrl)
        }
        driveFitPillBaseLabel = if (isExactMode) {
            "Fits Drive (${sorted.size})"
        } else {
            "Drive Picks (${sorted.size})"
        }
        driveFitShelfReady = true
        if (activeNavEtaMin > 0 && !userCollapsedDriveFitInNav && expandedShelfKey == null) {
            expandedShelfKey = "drivefit"
        }
        syncShelfPillsVisibility()
    }

    private fun cycleAspectMode() {
        aspectModeIdx = (aspectModeIdx + 1) % 3
        val (mode, label) = when (aspectModeIdx) {
            1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "Zoom"
            2 -> AspectRatioFrameLayout.RESIZE_MODE_FILL to "Fill"
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT to "Fit"
        }
        playerView.resizeMode = mode
        btnAspectMode.text = label
        showGestureHud("Aspect: $label")
    }

    private fun scheduleSuggestions(query: String) {
        suggestJob?.cancel()
        if (query.length < 2) {
            suggestBox.isVisible = false
            suggestBox.removeAllViews()
            return
        }
        val tabAtSchedule = currentTab
        suggestJob = lifecycleScope.launch {
            try {
                delay(220L)
                val list = YtExtractor.fetchSearchSuggestions(query)
                if (!isAdded || currentTab != tabAtSchedule || inputBox.text?.toString()?.trim() != query) return@launch
                if (list.isEmpty()) {
                    suggestBox.isVisible = false
                    return@launch
                }
                val ctx = requireContext()
                val p = AppConfig.getPalette(ctx)
                suggestBox.removeAllViews()
                suggestBox.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 14, p.outline)
                suggestBox.setPadding(AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 4, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 4, false))
                list.forEach { s ->
                    val row = TextView(ctx).apply {
                        text = s
                        setTextColor(p.textPrimary)
                        textSize = AppConfig.sp(ctx, 13.5f)
                        typeface = AppConfig.getTypeface(ctx)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 8, false))
                        setOnClickListener {
                            suppressSuggest = true
                            inputBox.setText(s)
                            inputBox.setSelection(s.length)
                            suppressSuggest = false
                            suggestBox.isVisible = false
                            hideKeyboard(inputBox)
                            handleSearchOrLoad()
                        }
                    }
                    suggestBox.addView(row, LinearLayout.LayoutParams(-1, -2))
                }
                suggestBox.isVisible = true
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
            }
        }
    }

    private fun requestMediaAudioFocus(): Boolean {
        val am = audioManager ?: return true
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setOnAudioFocusChangeListener(audioFocusListener)
            .build()
        audioFocusRequest = req
        return am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun cycleAudioTrack() {
        val groups = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        if (groups.size <= 1) {
            Toast.makeText(requireContext(), "Only 1 audio track available", Toast.LENGTH_SHORT).show()
            return
        }
        val currentIdx = groups.indexOfFirst { it.isSelected }.coerceAtLeast(0)
        val nextIdx = (currentIdx + 1) % groups.size
        val nextGroup = groups[nextIdx]
        val fmt = nextGroup.getTrackFormat(0)
        val langLabel = fmt.label?.takeIf { it.isNotBlank() }
            ?: fmt.language?.let { Locale(it).displayLanguage }?.takeIf { it.isNotBlank() }
            ?: "Track ${nextIdx + 1}"

        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setOverrideForType(TrackSelectionOverride(nextGroup.mediaTrackGroup, 0))
            .build()
        btnAudioTrack.text = langLabel.take(10)
        Toast.makeText(requireContext(), "Audio: $langLabel", Toast.LENGTH_SHORT).show()
    }

    private fun handleTrackEnded() {
        val entry = currentPlayingEntry ?: return
        if (entry.sourceType == MediaSourceType.KINO &&
            currentPlayingIndex + 1 < currentPlayingList.size &&
            upNextDismissedForUrl != currentPlayingUrl
        ) {
            swcNext()
            return
        }
        if (entry.sourceType == MediaSourceType.YT_MUSIC || entry.sourceType == MediaSourceType.YOUTUBE) {
            if (currentPlayingIndex + 1 < currentPlayingList.size) {
                swcNext()
            } else if (!radioFetching) {
                radioFetching = true
                val endGen = playRequestGen
                showTransientStatus("Loading Radio Up Next...")
                lifecycleScope.launch {
                    try {
                        val related = YtExtractor.fetchRelatedSongs(
                            requireContext(),
                            entry.url,
                            isMusic = entry.sourceType == MediaSourceType.YT_MUSIC
                        )
                        if (related.isNotEmpty() && isAdded && playRequestGen == endGen && currentPlayingEntry?.url == entry.url) {
                            val existingIds = currentPlayingList.mapNotNull { YtExtractor.extractVideoId(it.url) }.toHashSet()
                            val existingUrls = currentPlayingList.map { it.url }.toHashSet()
                            val fresh = related.filter { cand ->
                                val vid = YtExtractor.extractVideoId(cand.url)
                                (vid == null || existingIds.add(vid)) && existingUrls.add(cand.url)
                            }
                            if (fresh.isEmpty()) return@launch
                            val firstFreshIdx = currentPlayingList.size
                            val merged = currentPlayingList + fresh
                            currentPlayingList = merged
                            tabCache[entry.sourceType] = merged
                            if (currentTab == entry.sourceType) listAdapter.submit(merged)
                            currentPlayingIndex = firstFreshIdx
                            if (currentPlayingIndex in merged.indices) {
                                playEntry(merged[currentPlayingIndex])
                            }
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                    } finally {
                        radioFetching = false
                    }
                }
            }
        }
    }

    private fun notifyMiniPlayerState() {
        if (!isAdded || !::player.isInitialized) return
        val entry = currentPlayingEntry
        val title = entry?.title.orEmpty()
        val playing = player.isPlaying
        val hasMedia = entry != null
        if (title == lastMiniTitleSent && playing == lastMiniPlayingSent && hasMedia == lastMiniHasMediaSent) return
        lastMiniTitleSent = title
        lastMiniPlayingSent = playing
        lastMiniHasMediaSent = hasMedia
        (activity as? MainActivity)?.updateMiniPlayer(
            title = title,
            isPlaying = playing,
            hasMedia = hasMedia
        )
    }

    private fun formatTimeMs(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        return String.format(Locale.US, "%d:%02d", totalSec / 60L, totalSec % 60L)
    }

    fun onAiMusicFilterChanged() {
        if (!isAdded) return
        val ctx = requireContext()
        tabCache.remove(MediaSourceType.YT_MUSIC)
        if (AppConfig.isBlockAiMusicEnabled(ctx)) {
            if (currentPlayingList.isNotEmpty() && currentPlayingList.firstOrNull()?.sourceType == MediaSourceType.YT_MUSIC) {
                val active = currentPlayingEntry
                val filtered = AiMusicFilter.filterEntries(ctx, currentPlayingList, isMusic = true).toMutableList()
                if (active != null && active.sourceType == MediaSourceType.YT_MUSIC && filtered.none { it.url == active.url }) {
                    filtered.add(0, active)
                }
                currentPlayingList = filtered
                currentPlayingIndex = filtered.indexOfFirst { it.url == active?.url }.coerceAtLeast(0)
            }
        }
        if (currentTab == MediaSourceType.YT_MUSIC && activePlaylistBrowseId == null) {
            loadDefaultFeedForTab(isMusic = true)
        }
    }

    private fun populateDefaultMusicPlayerIfNeeded() {
        if (!isAdded || !::musicTitle.isInitialized) return
        val ctx = requireContext()
        val active = currentPlayingEntry
        if (active != null && active.sourceType == MediaSourceType.YT_MUSIC) {
            previewMusicEntry = active
            return
        }
        val candidate = previewMusicEntry
            ?: AppConfig.getMediaHistory(ctx, isMusic = true).firstOrNull()
            ?: tabCache[MediaSourceType.YT_MUSIC]?.firstOrNull()
        if (candidate != null) {
            previewMusicEntry = candidate
            musicTitle.text = candidate.title
            musicArtist.text = candidate.subtitle.ifBlank { "Tap Play to start Music Radio" }
            if (::compactTitle.isInitialized && (active == null || active.sourceType == MediaSourceType.YT_MUSIC)) {
                compactTitle.text = candidate.title
            }
            val allowAccentUpdate = (active == null || active.sourceType == MediaSourceType.YT_MUSIC)
            loadSquareAlbumArt(candidate.thumbUrl, updateAccent = allowAccentUpdate)
        } else {
            musicTitle.text = "Tap any song or search"
            musicArtist.text = "Music • Autoplay Radio"
        }
    }

    private fun startRadioMixFromCurrent() {
        if (!isAdded) return
        val seed = currentPlayingEntry ?: previewMusicEntry
        if (seed == null || seed.sourceType == MediaSourceType.KINO) {
            showTransientStatus("Play a song or video first")
            return
        }
        val ctx = requireContext()
        val isMusic = (seed.sourceType == MediaSourceType.YT_MUSIC)
        isRadioMixActive = true
        activePlaylistBrowseId = null
        musicShowPlaylistsPanel = false
        musicShowOfflineMixPanel = false
        playForwardStack.clear()
        renderPlaylistChips(if (isMusic) MediaSourceType.YT_MUSIC else MediaSourceType.YOUTUBE)
        refreshShuffleLyricsBtnStyles()
        showTransientStatus(if (isMusic) "Starting Radio Mix..." else "Loading Similar Videos Mix...")
        upNextRadioJob?.cancel()
        val seedVid = YtExtractor.extractVideoId(seed.url) ?: seed.url
        upNextRadioJob = lifecycleScope.launch {
            try {
                val related = YtExtractor.fetchRelatedSongs(ctx, seed.url, isMusic = isMusic)
                val activeUrlNow = (currentPlayingEntry ?: previewMusicEntry)?.url
                if (!isAdded || activeUrlNow != seed.url) {
                    if (isAdded && activeUrlNow != seed.url) {
                        isRadioMixActive = false
                        refreshShuffleLyricsBtnStyles()
                    }
                    return@launch
                }
                val seen = HashSet<String>()
                seen.add(seedVid)
                val queue = mutableListOf(seed)
                for (item in related) {
                    val vid = YtExtractor.extractVideoId(item.url) ?: item.url
                    if (seen.add(vid)) queue.add(item)
                }
                if (queue.size > 1) {
                    currentPlayingList = queue
                    currentPlayingIndex = 0
                    val targetTab = if (isMusic) MediaSourceType.YT_MUSIC else MediaSourceType.YOUTUBE
                    tabCache[targetTab] = queue
                    if (currentTab == targetTab) {
                        listAdapter.submit(queue)
                    }
                    showTransientStatus(if (isMusic) "Radio Mix • ${queue.size} songs" else "Video Mix • ${queue.size} videos")
                } else {
                    isRadioMixActive = false
                    refreshShuffleLyricsBtnStyles()
                    showTransientStatus("No similar tracks found")
                }
            } catch (_: Exception) {
                if (isAdded) {
                    isRadioMixActive = false
                    refreshShuffleLyricsBtnStyles()
                    showTransientStatus("Could not load mix")
                }
            }
        }
    }

    private fun populateUpNextMusicQueue(seed: MediaEntry) {
        if (!isAdded || seed.sourceType != MediaSourceType.YT_MUSIC) return
        if ((isRadioMixActive || isMusicShuffleEnabled) && currentPlayingList.size > 3 && currentPlayingList.any { it.url == seed.url }) {
            val idx = currentPlayingList.indexOfFirst { it.url == seed.url }
            if (idx >= 0) currentPlayingIndex = idx
            if (idx < currentPlayingList.size - 3) return
        }
        val ctx = requireContext()
        upNextRadioJob?.cancel()
        val seedVid = YtExtractor.extractVideoId(seed.url) ?: seed.url
        val existingPlaylistTail = if (activePlaylistBrowseId != null && currentPlayingList.size > 1) {
            val idx = currentPlayingList.indexOfFirst { it.url == seed.url }
            if (idx >= 0) currentPlayingList.drop(idx + 1) else emptyList()
        } else {
            emptyList()
        }

        upNextRadioJob = lifecycleScope.launch {
            try {
                val related = YtExtractor.fetchRelatedSongs(ctx, seed.url, isMusic = true)
                if (!isAdded || currentPlayingEntry?.url != seed.url) return@launch
                val seen = HashSet<String>()
                seen.add(seedVid)
                val queue = mutableListOf(seed)
                for (item in existingPlaylistTail) {
                    val vid = YtExtractor.extractVideoId(item.url) ?: item.url
                    if (seen.add(vid)) queue.add(item)
                }
                for (item in related) {
                    val vid = YtExtractor.extractVideoId(item.url) ?: item.url
                    if (seen.add(vid)) queue.add(item)
                }
                if (queue.size > 1) {
                    currentPlayingList = queue
                    currentPlayingIndex = 0
                    if (activePlaylistBrowseId == null) {
                        tabCache[MediaSourceType.YT_MUSIC] = queue
                        if (currentTab == MediaSourceType.YT_MUSIC && !musicShowPlaylistsPanel) {
                            listAdapter.submit(queue)
                            showTransientStatus(null)
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
            }
        }
    }

    fun onGoogleLoginUpdated() {
        if (!isAdded) return
        val ctx = requireContext()
        YtExtractor.refreshAuth(ctx)
        tabCache.remove(MediaSourceType.YT_MUSIC)
        tabCache.remove(MediaSourceType.YOUTUBE)
        playlistCache.clear()
        tabPersonalizedState.clear()
        activePlaylistBrowseId = null
        updateAccountStatusBanner()
        updateMusicModeView()
        renderPlaylistChips(currentTab)
        if (currentTab == MediaSourceType.YT_MUSIC || currentTab == MediaSourceType.YOUTUBE) {
            loadDefaultFeedForTab(isMusic = currentTab == MediaSourceType.YT_MUSIC)
        }
    }

    fun clearKinoCacheAndReload() {
        if (!isAdded) return
        AppConfig.clearKinoCache(requireContext())
        KinoParser.clearRamCache()
        tabCache.remove(MediaSourceType.KINO)
        if (currentTab == MediaSourceType.KINO) loadKinoLibrary()
    }

    private fun hideKeyboard(v: View) {
        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(v.windowToken, 0)
        v.clearFocus()
    }

    private fun makeMusicIcon(ctx: Context, resId: Int, onClick: () -> Unit): ImageButton {
        return ImageButton(ctx).apply {
            VektorIcons.set(this, resId)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setOnClickListener { onClick() }
        }
    }

    private fun makeCompactBtn(ctx: Context, label: String, onClick: () -> Unit): Button {
        return Button(ctx).apply {
            text = label
            isAllCaps = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            gravity = Gravity.CENTER
            setOnClickListener { onClick() }
        }
    }

    fun applyAppearance() {
        if (isAdded && ::musicSeek.isInitialized) styleSlimSeekBar(requireContext(), musicSeek)
        if (isAdded && ::compactSeek.isInitialized) styleSlimSeekBar(requireContext(), compactSeek)
        if (!isAdded || !::mediaRoot.isInitialized) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val tf = AppConfig.getTypeface(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)

        val pad = AppConfig.dp(ctx, 10)
        val btnH = AppConfig.dp(ctx, 38)
        val btnPadH = AppConfig.dp(ctx, 12)
        val btnPadV = AppConfig.dp(ctx, 4)

        if (isPanelTheatreMode) {
            mediaRoot.background = makeTheatreSurfaceBg(ctx, Color.BLACK, Color.TRANSPARENT)
            mediaRoot.setPadding(0, 0, 0, 0)
        } else {
            mediaRoot.background = AppConfig.surfaceBg(ctx, p, 16)
            mediaRoot.setPadding(pad, AppConfig.dp(ctx, 8), pad, AppConfig.dp(ctx, 8))
        }

        val scaledTopH = VektorTokens.barHeightPx(ctx)
        if (::tabBarRef.isInitialized) {
            tabBarRef.background = AppConfig.floatingSurfaceBg(ctx, p, VektorTokens.PILL_RADIUS)
            val tabPad = AppConfig.dp(ctx, 2, false)
            tabBarRef.setPadding(tabPad, tabPad, tabPad, tabPad)
            (tabBarRef.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                lp.height = scaledTopH
                tabBarRef.layoutParams = lp
            }
        }

        listOf(btnMusic, btnYt, btnKino).forEach { b ->
            b.textSize = AppConfig.sp(ctx, 12.5f)
            b.typeface = tfBold
            b.includeFontPadding = false
            b.minHeight = 0
            b.minimumHeight = 0
            b.setPadding(AppConfig.dp(ctx, 8, false), 0, AppConfig.dp(ctx, 8, false), 0)
            (b.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                lp.height = LinearLayout.LayoutParams.MATCH_PARENT
                b.layoutParams = lp
            }
        }
        VektorTokens.applySearchBarChrome(searchBar, ctx, p)
        listOf(micBtn, searchIconBtn).forEach { ib ->
            VektorTokens.styleSearchIconBtn(ib, ctx, p)
        }

        inputBox.background = ColorDrawable(Color.TRANSPARENT)
        inputBox.setPadding(0, 0, AppConfig.dp(ctx, 6, false), 0)
        inputBox.setTextColor(p.textPrimary)
        inputBox.setHintTextColor(p.textSecondary)
        inputBox.textSize = AppConfig.sp(ctx, 12.5f)
        inputBox.typeface = tf
        inputBox.includeFontPadding = false
        inputBox.gravity = Gravity.CENTER_VERTICAL
        syncShelfPillsVisibility()

        videoContainer.background = if (isPanelTheatreMode) ColorDrawable(Color.BLACK) else AppConfig.roundedBg(ctx, Color.BLACK, 12)

        musicControlCard.background = AppConfig.surfaceBg(ctx, p, 14)
        musicControlCard.setPadding(AppConfig.dp(ctx, 12), AppConfig.dp(ctx, 8), AppConfig.dp(ctx, 12), AppConfig.dp(ctx, 8))
        musicArt.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 20)
        val artSz = AppConfig.dp(ctx, 108)
        (musicArt.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.width = artSz
            lp.height = artSz
            musicArt.layoutParams = lp
        }
        if (::btnCollapseMusic.isInitialized) {
            btnCollapseMusic.background = AppConfig.floatingSurfaceBg(ctx, p, 999)
            btnCollapseMusic.setColorFilter(p.textPrimary)
        }
        musicTitle.setTextColor(p.textPrimary)
        musicTitle.textSize = AppConfig.sp(ctx, 16f)
        musicTitle.typeface = tfBold
        musicArtist.setTextColor(p.textSecondary)
        musicArtist.textSize = AppConfig.sp(ctx, 13f)
        musicArtist.typeface = tf
        musicTimeCur.setTextColor(p.textSecondary)
        musicTimeCur.textSize = AppConfig.sp(ctx, 11.5f)
        VektorTokens.applyTabularDigits(musicTimeCur)
        musicTimeTotal.setTextColor(p.textSecondary)
        musicTimeTotal.textSize = AppConfig.sp(ctx, 11.5f)
        VektorTokens.applyTabularDigits(musicTimeTotal)
        btnMusicPrev.background = AppConfig.floatingSurfaceBg(ctx, p, 999)
        btnMusicPrev.setColorFilter(p.textPrimary)
        btnMusicPlayPause.background = AppConfig.roundedBg(ctx, p.primary, 999)
        btnMusicPlayPause.setColorFilter(p.onPrimary)
        btnMusicNext.background = AppConfig.floatingSurfaceBg(ctx, p, 999)
        btnMusicNext.setColorFilter(p.textPrimary)
        refreshShuffleLyricsBtnStyles()

        statusText.setTextColor(p.textSecondary)
        statusText.textSize = AppConfig.sp(ctx, 12.5f)
        statusText.typeface = tf
        statusText.setPadding(AppConfig.dp(ctx, 4), AppConfig.dp(ctx, 6), AppConfig.dp(ctx, 4), AppConfig.dp(ctx, 6))
        if (::continueWatchingLabel.isInitialized) {
            continueWatchingLabel.setTextColor(p.textPrimary)
            continueWatchingLabel.textSize = AppConfig.sp(ctx, 13f)
            continueWatchingLabel.typeface = tfBold
        }

        if (::compactPlayerCard.isInitialized) {
            compactPlayerCard.background = AppConfig.surfaceBg(ctx, p, 18)
            compactThumbSlot.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 12)
            compactTitle.setTextColor(p.textPrimary)
            compactTitle.textSize = AppConfig.sp(ctx, 13f)
            compactTitle.typeface = tfBold
            compactTimeCur.setTextColor(p.textSecondary)
            compactTimeCur.textSize = AppConfig.sp(ctx, 10f)
            VektorTokens.applyTabularDigits(compactTimeCur)
            compactTimeTotal.setTextColor(p.textSecondary)
            compactTimeTotal.textSize = AppConfig.sp(ctx, 10f)
            VektorTokens.applyTabularDigits(compactTimeTotal)
            btnCompactPrev.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 15)
            btnCompactPrev.setColorFilter(p.textPrimary)
            btnCompactPlayPause.background = AppConfig.roundedBg(ctx, p.primary, 17)
            btnCompactPlayPause.setColorFilter(p.onPrimary)
            btnCompactNext.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 15)
            btnCompactNext.setColorFilter(p.textPrimary)
            btnCompactExpand.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 12)
            btnCompactExpand.setTextColor(p.textPrimary)
            btnCompactExpand.typeface = tfBold
        }
        if (::compactRestoreChip.isInitialized) {
            compactRestoreChip.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 14, p.outline)
            compactRestoreText.setTextColor(p.textSecondary)
            compactRestoreText.textSize = AppConfig.sp(ctx, 11.5f)
            compactRestoreText.typeface = tfBold
        }
        if (::accountStatusRow.isInitialized) {
            accountStatusRow.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 14, p.outline)
            accountStatusText.setTextColor(p.textPrimary)
            accountStatusText.textSize = AppConfig.sp(ctx, 11.5f)
            accountStatusText.typeface = tf
            accountActionBtn.textSize = AppConfig.sp(ctx, 11f)
            accountActionBtn.typeface = tfBold
            accountActionBtn.background = AppConfig.roundedBg(ctx, p.primary, 12)
            accountActionBtn.setTextColor(p.onPrimary)
        }
        if (::activePlaylistHeaderRow.isInitialized) {
            activePlaylistHeaderRow.isVisible = false
        }
        if (::kinoBreadcrumbRow.isInitialized) {
            kinoBreadcrumbRow.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 999, p.outline)
            kinoBreadcrumbRow.setPadding(AppConfig.dp(ctx, 3, false), 0, AppConfig.dp(ctx, 10, false), 0)
            (kinoBreadcrumbRow.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                lp.height = scaledTopH
                kinoBreadcrumbRow.layoutParams = lp
            }
            btnKinoBack.background = AppConfig.roundedBg(ctx, p.primary, 999)
            btnKinoBack.setTextColor(p.onPrimary)
            btnKinoBack.textSize = AppConfig.sp(ctx, 11.5f)
            btnKinoBack.typeface = tfBold
            btnKinoBack.includeFontPadding = false
            btnKinoBack.minHeight = 0
            btnKinoBack.minimumHeight = 0
            btnKinoBack.setPadding(AppConfig.dp(ctx, 10, false), 0, AppConfig.dp(ctx, 10, false), 0)
            (btnKinoBack.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                lp.height = (scaledTopH - AppConfig.dp(ctx, 6, false)).coerceAtLeast(AppConfig.dp(ctx, 24, false))
                lp.gravity = Gravity.CENTER_VERTICAL
                btnKinoBack.layoutParams = lp
            }
            kinoBreadcrumbTitle.setTextColor(p.textPrimary)
            kinoBreadcrumbTitle.textSize = AppConfig.sp(ctx, 12f)
            kinoBreadcrumbTitle.typeface = tfBold
            kinoBreadcrumbTitle.includeFontPadding = false
        }
        if (::btnMusicForYou.isInitialized) {
            listOf(btnMusicForYou, btnMusicPlaylistsTab).forEach { b ->
                b.textSize = AppConfig.sp(ctx, 12f)
                b.typeface = tfBold
                b.minHeight = AppConfig.dp(ctx, 32, false)
                b.minimumHeight = AppConfig.dp(ctx, 32, false)
                b.setPadding(AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 4, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 4, false))
            }
        }

        updateTabColors()
        updateAccountStatusBanner()
        updateMusicModeView()
        renderPlaylistChips(currentTab)
        listAdapter.notifyDataSetChanged()
    }

    private fun updateTabColors() {
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        fun style(btn: Button, active: Boolean) {
            btn.background = if (active) AppConfig.roundedBg(ctx, p.primary, 999) else ColorDrawable(Color.TRANSPARENT)
            btn.setTextColor(if (active) p.onPrimary else p.textSecondary)
        }
        style(btnMusic, currentTab == MediaSourceType.YT_MUSIC)
        style(btnYt, currentTab == MediaSourceType.YOUTUBE)
        style(btnKino, currentTab == MediaSourceType.KINO)
    }

    fun reloadKinoFromConfig() {
        tabCache.remove(MediaSourceType.KINO)
        kinoActiveSeries = null
        kinoActiveSeasonNum = null
        kinoActiveMovieCollection = null
        kinoSeriesMetaCache.clear()
        if (currentTab == MediaSourceType.KINO) loadKinoLibrary()
    }

    private fun showTransientStatus(msg: String?) {
        if (!::statusText.isInitialized) return
        val clean = msg?.trim().orEmpty()
        statusText.text = clean
        statusText.isVisible = clean.isNotEmpty()
    }

    private fun renderPlaylistChips(tab: MediaSourceType) {
        if (!isAdded || !::playlistChipsScroll.isInitialized) return
        val ctx = requireContext()
        if (tab == MediaSourceType.KINO || (tab == MediaSourceType.YOUTUBE && isFeedCompactMode)) {
            playlistChipsScroll.isVisible = false
            return
        }
        val isMusic = (tab == MediaSourceType.YT_MUSIC)
        val playlists = if (AppConfig.hasYouTubeCookieAuth(ctx)) playlistCache[tab].orEmpty() else emptyList()
        val history = AppConfig.getMediaHistory(ctx, isMusic)

        if (!isMusic && playlists.isEmpty() && history.isEmpty()) {
            playlistChipsScroll.isVisible = false
            return
        }

        val p = AppConfig.getPalette(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)
        playlistChipsRow.removeAllViews()

        fun makeChip(label: String, selected: Boolean, onClick: () -> Unit): Button {
            return Button(ctx).apply {
                text = label
                isAllCaps = false
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                textSize = AppConfig.sp(ctx, 11.5f)
                typeface = tfBold
                background = AppConfig.roundedBg(ctx, if (selected) p.primary else p.surfaceContainer, 999, if (!selected) p.outline else 0)
                setTextColor(if (selected) p.onPrimary else p.textPrimary)
                setPadding(AppConfig.dp(ctx, 11, false), AppConfig.dp(ctx, 5, false), AppConfig.dp(ctx, 11, false), AppConfig.dp(ctx, 5, false))
                setOnClickListener { onClick() }
            }
        }

        val forYouSelected = activePlaylistBrowseId == null && !musicShowHistoryChip && (!isMusic || (!musicShowPlaylistsPanel && !musicShowOfflineMixPanel))
        if (isMusic) {
            val stInfo = OfflineMusicManager.getStorageInfo(ctx)
            val dlLabel = if (stInfo.count > 0) "Downloads (${stInfo.count})" else "Downloads"
            val dlSelected = (activePlaylistBrowseId == "__OFFLINE_DOWNLOADS__" && !musicShowOfflineMixPanel)

            // v6.11.0: When browsing Downloads or a specific Playlist, replace Save Offline / For You / History / Playlists
            // with an inline frosted glass "← Back" pill right next to the active chip, reclaiming the extra vertical row.
            if (activePlaylistBrowseId != null && !musicShowOfflineMixPanel) {
                activePlaylistHeaderRow.isVisible = false
                val activeLabel = if (dlSelected) {
                    dlLabel
                } else {
                    playlists.firstOrNull { it.browseId == activePlaylistBrowseId }?.title?.take(22) ?: "Playlist"
                }
                val activeChip = makeChip(activeLabel, true) {}
                val inlineBackPill = TextView(ctx).apply {
                    text = "← Back"
                    textSize = AppConfig.sp(ctx, 11.5f)
                    typeface = tfBold
                    background = AppConfig.floatingSurfaceBg(ctx, p, 999)
                    setTextColor(p.textPrimary)
                    setPadding(AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 5, false), AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 5, false))
                    setOnClickListener {
                        activePlaylistBrowseId = null
                        activePlaylistHeaderRow.isVisible = false
                        showTransientStatus(null)
                        updateMusicModeView()
                        val cached = tabCache[tab].orEmpty()
                        if (cached.isNotEmpty()) {
                            listAdapter.submit(cached)
                        } else {
                            loadDefaultFeedForTab(isMusic = true)
                        }
                    }
                }
                playlistChipsRow.addView(activeChip, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 6, false) })
                playlistChipsRow.addView(inlineBackPill, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 8, false) })
                if (dlSelected) {
                    val storageSummary = TextView(ctx).apply {
                        text = "${OfflineMusicManager.formatBytes(stInfo.usedBytes)} used • ${OfflineMusicManager.formatBytes(stInfo.freeBytes)} free"
                        textSize = AppConfig.sp(ctx, 10.5f)
                        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                        setTextColor(p.textSecondary)
                        maxLines = 1
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    playlistChipsRow.addView(storageSummary, LinearLayout.LayoutParams(-2, -2).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        marginEnd = AppConfig.dp(ctx, 6, false)
                    })
                }
                playlistChipsScroll.isVisible = true
                return
            }

            val dlChip = makeChip(dlLabel, dlSelected) {
                activePlaylistBrowseId = "__OFFLINE_DOWNLOADS__"
                AppConfig.setLastMusicPlaylistId(ctx, "__OFFLINE_DOWNLOADS__")
                AppConfig.setLastMusicPlaylistTitle(ctx, "Downloads")
                musicShowPlaylistsPanel = false
                musicShowOfflineMixPanel = false
                setFeedCompactMode(true, fromScroll = false)
                if (::offlineMixPanel.isInitialized) offlineMixPanel.isVisible = false
                recycler.isVisible = true
                val items = OfflineMusicManager.listDownloadedEntries(ctx)
                activePlaylistHeaderRow.isVisible = false
                listAdapter.submit(items)
                if (items.isEmpty()) {
                    showTransientStatus("No downloaded songs yet — tap 'Save Offline' to configure Offline Mix!")
                }
                renderPlaylistChips(tab)
            }
            val btnDlAll = makeChip("⬇ Save Offline", musicShowOfflineMixPanel) {
                musicShowOfflineMixPanel = !musicShowOfflineMixPanel
                if (musicShowOfflineMixPanel) setFeedCompactMode(true, fromScroll = false)
                if (musicShowOfflineMixPanel) {
                    musicShowPlaylistsPanel = false
                    activePlaylistBrowseId = null
                    musicShowHistoryChip = false
                }
                updateMusicModeView()
            }
            playlistChipsRow.addView(dlChip, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 6, false) })
            playlistChipsRow.addView(btnDlAll, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 6, false) })
        }
        val forYouBtn = makeChip("For You", forYouSelected) {
            activePlaylistBrowseId = null
            musicShowHistoryChip = false
            if (isMusic) setFeedCompactMode(true, fromScroll = false)
            if (isMusic) {
                musicShowPlaylistsPanel = false
                musicShowOfflineMixPanel = false
            }
            activePlaylistHeaderRow.isVisible = false
            showTransientStatus(null)
            if (isMusic) {
                updateMusicModeView()
            } else {
                renderPlaylistChips(tab)
            }
            val cached = tabCache[tab].orEmpty()
            if (cached.isNotEmpty()) {
                listAdapter.submit(cached)
            } else {
                loadDefaultFeedForTab(isMusic = isMusic)
            }
        }
        playlistChipsRow.addView(forYouBtn, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 6, false) })

        if (history.isNotEmpty()) {
            val histSelected = musicShowHistoryChip && activePlaylistBrowseId == null && (!isMusic || !musicShowPlaylistsPanel)
            val histBtn = makeChip("History", histSelected) {
                activePlaylistBrowseId = null
                musicShowHistoryChip = true
                if (isMusic) setFeedCompactMode(true, fromScroll = false)
                if (isMusic) musicShowPlaylistsPanel = false
                activePlaylistHeaderRow.isVisible = false
                showTransientStatus(null)
                if (isMusic) {
                    musicPlaylistsPanel.isVisible = false
                    recycler.isVisible = true
                }
                renderPlaylistChips(tab)
                listAdapter.submit(AppConfig.getMediaHistory(ctx, isMusic))
            }
            playlistChipsRow.addView(histBtn, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 6, false) })
        }

        if (isMusic) {
            val plTabLabel = if (playlists.isNotEmpty()) "Playlists (${playlists.size})" else "Playlists"
            val plTabSelected = musicShowPlaylistsPanel && activePlaylistBrowseId == null
            val plTabBtn = makeChip(plTabLabel, plTabSelected) {
                activePlaylistBrowseId = null
                musicShowHistoryChip = false
                musicShowPlaylistsPanel = true
                activePlaylistHeaderRow.isVisible = false
                showTransientStatus(null)
                setFeedCompactMode(true, fromScroll = false)
                updateMusicModeView()
            }
            playlistChipsRow.addView(plTabBtn, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 6, false) })
        }

        if (isMusic && !AppConfig.hasYouTubeCookieAuth(ctx)) {
            val guestGenres = listOf(
                "Top Bollywood" to "top bollywood hit songs 2025 2026 audio",
                "Romantic" to "best bollywood romantic hindi songs arijit singh",
                "Punjabi Hits" to "latest punjabi hit songs driving mix",
                "90s Retro" to "90s bollywood evergreen hit hindi songs",
                "Lo-Fi Drive" to "hindi lofi slow reverb night drive songs",
                "Party Mix" to "bollywood party dance hits songs",
                "Sufi & Chill" to "best sufi hindi acoustic chill songs",
                "Haryanvi" to "top haryanvi hit songs car bass"
            )
            guestGenres.forEach { (gLabel, gQuery) ->
                val isSel = (activeGuestGenreKey == gLabel)
                val gBtn = makeChip(gLabel, isSel) {
                    activeGuestGenreKey = gLabel
                    activePlaylistBrowseId = null
                    musicShowHistoryChip = false
                    musicShowPlaylistsPanel = false
                    musicShowOfflineMixPanel = false
                    activePlaylistHeaderRow.isVisible = false
                    setFeedCompactMode(true, fromScroll = false)
                    updateMusicModeView()
                    showTransientStatus("Loading $gLabel Mix...")
                    lifecycleScope.launch {
                        try {
                            val found = YtExtractor.search(ctx, gQuery, isMusic = true)
                            if (!isAdded || currentTab != MediaSourceType.YT_MUSIC || activeGuestGenreKey != gLabel) return@launch
                            if (found.isNotEmpty()) {
                                tabCache[MediaSourceType.YT_MUSIC] = found
                                currentPlayingList = found
                                listAdapter.submit(found)
                                showTransientStatus(null)
                            } else {
                                showTransientStatus("No tracks found for $gLabel")
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Exception) {
                            if (isAdded && currentTab == MediaSourceType.YT_MUSIC && activeGuestGenreKey == gLabel) {
                                showTransientStatus("Could not load $gLabel Mix")
                            }
                        }
                    }
                }
                playlistChipsRow.addView(gBtn, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 6, false) })
            }
        } else {
            playlists.take(14).forEach { pl ->
                val btn = makeChip(pl.title.take(24), activePlaylistBrowseId == pl.browseId) {
                    activeGuestGenreKey = null
                    openAccountPlaylist(tab, pl)
                }
                playlistChipsRow.addView(btn, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 6, false) })
            }
        }
        playlistChipsScroll.isVisible = true
    }

    private fun ensurePlayerViewHost(compact: Boolean) {
        if (!isAdded || !::playerView.isInitialized || !::videoContainer.isInitialized || !::compactThumbSlot.isInitialized) return
        val targetHost: FrameLayout = if (compact) compactThumbSlot else videoContainer
        try {
            if (playerView.parent !== targetHost) {
                (playerView.parent as? ViewGroup)?.removeView(playerView)
                targetHost.addView(playerView, 0, FrameLayout.LayoutParams(-1, -1))
            }
            playerView.useController = !compact
            if (compact) {
                playerView.hideController()
                setVideoOverlayControlsVisible(false, animate = false)
            } else {
                setVideoOverlayControlsVisible(playerView.isControllerFullyVisible, animate = false)
            }
        } catch (t: Throwable) {
            Log.w("VektorMedia", "PlayerView host switch skipped: ${t.message}")
        }
    }

    private fun measureSlideTargetHeight(v: View): Int {
        if (!::mediaRoot.isInitialized) return 0
        val w = (mediaRoot.width - mediaRoot.paddingLeft - mediaRoot.paddingRight).coerceAtLeast(1)
        val wSpec = View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        v.measure(wSpec, hSpec)
        return v.measuredHeight.coerceAtLeast(0)
    }

    private fun setAnimatedHeight(v: View, h: Int) {
        val lp = v.layoutParams ?: return
        if (lp.height != h) {
            lp.height = h
            v.layoutParams = lp
        }
    }

    private fun resetCollapsibleWrappersImmediate() {
        compactSlideAnim?.cancel()
        compactSlideAnim = null
        if (::collapsibleHeaderWrap.isInitialized) {
            collapsibleHeaderWrap.translationY = 0f
            setAnimatedHeight(collapsibleHeaderWrap, ViewGroup.LayoutParams.WRAP_CONTENT)
            collapsibleHeaderWrap.isVisible = true
        }
        if (::collapsibleShelfWrap.isInitialized) {
            collapsibleShelfWrap.translationY = 0f
            setAnimatedHeight(collapsibleShelfWrap, ViewGroup.LayoutParams.WRAP_CONTENT)
            collapsibleShelfWrap.isVisible = true
        }
        if (::musicControlCard.isInitialized) {
            musicControlCard.translationY = 0f
            setAnimatedHeight(musicControlCard, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        if (::compactPlayerCard.isInitialized) {
            compactPlayerCard.translationY = 0f
            setAnimatedHeight(compactPlayerCard, ViewGroup.LayoutParams.WRAP_CONTENT)
            compactPlayerCard.isVisible = false
        }
        if (::compactRestoreChip.isInitialized) {
            compactRestoreChip.translationY = 0f
            setAnimatedHeight(compactRestoreChip, ViewGroup.LayoutParams.WRAP_CONTENT)
            compactRestoreChip.isVisible = false
        }
    }

    private fun configureCompactMiniBarContent(isMusicTab: Boolean, isYtTab: Boolean, wantVideo: Boolean, shownEntry: MediaEntry?) {
        val ctx = requireContext()
        compactTitle.text = shownEntry?.title.orEmpty().ifBlank { "Music Player" }
        if (::player.isInitialized) {
            VektorIcons.set(btnCompactPlayPause, if (player.isPlaying) R.drawable.ic_pause else R.drawable.ic_media)
        }
        val lp = compactThumbSlot.layoutParams as LinearLayout.LayoutParams
        if (wantVideo) {
            lp.width = AppConfig.dp(ctx, 96, false)
            lp.height = AppConfig.dp(ctx, 54, false)
            compactThumbSlot.layoutParams = lp
            compactArt.isVisible = false
            ensurePlayerViewHost(compact = true)
        } else {
            ensurePlayerViewHost(compact = false)
            lp.width = AppConfig.dp(ctx, 54, false)
            lp.height = AppConfig.dp(ctx, 54, false)
            compactThumbSlot.layoutParams = lp
            compactArt.isVisible = true
            if (lastMusicArtBmp != null) {
                VektorIcons.clear(compactArt)
                compactArt.imageTintList = null
                compactArt.clearColorFilter()
                compactArt.setPadding(0, 0, 0, 0)
                compactArt.scaleType = ImageView.ScaleType.CENTER_CROP
                compactArt.setImageBitmap(lastMusicArtBmp)
            } else if (!shownEntry?.thumbUrl.isNullOrBlank()) {
                loadThumbIntoView(lifecycleScope, thumbCache, compactArt, shownEntry!!.thumbUrl)
            } else {
                VektorIcons.set(compactArt, R.drawable.ic_music_note)
            }
        }
    }

    private fun setFeedCompactMode(compact: Boolean, fromScroll: Boolean = false) {
        if (!isAdded || !::mediaRoot.isInitialized || isPanelTheatreMode) return
        val now = System.currentTimeMillis()
        if (fromScroll && now - lastCompactToggleMs < 380L) return
        if (isFeedCompactMode == compact) return
        lastCompactToggleMs = now
        isFeedCompactMode = compact
        if (!compact) syncShelfPillsVisibility()

        compactSlideAnim?.cancel()
        compactSlideAnim = null

        val ctx = requireContext()
        val activeEntry = currentPlayingEntry
        val isMusicTab = (currentTab == MediaSourceType.YT_MUSIC)
        val isYtTab = (currentTab == MediaSourceType.YOUTUBE)
        val isKinoTab = (currentTab == MediaSourceType.KINO)
        val displayMusicEntry = if (activeEntry?.sourceType == MediaSourceType.YT_MUSIC) activeEntry else previewMusicEntry
        val wantVideo = playerPanelExpanded && activeEntry != null && activeEntry.sourceType != MediaSourceType.YT_MUSIC
        val wantMusic = isMusicTab && !wantVideo && (playerPanelExpanded || activeEntry?.sourceType == MediaSourceType.YT_MUSIC)
        val crossTabMusicMini = !isMusicTab && !wantVideo && activeEntry?.sourceType == MediaSourceType.YT_MUSIC
        // On ALL tabs (Music, YouTube, AND Kino!), scrolling while playing smoothly turns into the compact mini-player!
        val keepKinoVideoVisible = false
        val showCompactCard = wantMusic || wantVideo || crossTabMusicMini
        val showRestoreChip = !showCompactCard

        val animDurMs = AppConfig.getSwipeAnimDurationMs(ctx)
        val easeCurve = PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f)
        val animateSlide = AppConfig.isSmoothAnimations(ctx) && mediaRoot.width > 0 && !isFullscreen

        if (!animateSlide) {
            if (compact) {
                suggestBox.isVisible = false
                accountStatusRow.isVisible = false
                collapsibleHeaderWrap.isVisible = false
                collapsibleShelfWrap.isVisible = false
                collapsibleHeaderWrap.translationY = 0f
                collapsibleShelfWrap.translationY = 0f
                setAnimatedHeight(collapsibleHeaderWrap, ViewGroup.LayoutParams.WRAP_CONTENT)
                setAnimatedHeight(collapsibleShelfWrap, ViewGroup.LayoutParams.WRAP_CONTENT)
                updatePlayerPanelVisibility(animate = false)
            } else {
                resetCollapsibleWrappersImmediate()
                searchBar.isVisible = true
                statusText.isVisible = statusText.text.isNotBlank()
                updateAccountStatusBanner()
                renderPlaylistChips(currentTab)
                if (isMusicTab || isYtTab) {
                    refreshHistoryShelf(isMusic = isMusicTab)
                } else if (isKinoTab) {
                    refreshKinoContinueWatching(tabCache[MediaSourceType.KINO].orEmpty())
                }
                refreshDriveFitShelf()
                updatePlayerPanelVisibility(animate = false)
            }
            applyAdaptiveVideoResolutionCap(allowVariantReload = true)
            return
        }

        val slidePullPx = AppConfig.dp(ctx, 18, false).toFloat()

        if (compact) {
            // Physical slide UP: keep header/shelves/player visible while clipping height -> 0 and translating upward
            suggestBox.isVisible = false
            accountStatusRow.isVisible = false

            val startHeaderH = if (collapsibleHeaderWrap.isVisible) collapsibleHeaderWrap.height.coerceAtLeast(0) else 0
            val startShelfH = if (collapsibleShelfWrap.isVisible) collapsibleShelfWrap.height.coerceAtLeast(0) else 0
            val startMusicH = if (musicControlCard.isVisible) musicControlCard.height.coerceAtLeast(0) else 0
            val startVidH = if (!keepKinoVideoVisible && videoContainer.isVisible) videoContainer.height.coerceAtLeast(0) else 0

            val shownEntry = if (wantVideo) activeEntry else if (isMusicTab || crossTabMusicMini) displayMusicEntry else activeEntry
            val alreadyPinnedMusicMini = crossTabMusicMini && compactPlayerCard.isVisible
            if (showCompactCard) {
                configureCompactMiniBarContent(isMusicTab || crossTabMusicMini, isYtTab, wantVideo, shownEntry)
                compactRestoreChip.isVisible = false
                compactPlayerCard.isVisible = true
                setAnimatedHeight(compactPlayerCard, ViewGroup.LayoutParams.WRAP_CONTENT)
            } else {
                ensurePlayerViewHost(compact = false)
                compactPlayerCard.isVisible = false
                compactRestoreText.text = if (isKinoTab) "▼ Show Search & Continue Watching" else "▼ Show Search & Recently Played"
                compactRestoreChip.isVisible = true
                setAnimatedHeight(compactRestoreChip, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            val targetCompactH = if (showCompactCard && !alreadyPinnedMusicMini) measureSlideTargetHeight(compactPlayerCard) else 0
            val targetRestoreH = if (showRestoreChip) measureSlideTargetHeight(compactRestoreChip) else 0

            if (showCompactCard && !alreadyPinnedMusicMini) setAnimatedHeight(compactPlayerCard, 0)
            if (showRestoreChip) setAnimatedHeight(compactRestoreChip, 0)

            var cancelled = false
            compactSlideAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = animDurMs
                interpolator = easeCurve
                addUpdateListener { anim ->
                    if (!isAdded) return@addUpdateListener
                    val t = anim.animatedValue as Float
                    val inv = 1f - t
                    if (startHeaderH > 0) {
                        setAnimatedHeight(collapsibleHeaderWrap, (startHeaderH * inv).roundToInt())
                        collapsibleHeaderWrap.translationY = -startHeaderH * 0.35f * t
                    }
                    if (startShelfH > 0) {
                        setAnimatedHeight(collapsibleShelfWrap, (startShelfH * inv).roundToInt())
                        collapsibleShelfWrap.translationY = -startShelfH * 0.25f * t
                    }
                    if (startMusicH > 0) {
                        setAnimatedHeight(musicControlCard, (startMusicH * inv).roundToInt())
                        musicControlCard.translationY = -startMusicH * 0.25f * t
                    }
                    if (startVidH > 0) {
                        setAnimatedHeight(videoContainer, (startVidH * inv).roundToInt())
                    }
                    if (showCompactCard && targetCompactH > 0) {
                        setAnimatedHeight(compactPlayerCard, (targetCompactH * t).roundToInt())
                        compactPlayerCard.translationY = -slidePullPx * inv
                    }
                    if (showRestoreChip && targetRestoreH > 0) {
                        setAnimatedHeight(compactRestoreChip, (targetRestoreH * t).roundToInt())
                        compactRestoreChip.translationY = -slidePullPx * inv
                    }
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationCancel(animation: Animator) {
                        cancelled = true
                    }
                    override fun onAnimationEnd(animation: Animator) {
                        if (compactSlideAnim === animation) compactSlideAnim = null
                        if (cancelled || !isAdded) return
                        collapsibleHeaderWrap.isVisible = false
                        collapsibleHeaderWrap.translationY = 0f
                        setAnimatedHeight(collapsibleHeaderWrap, ViewGroup.LayoutParams.WRAP_CONTENT)
                        collapsibleShelfWrap.isVisible = false
                        collapsibleShelfWrap.translationY = 0f
                        setAnimatedHeight(collapsibleShelfWrap, ViewGroup.LayoutParams.WRAP_CONTENT)
                        musicControlCard.isVisible = false
                        musicControlCard.translationY = 0f
                        setAnimatedHeight(musicControlCard, ViewGroup.LayoutParams.WRAP_CONTENT)
                        if (!keepKinoVideoVisible) {
                            videoContainer.isVisible = false
                        }
                        compactPlayerCard.translationY = 0f
                        setAnimatedHeight(compactPlayerCard, ViewGroup.LayoutParams.WRAP_CONTENT)
                        compactRestoreChip.translationY = 0f
                        setAnimatedHeight(compactRestoreChip, ViewGroup.LayoutParams.WRAP_CONTENT)
                        applyAdaptiveVideoResolutionCap(allowVariantReload = true)
                    }
                })
                start()
            }
        } else {
            // Physical slide DOWN: expand header, shelves, and full player smoothly down from top
            val startCompactH = if (compactPlayerCard.isVisible && !crossTabMusicMini) compactPlayerCard.height.coerceAtLeast(0) else 0
            val startRestoreH = if (compactRestoreChip.isVisible) compactRestoreChip.height.coerceAtLeast(0) else 0

            searchBar.isVisible = true
            statusText.isVisible = statusText.text.isNotBlank()
            updateAccountStatusBanner()
            renderPlaylistChips(currentTab)
            if (isMusicTab || isYtTab) {
                refreshHistoryShelf(isMusic = isMusicTab)
            } else if (isKinoTab) {
                refreshKinoContinueWatching(tabCache[MediaSourceType.KINO].orEmpty())
            }
            refreshDriveFitShelf()

            collapsibleHeaderWrap.isVisible = true
            setAnimatedHeight(collapsibleHeaderWrap, ViewGroup.LayoutParams.WRAP_CONTENT)
            val targetHeaderH = measureSlideTargetHeight(collapsibleHeaderWrap)
            setAnimatedHeight(collapsibleHeaderWrap, 0)

            collapsibleShelfWrap.isVisible = true
            setAnimatedHeight(collapsibleShelfWrap, ViewGroup.LayoutParams.WRAP_CONTENT)
            val targetShelfH = measureSlideTargetHeight(collapsibleShelfWrap)
            setAnimatedHeight(collapsibleShelfWrap, 0)

            val targetMusicH = if (wantMusic) {
                musicControlCard.isVisible = true
                setAnimatedHeight(musicControlCard, ViewGroup.LayoutParams.WRAP_CONTENT)
                val h = measureSlideTargetHeight(musicControlCard)
                setAnimatedHeight(musicControlCard, 0)
                h
            } else {
                musicControlCard.isVisible = false
                0
            }

            ensurePlayerViewHost(compact = false)
            val animateVidExpand = wantVideo && !videoContainer.isVisible
            val targetVidH = if (animateVidExpand) {
                videoContainer.isVisible = true
                val h = computeTargetVideoHeightPx()
                setAnimatedHeight(videoContainer, 0)
                h
            } else {
                if (!wantVideo) videoContainer.isVisible = false
                0
            }

            var cancelled = false
            compactSlideAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = animDurMs
                interpolator = easeCurve
                addUpdateListener { anim ->
                    if (!isAdded) return@addUpdateListener
                    val t = anim.animatedValue as Float
                    val inv = 1f - t
                    if (targetHeaderH > 0) {
                        setAnimatedHeight(collapsibleHeaderWrap, (targetHeaderH * t).roundToInt())
                        collapsibleHeaderWrap.translationY = -targetHeaderH * 0.35f * inv
                    }
                    if (targetShelfH > 0) {
                        setAnimatedHeight(collapsibleShelfWrap, (targetShelfH * t).roundToInt())
                        collapsibleShelfWrap.translationY = -targetShelfH * 0.25f * inv
                    }
                    if (wantMusic && targetMusicH > 0) {
                        setAnimatedHeight(musicControlCard, (targetMusicH * t).roundToInt())
                        musicControlCard.translationY = -targetMusicH * 0.25f * inv
                    }
                    if (animateVidExpand && targetVidH > 0) {
                        setAnimatedHeight(videoContainer, (targetVidH * t).roundToInt())
                    }
                    if (startCompactH > 0) {
                        setAnimatedHeight(compactPlayerCard, (startCompactH * inv).roundToInt())
                        compactPlayerCard.translationY = -slidePullPx * t
                    }
                    if (startRestoreH > 0) {
                        setAnimatedHeight(compactRestoreChip, (startRestoreH * inv).roundToInt())
                        compactRestoreChip.translationY = -slidePullPx * t
                    }
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationCancel(animation: Animator) {
                        cancelled = true
                    }
                    override fun onAnimationEnd(animation: Animator) {
                        if (compactSlideAnim === animation) compactSlideAnim = null
                        if (cancelled || !isAdded) return
                        compactPlayerCard.isVisible = crossTabMusicMini
                        compactPlayerCard.translationY = 0f
                        setAnimatedHeight(compactPlayerCard, ViewGroup.LayoutParams.WRAP_CONTENT)
                        compactRestoreChip.isVisible = false
                        compactRestoreChip.translationY = 0f
                        setAnimatedHeight(compactRestoreChip, ViewGroup.LayoutParams.WRAP_CONTENT)
                        collapsibleHeaderWrap.translationY = 0f
                        setAnimatedHeight(collapsibleHeaderWrap, ViewGroup.LayoutParams.WRAP_CONTENT)
                        collapsibleShelfWrap.translationY = 0f
                        setAnimatedHeight(collapsibleShelfWrap, ViewGroup.LayoutParams.WRAP_CONTENT)
                        musicControlCard.translationY = 0f
                        setAnimatedHeight(musicControlCard, ViewGroup.LayoutParams.WRAP_CONTENT)
                        if (wantVideo) {
                            updateVideoContainerAspectHeight()
                        }
                        applyAdaptiveVideoResolutionCap(allowVariantReload = true)
                    }
                })
                start()
            }
        }
    }

    private fun updateAccountStatusBanner() {
        // Top Account Sync/Refresh banner intentionally removed per user preference for a cleaner media panel
        if (::accountStatusRow.isInitialized) {
            accountStatusRow.isVisible = false
        }
    }

    private fun updateMusicModeView() {
        if (!isAdded || !::musicModeRow.isInitialized || isPanelTheatreMode) return
        musicModeRow.isVisible = false
        activePlaylistHeaderRow.isVisible = false
        val isMusic = (currentTab == MediaSourceType.YT_MUSIC)

        if (!isMusic) {
            musicPlaylistsPanel.isVisible = false
            if (::offlineMixPanel.isInitialized) offlineMixPanel.isVisible = false
            recycler.isVisible = true
            return
        }

        val viewingSpecificPlaylist = activePlaylistBrowseId != null
        if (musicShowOfflineMixPanel) {
            renderOfflineMixPanel()
            if (::offlineMixPanel.isInitialized) offlineMixPanel.isVisible = true
            musicPlaylistsPanel.isVisible = false
            recycler.isVisible = false
        } else if (musicShowPlaylistsPanel && !viewingSpecificPlaylist) {
            renderMusicPlaylistsPanel()
            if (::offlineMixPanel.isInitialized) offlineMixPanel.isVisible = false
            musicPlaylistsPanel.isVisible = true
            recycler.isVisible = false
        } else {
            if (::offlineMixPanel.isInitialized) offlineMixPanel.isVisible = false
            musicPlaylistsPanel.isVisible = false
            recycler.isVisible = true
            if (!viewingSpecificPlaylist && !musicShowHistoryChip) {
                val cached = tabCache[MediaSourceType.YT_MUSIC].orEmpty()
                listAdapter.submit(cached)
            }
        }
        renderPlaylistChips(MediaSourceType.YT_MUSIC)
    }

    private fun renderMusicPlaylistsPanel() {
        if (!isAdded || !::musicPlaylistsListBox.isInitialized) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)
        val tf = AppConfig.getTypeface(ctx)
        musicPlaylistsListBox.removeAllViews()

        val hasCookies = AppConfig.hasYouTubeCookieAuth(ctx)
        val isVerified = AppConfig.isGoogleAuthVerified(ctx) && tabPersonalizedState[MediaSourceType.YT_MUSIC] != false
        val playlists = playlistCache[MediaSourceType.YT_MUSIC].orEmpty()

        if (!isVerified) {
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                background = AppConfig.roundedBg(ctx, p.surfaceContainer, 18, p.outline)
                val pad = AppConfig.dp(ctx, 18, false)
                setPadding(pad, pad, pad, pad)
            }
            card.addView(TextView(ctx).apply {
                text = if (hasCookies) "Google session not linked / expired" else "Not signed in to YouTube Music"
                setTextColor(p.textPrimary)
                textSize = AppConfig.sp(ctx, 14.5f)
                typeface = tfBold
                gravity = Gravity.CENTER
            })
            card.addView(TextView(ctx).apply {
                text = if (hasCookies) {
                    "Your account cookies weren't linked to YouTube Music. Sign in again to load your real Liked Songs & Playlists."
                } else {
                    "Sign in with Google to load your personal Liked Songs, playlists, and For You mixes."
                }
                setTextColor(p.textSecondary)
                textSize = AppConfig.sp(ctx, 12f)
                typeface = tf
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 6, false) })
            val signBtn = makeCompactBtn(ctx, if (hasCookies) "Sign in Again" else "Sign in with Google") {
                (activity as? MainActivity)?.requestGoogleAccountLogin(forceSwitch = true)
            }.apply {
                background = AppConfig.roundedBg(ctx, p.primary, 16)
                setTextColor(p.onPrimary)
                typeface = tfBold
                setPadding(AppConfig.dp(ctx, 18, false), AppConfig.dp(ctx, 10, false), AppConfig.dp(ctx, 18, false), AppConfig.dp(ctx, 10, false))
            }
            card.addView(signBtn, LinearLayout.LayoutParams(-2, -2).apply { topMargin = AppConfig.dp(ctx, 12, false) })
            musicPlaylistsListBox.addView(card, LinearLayout.LayoutParams(-1, -2))
            return
        }

        if (playlists.isEmpty()) {
            musicPlaylistsListBox.addView(TextView(ctx).apply {
                text = "Loading your YouTube Music playlists..."
                setTextColor(p.textSecondary)
                textSize = AppConfig.sp(ctx, 13f)
                typeface = tf
                gravity = Gravity.CENTER
                setPadding(16, 32, 16, 32)
            })
            return
        }

        playlists.forEach { pl ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = AppConfig.roundedBg(ctx, p.surfaceContainer, 16, p.outline)
                val ph = AppConfig.dp(ctx, 10, false)
                val pv = AppConfig.dp(ctx, 9, false)
                setPadding(ph, pv, ph, pv)
                setOnClickListener { openAccountPlaylist(MediaSourceType.YT_MUSIC, pl) }
            }
            val thumb = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                background = AppConfig.roundedBg(ctx, p.surface, 12)
                VektorIcons.set(this, R.drawable.ic_music_note)
            }
            if (pl.thumbUrl.isNotBlank()) {
                loadThumbIntoView(lifecycleScope, thumbCache, thumb, pl.thumbUrl)
            }
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(ctx).apply {
                text = pl.title
                setTextColor(p.textPrimary)
                textSize = AppConfig.sp(ctx, 14f)
                typeface = tfBold
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            col.addView(TextView(ctx).apply {
                text = pl.subtitle.ifBlank { "YouTube Music Playlist" }
                setTextColor(p.textSecondary)
                textSize = AppConfig.sp(ctx, 11.5f)
                typeface = tf
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            val openBadge = TextView(ctx).apply {
                text = "Open ›"
                setTextColor(p.primary)
                textSize = AppConfig.sp(ctx, 12f)
                typeface = tfBold
            }
            val tSz = AppConfig.dp(ctx, 54, false)
            row.addView(thumb, LinearLayout.LayoutParams(tSz, tSz).apply { marginEnd = AppConfig.dp(ctx, 12, false) })
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = AppConfig.dp(ctx, 8, false) })
            row.addView(openBadge, LinearLayout.LayoutParams(-2, -2))
            musicPlaylistsListBox.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = AppConfig.dp(ctx, 8, false)
            })
        }
    }

    private fun filterKinoLibrary(rawQuery: String) {
        if (!isAdded || currentTab != MediaSourceType.KINO) return
        val full = tabCache[MediaSourceType.KINO].orEmpty()
        val q = rawQuery.trim().lowercase(Locale.US)
        if (q.isBlank()) {
            renderKinoGridState()
            showTransientStatus(if (full.isEmpty()) "Loading Kino Library..." else null)
            return
        }
        kinoActiveSeries = null
        kinoActiveSeasonNum = null
        kinoActiveMovieCollection = null
        if (::kinoBreadcrumbRow.isInitialized) kinoBreadcrumbRow.isVisible = false
        val matches = mutableListOf<MediaEntry>()
        val seen = HashSet<String>()
        for (entry in full) {
            if (entry.title.lowercase(Locale.US).contains(q) || entry.subtitle.lowercase(Locale.US).contains(q)) {
                if (seen.add(entry.groupKey.ifBlank { entry.url })) matches.add(entry)
            } else if (entry.collectionItems.isNotEmpty()) {
                for (child in entry.collectionItems) {
                    if (child.title.lowercase(Locale.US).contains(q) || child.subtitle.lowercase(Locale.US).contains(q)) {
                        if (seen.add(child.groupKey.ifBlank { child.url })) matches.add(child)
                    }
                }
            }
        }
        syncShelfPillsVisibility()
        listAdapter.submit(matches)
        showTransientStatus(if (matches.isEmpty()) "No Kino match for '$rawQuery'" else null)
    }

    private fun openAccountPlaylist(tab: MediaSourceType, pl: MediaPlaylist) {
        activePlaylistBrowseId = pl.browseId
        if (tab == MediaSourceType.YT_MUSIC) {
            context?.let { c ->
                AppConfig.setLastMusicPlaylistId(c, pl.browseId)
                AppConfig.setLastMusicPlaylistTitle(c, pl.title)
            }
            setFeedCompactMode(true, fromScroll = false)
        }
        musicShowHistoryChip = false
        activePlaylistHeaderRow.isVisible = false
        if (tab == MediaSourceType.YT_MUSIC) {
            musicShowPlaylistsPanel = false
            musicPlaylistsPanel.isVisible = false
            recycler.isVisible = true
        }
        renderPlaylistChips(tab)
        showTransientStatus("Loading ${pl.title}...")
        feedLoadJob?.cancel()
        feedLoadJob = lifecycleScope.launch {
            try {
                val items = YtExtractor.fetchPlaylistItems(requireContext(), pl.browseId, isMusic = tab == MediaSourceType.YT_MUSIC)
                if (!isAdded || currentTab != tab) return@launch
                if (items.isNotEmpty()) {
                    val isLikedPlaylist = pl.browseId == "VLLM" || pl.browseId == "LM" ||
                        pl.title.equals("Liked Songs", ignoreCase = true)
                    if (isLikedPlaylist) {
                        val c = requireContext()
                        items.forEach { t ->
                            if (t.url.isNotBlank() && AppConfig.getTrackReaction(c, t.url) == 0) {
                                AppConfig.setTrackReaction(c, t.url, 1)
                            }
                        }
                        refreshShuffleLyricsBtnStyles()
                    }
                    listAdapter.submit(items)
                    if (tab == MediaSourceType.YT_MUSIC) {
                        val activeUrl = currentPlayingEntry?.url
                        if (activeUrl == null) {
                            currentPlayingList = items
                        } else {
                            val idx = items.indexOfFirst { it.url == activeUrl }
                            if (idx >= 0) {
                                currentPlayingList = items
                                currentPlayingIndex = idx
                            }
                        }
                    }
                    showTransientStatus(null)
                } else if (!AppConfig.isGoogleAuthVerified(requireContext())) {
                    showTransientStatus("Not signed in — Sign in via Settings to view ${pl.title}")
                } else {
                    showTransientStatus("${pl.title} is empty or private")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                if (isAdded && currentTab == tab) showTransientStatus("Could not load ${pl.title}")
            }
        }
    }

    private fun switchTab(tab: MediaSourceType) {
        if (::inputBox.isInitialized) hideKeyboard(inputBox)

        // Tapping the ALREADY active tab smoothly returns to top (or exits Kino drill-down)
        if (hasInitializedTab && tab == currentTab) {
            if (tab == MediaSourceType.KINO && isKinoDrilledIn()) {
                kinoActiveSeries = null
                kinoActiveSeasonNum = null
                kinoActiveMovieCollection = null
                renderKinoGridState(scrollToTop = true)
            } else if (::recycler.isInitialized) {
                recycler.smoothScrollToPosition(0)
            }
            return
        }

        // Save exact scroll position of the tab we are leaving!
        if (hasInitializedTab && ::recycler.isInitialized) {
            tabScrollStates[currentTab] = recycler.layoutManager?.onSaveInstanceState()
        }
        hasInitializedTab = true

        currentTab = tab
        context?.let { AppConfig.setLastMediaTab(it, tab.name) }
        activePlaylistBrowseId = null
        musicShowHistoryChip = false
        kinoSearchQuery = ""
        if (isFeedCompactMode || compactSlideAnim != null) {
            isFeedCompactMode = false
            resetCollapsibleWrappersImmediate()
            ensurePlayerViewHost(compact = false)
        }
        updateTabColors()
        suggestJob?.cancel()
        suggestBox.isVisible = false
        val isKino = (tab == MediaSourceType.KINO)
        updateDynamicGridColumns(tab)
        val cached = tabCache[tab].orEmpty()

        if (!isKino) {
            if (::kinoBreadcrumbRow.isInitialized) kinoBreadcrumbRow.isVisible = false
            listAdapter.submit(cached)
        }

        expandedShelfKey = if (activeNavEtaMin > 0 && !userCollapsedDriveFitInNav && (tab == MediaSourceType.YOUTUBE || tab == MediaSourceType.KINO)) "drivefit" else null
        continueShelfReady = false
        driveFitShelfReady = false
        syncShelfPillsVisibility()
        searchBar.isVisible = true
        showTransientStatus(null)
        val isPlayingKino = currentPlayingEntry?.sourceType == MediaSourceType.KINO
        btnAudioTrack.isVisible = isKino || isPlayingKino
        if (!isKino && !isPlayingKino) btnVersionSwitch.isVisible = false
        if (tab == MediaSourceType.YT_MUSIC) {
            if (!playerPanelExpanded && currentPlayingEntry != null && currentPlayingEntry?.sourceType != MediaSourceType.YT_MUSIC) {
                currentPlayingEntry = null
            }
            playerPanelExpanded = true
            populateDefaultMusicPlayerIfNeeded()
        }
        updateAccountStatusBanner()
        updateMusicModeView()
        renderPlaylistChips(tab)
        updatePlayerPanelVisibility(animate = true)

        suppressSuggest = true
        when (tab) {
            MediaSourceType.YT_MUSIC -> {
                inputBox.setText("")
                inputBox.hint = "Search Music (e.g. Arijit Singh)..."
                refreshHistoryShelf(isMusic = true)
                if (cached.isEmpty()) {
                    loadDefaultFeedForTab(isMusic = true)
                } else {
                    showTransientStatus(null)
                }
            }
            MediaSourceType.YOUTUBE -> {
                inputBox.setText("")
                inputBox.hint = "Search YouTube Videos..."
                refreshHistoryShelf(isMusic = false)
                if (cached.isEmpty()) {
                    val savedHist = AppConfig.getMediaHistory(requireContext(), isMusic = false)
                    if (savedHist.isNotEmpty()) {
                        listAdapter.submit(savedHist)
                    }
                    loadDefaultFeedForTab(isMusic = false)
                } else {
                    showTransientStatus(null)
                }
            }
            MediaSourceType.KINO -> {
                inputBox.setText("")
                inputBox.hint = "Search Kino movies, series, episodes..."
                if (cached.isEmpty()) {
                    listAdapter.submit(emptyList())
                    showTransientStatus("Loading Kino Library...")
                    loadKinoLibrary()
                } else {
                    showTransientStatus(null)
                    renderKinoGridState(scrollToTop = false)
                }
            }
        }
        suppressSuggest = false
        refreshDriveFitShelf()

        // Restore exact saved scroll position for this tab!
        val savedScroll = tabScrollStates[tab]
        if (savedScroll != null) {
            recycler.post {
                if (isAdded && currentTab == tab) {
                    recycler.layoutManager?.onRestoreInstanceState(savedScroll)
                }
            }
        }
    }

    private fun refreshHistoryShelf(isMusic: Boolean) {
        if (!isAdded || !::continueWatchingBox.isInitialized) return
        val expectedTab = if (isMusic) MediaSourceType.YT_MUSIC else MediaSourceType.YOUTUBE
        if (currentTab != expectedTab) return
        if (isFeedCompactMode) {
            continueShelfReady = false
            syncShelfPillsVisibility()
            return
        }
        val ctx = requireContext()
        val history = AppConfig.getMediaHistory(ctx, isMusic)
        if (history.isEmpty()) {
            continueShelfReady = false
            syncShelfPillsVisibility()
            return
        }

        val p = AppConfig.getPalette(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)
        continueWatchingLabel.text = if (isMusic) "Previously Played Songs" else "Previously Watched Videos"
        continueWatchingRow.removeAllViews()

        val cardW = AppConfig.dp(ctx, if (isMusic) 104 else 156, false)
        val thumbH = AppConfig.dp(ctx, if (isMusic) 92 else 86, false)

        history.take(10).forEachIndexed { idx, entry ->
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = AppConfig.roundedBg(ctx, p.surfaceContainer, 14, p.outline)
                setPadding(AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 6, false))
                setOnClickListener {
                    currentPlayingList = history
                    currentPlayingIndex = idx
                    playEntry(entry)
                }
            }
            val iv = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                background = AppConfig.roundedBg(ctx, 0xFF0F172A.toInt(), 10)
                setImageResource(if (isMusic) R.drawable.ic_music_note else R.drawable.ic_media)
            }
            val titleTv = TextView(ctx).apply {
                text = entry.title
                setTextColor(p.textPrimary)
                textSize = AppConfig.sp(ctx, 11f)
                typeface = tfBold
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            card.addView(iv, LinearLayout.LayoutParams(-1, thumbH))
            card.addView(titleTv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 4, false) })
            continueWatchingRow.addView(card, LinearLayout.LayoutParams(cardW, -2).apply {
                marginEnd = AppConfig.dp(ctx, 8, false)
            })
            loadThumbIntoView(lifecycleScope, thumbCache, iv, entry.thumbUrl)
        }
        val cnt = minOf(history.size, 10)
        continuePillBaseLabel = if (isMusic) "Recent Songs ($cnt)" else "Recent Videos ($cnt)"
        continueShelfReady = true
        syncShelfPillsVisibility()
    }

    private fun loadDefaultFeedForTab(isMusic: Boolean) {
        val ctx = requireContext()
        val tab = if (isMusic) MediaSourceType.YT_MUSIC else MediaSourceType.YOUTUBE
        if (isMusic && !AppConfig.isNetworkOnline(ctx)) {
            val info = OfflineMusicManager.getStorageInfo(ctx)
            if (info.count > 0) {
                activePlaylistBrowseId = "__OFFLINE_DOWNLOADS__"
                musicShowPlaylistsPanel = false
                val items = OfflineMusicManager.listDownloadedEntries(ctx)
                activePlaylistHeaderRow.isVisible = false
                listAdapter.submit(items)
                renderPlaylistChips(tab)
                showTransientStatus(null)
                return
            }
        }
        val history = AppConfig.getMediaHistory(ctx, isMusic)
        val hasAuth = AppConfig.hasYouTubeCookieAuth(ctx)
        refreshHistoryShelf(isMusic)
        showTransientStatus(
            when {
                hasAuth && isMusic -> "Syncing Your Music & Playlists..."
                hasAuth -> "Syncing Your YouTube Feed & Playlists..."
                isMusic -> "Loading Music..."
                else -> "Loading Videos..."
            }
        )

        feedLoadJob?.cancel()
        feedLoadJob = lifecycleScope.launch {
            try {
                YtExtractor.refreshAuth(ctx)
                var personalizedItems: List<MediaEntry> = emptyList()
                var feedAuthed = false
                if (AppConfig.hasYouTubeCookieAuth(ctx)) {
                    val curAcc = AppConfig.getGoogleAccountName(ctx)
                    if (curAcc.isBlank() || curAcc.startsWith("Google Account")) {
                        launch {
                            val fetched = YtExtractor.fetchAccountName(ctx)
                            if (!fetched.isNullOrBlank() && isAdded) {
                                AppConfig.setGoogleAccountName(ctx, fetched)
                                updateAccountStatusBanner()
                            }
                        }
                    }
                    val feed = if (isMusic) {
                        YtExtractor.fetchPersonalizedMusicFeed(ctx)
                    } else {
                        YtExtractor.fetchPersonalizedYouTubeFeed(ctx)
                    }
                    if (!isAdded) return@launch
                    feedAuthed = feed.isPersonalized
                    tabPersonalizedState[tab] = feedAuthed
                    playlistCache[tab] = feed.playlists
                    if (currentTab == tab) {
                        renderPlaylistChips(tab)
                        if (isMusic) updateMusicModeView()
                    }
                    personalizedItems = feed.items
                } else {
                    tabPersonalizedState[tab] = false
                }

                val rawFinalItems = when {
                    isMusic && personalizedItems.isNotEmpty() -> prioritizeAudioSongs(personalizedItems)
                    personalizedItems.isNotEmpty() -> personalizedItems
                    isMusic && history.isNotEmpty() -> history
                    history.isNotEmpty() -> YtExtractor.fetchRelatedSongs(ctx, history.first().url, isMusic = isMusic)
                    else -> emptyList()
                }.ifEmpty {
                    val q = if (isMusic) "Arijit Singh Bollywood top hits audio" else "Trending India 4K videos"
                    YtExtractor.search(ctx, q, isMusic = isMusic).take(14)
                }.ifEmpty {
                    history
                }
                val finalItems = if (isMusic) prioritizeAudioSongs(rawFinalItems) else rawFinalItems

                if (!isAdded) return@launch
                if (finalItems.isNotEmpty()) {
                    tabCache[tab] = finalItems
                    if (isMusic) {
                        populateDefaultMusicPlayerIfNeeded()
                        if (currentTab == MediaSourceType.YT_MUSIC) {
                            updatePlayerPanelVisibility(animate = false)
                        }
                    }
                    if (currentTab == tab && activePlaylistBrowseId == null) {
                        if (!musicShowHistoryChip && (!isMusic || !musicShowPlaylistsPanel)) {
                            listAdapter.submit(finalItems)
                        }
                        showTransientStatus(null)
                        updateAccountStatusBanner()
                        refreshDriveFitShelf()
                    }
                } else if (currentTab == tab) {
                    updateAccountStatusBanner()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                if (isAdded && currentTab == tab) {
                    showTransientStatus(null)
                }
            }
        }
    }

    private fun getAllVersionUrls(entry: MediaEntry): List<String> {
        if (entry.versions.isEmpty()) return listOf(entry.url)
        val out = ArrayList<String>(entry.versions.size + 1)
        out.add(entry.url)
        entry.versions.forEach { v -> if (v.url !in out) out.add(v.url) }
        return out
    }

    private fun getEntryResumePosition(ctx: Context, entry: MediaEntry): Long {
        return AppConfig.getSharedResumePosition(ctx, entry.groupKey, getAllVersionUrls(entry))
    }

    private fun getEntryResumeDuration(ctx: Context, entry: MediaEntry): Long {
        return AppConfig.getSharedResumeDuration(ctx, entry.groupKey, getAllVersionUrls(entry))
    }

    private fun saveEntryResume(entry: MediaEntry, posMs: Long, durMs: Long) {
        if (!isAdded || posMs <= 5000L) return
        val ctx = requireContext()
        if (entry.sourceType == MediaSourceType.KINO) {
            AppConfig.saveSharedResumePosition(ctx, entry.groupKey, getAllVersionUrls(entry), posMs, durMs)
        } else {
            AppConfig.saveResumePosition(ctx, entry.url, posMs, durMs)
        }
    }

    fun dismissSearchOverlaysIfOutside(rawX: Float, rawY: Float) {
        if (!isAdded) return
        fun inside(v: View?): Boolean {
            if (v == null || !v.isVisible) return false
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            return rawX >= loc[0] && rawX <= loc[0] + v.width && rawY >= loc[1] && rawY <= loc[1] + v.height
        }
        val inSearch = (::searchBar.isInitialized && inside(searchBar)) ||
            (::suggestBox.isInitialized && inside(suggestBox))
        if (!inSearch && ::suggestBox.isInitialized && suggestBox.isVisible) {
            suggestBox.isVisible = false
            if (::inputBox.isInitialized) {
                val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
                imm?.hideSoftInputFromWindow(inputBox.windowToken, 0)
                inputBox.clearFocus()
            }
        }
    }

    fun handleBackPress(): Boolean {
        if (!isAdded) return false
        if (currentTab == MediaSourceType.KINO && (kinoActiveSeries != null || kinoActiveMovieCollection != null)) {
            navigateKinoBack()
            return true
        }
        return false
    }

    private fun updateKinoUpNextCapsule() {
        if (!isAdded || !::kinoUpNextCapsule.isInitialized || !::player.isInitialized) return
        val active = currentPlayingEntry
        val isKinoEp = active != null && active.sourceType == MediaSourceType.KINO && (active.seasonNum > 0 || active.episodeNum > 0)
        val hasNext = currentPlayingIndex in 0 until (currentPlayingList.size - 1)
        val dur = player.duration
        val pos = player.currentPosition
        val rem = dur - pos

        if (!isPanelTheatreMode && isKinoEp && hasNext && player.isPlaying && videoContainer.isVisible &&
            dur >= 30_000L && rem in 1_000L..15_000L && upNextDismissedForUrl != currentPlayingUrl
        ) {
            val nextEp = currentPlayingList[currentPlayingIndex + 1]
            val sec = (rem / 1000L).coerceAtLeast(1L)
            kinoUpNextTitle.text = "Up Next: ${nextEp.title}"
            kinoUpNextPlayBtn.text = "Play (${sec}s)"
            kinoUpNextCapsule.isVisible = true
        } else if (kinoUpNextCapsule.isVisible) {
            kinoUpNextCapsule.isVisible = false
        }
    }

    private fun ensureSeriesMetaLoaded(series: MediaEntry) {
        if (!isAdded) return
        val ctx = requireContext()
        val key = series.title.lowercase(Locale.US).trim()
        if (kinoSeriesMetaCache.containsKey(key)) return
        lifecycleScope.launch {
            val meta = KinoParser.resolveSeriesMetadata(ctx, series.title) ?: return@launch
            if (!isAdded) return@launch
            kinoSeriesMetaCache[key] = meta
            if (meta.showPoster.isNotBlank()) {
                series.thumbUrl = meta.showPoster
                if (currentTab == MediaSourceType.KINO && !isKinoDrilledIn()) {
                    listAdapter.updateThumbByGroup(series.groupKey, series.url, meta.showPoster)
                }
            }
            if (currentTab == MediaSourceType.KINO && kinoActiveSeries?.title?.equals(series.title, ignoreCase = true) == true) {
                val curState = recycler.layoutManager?.onSaveInstanceState()
                renderKinoGridState(scrollToTop = false)
                if (curState != null) {
                    recycler.post { if (isAdded && currentTab == MediaSourceType.KINO) recycler.layoutManager?.onRestoreInstanceState(curState) }
                }
            }
        }
    }

    private fun navigateKinoBack() {
        val series = kinoActiveSeries
        if (series != null && kinoActiveSeasonNum != null) {
            val distinctSeasons = series.collectionItems.map { it.seasonNum.coerceAtLeast(1) }.distinct()
            if (distinctSeasons.size >= 2) {
                kinoActiveSeasonNum = null
                renderKinoGridState(scrollToTop = false)
                kinoSeasonsScrollState?.let { st ->
                    recycler.post { if (isAdded && currentTab == MediaSourceType.KINO) recycler.layoutManager?.onRestoreInstanceState(st) }
                }
                return
            }
        }
        kinoActiveSeries = null
        kinoActiveSeasonNum = null
        kinoActiveMovieCollection = null
        renderKinoGridState(scrollToTop = false)
        kinoRootScrollState?.let { st ->
            recycler.post { if (isAdded && currentTab == MediaSourceType.KINO) recycler.layoutManager?.onRestoreInstanceState(st) }
        }
    }

    private fun isKinoDrilledIn(): Boolean =
        currentTab == MediaSourceType.KINO && (kinoActiveSeries != null || kinoActiveMovieCollection != null)

    private fun renderKinoGridState(scrollToTop: Boolean = true) {
        if (!isAdded || currentTab != MediaSourceType.KINO) return
        val series = kinoActiveSeries
        val movieCol = kinoActiveMovieCollection

        if (series != null) {
            ensureSeriesMetaLoaded(series)
            syncShelfPillsVisibility()
            if (::kinoBreadcrumbRow.isInitialized) kinoBreadcrumbRow.isVisible = true

            val episodes = series.collectionItems
            val seasons = episodes.map { it.seasonNum.coerceAtLeast(1) }.distinct().sorted()
            val activeS = kinoActiveSeasonNum
            val sMeta = kinoSeriesMetaCache[series.title.lowercase(Locale.US).trim()]

            if (activeS == null && seasons.size >= 2) {
                kinoBreadcrumbTitle.text = "${series.title}  •  ${seasons.size} Seasons"
                val seasonCards = seasons.map { sNum ->
                    val sEps = episodes.filter { it.seasonNum.coerceAtLeast(1) == sNum }.sortedBy { it.episodeNum }
                    // Priority: Official TVMaze Season Poster -> Show Official Poster -> Episode HD Poster
                    val seasonThumb = sMeta?.seasonPosters?.get(sNum)?.takeIf { it.isNotBlank() }
                        ?: sMeta?.showPoster?.takeIf { it.isNotBlank() }
                        ?: series.thumbUrl.takeIf { KinoParser.isHdPosterUrl(it) }
                        ?: sEps.firstOrNull { it.thumbUrl.isNotBlank() }?.thumbUrl
                        ?: series.thumbUrl
                    MediaEntry(
                        title = "Season $sNum",
                        subtitle = "${sEps.size} Episode${if (sEps.size == 1) "" else "s"}",
                        url = "__kino_season__:$sNum",
                        sourceType = MediaSourceType.KINO,
                        thumbUrl = seasonThumb,
                        groupKey = "${series.groupKey}__s$sNum",
                        qualityBadge = "Season $sNum",
                        isSeriesCollection = true,
                        seasonNum = sNum
                    )
                }
                listAdapter.submit(seasonCards)
                if (scrollToTop) recycler.scrollToPosition(0)
            } else {
                val targetS = activeS ?: seasons.firstOrNull() ?: 1
                kinoActiveSeasonNum = targetS
                val sEps = episodes.filter { it.seasonNum.coerceAtLeast(1) == targetS }.sortedBy { it.episodeNum }
                kinoBreadcrumbTitle.text = "${series.title}  •  Season $targetS (${sEps.size} EP)"
                val seasonPosterFallback = sMeta?.seasonPosters?.get(targetS)?.takeIf { it.isNotBlank() }
                    ?: sMeta?.showPoster?.takeIf { it.isNotBlank() }
                    ?: series.thumbUrl
                val displayEps = sEps.mapIndexed { idx, ep ->
                    val epNum = if (ep.episodeNum > 0) ep.episodeNum else (idx + 1)
                    val epKey = String.format(Locale.US, "S%02dE%02d", targetS, epNum)
                    val epMeta = sMeta?.episodes?.get(epKey)
                    val epBadge = String.format(Locale.US, "E%02d", epNum)

                    // Official Episode Title (TVMaze -> clean parsed filename -> Episode N)
                    val rawEpName = epMeta?.title?.takeIf { it.isNotBlank() }
                        ?: KinoParser.extractCleanEpisodeNameFromRaw(ep.versions.firstOrNull()?.rawTitle ?: ep.title, series.title)
                    val displayTitle = if (rawEpName.isNotBlank()) "$epBadge • $rawEpName" else "Episode $epNum"

                    // Official Episode Still Thumbnail -> Season Poster -> Show Poster
                    val epThumb = epMeta?.thumbUrl?.takeIf { it.isNotBlank() }
                        ?: ep.thumbUrl.takeIf { KinoParser.isHdPosterUrl(it) }
                        ?: seasonPosterFallback.ifBlank { ep.thumbUrl }

                    // Pure clean Duration only (NO WEB-DL / 1080p / codec clutter!)
                    val cleanDur = ep.durationLabel.ifBlank {
                        if ((epMeta?.runtimeMin ?: 0) > 0) "${epMeta!!.runtimeMin}m" else ""
                    }
                    ep.copy(
                        title = displayTitle,
                        subtitle = cleanDur,
                        thumbUrl = epThumb,
                        qualityBadge = epBadge,
                        durationLabel = cleanDur,
                        isSeriesCollection = false,
                        isMovieCollection = false
                    )
                }
                listAdapter.submit(displayEps)
                if (scrollToTop) recycler.scrollToPosition(0)
            }
            return
        }

        if (movieCol != null) {
            syncShelfPillsVisibility()
            if (::kinoBreadcrumbRow.isInitialized) kinoBreadcrumbRow.isVisible = true
            val movies = movieCol.collectionItems.map { mv ->
                mv.copy(
                    thumbUrl = mv.thumbUrl.ifBlank { movieCol.thumbUrl },
                    isSeriesCollection = false,
                    isMovieCollection = false
                )
            }
            kinoBreadcrumbTitle.text = "${movieCol.title}  •  ${movies.size} Movies"
            listAdapter.submit(movies)
            if (scrollToTop) recycler.scrollToPosition(0)
            return
        }

        if (::kinoBreadcrumbRow.isInitialized) kinoBreadcrumbRow.isVisible = false
        val full = tabCache[MediaSourceType.KINO].orEmpty()
        listAdapter.submit(full)
        refreshKinoContinueWatching(full)
        refreshDriveFitShelf()
        if (scrollToTop) recycler.scrollToPosition(0)
    }

    private fun openKinoEntry(entry: MediaEntry) {
        when {
            entry.url.startsWith("__kino_season__:") -> {
                val sNum = entry.url.substringAfter(":").toIntOrNull()
                if (sNum != null && kinoActiveSeries != null) {
                    kinoSeasonsScrollState = recycler.layoutManager?.onSaveInstanceState()
                    kinoActiveSeasonNum = sNum
                    renderKinoGridState(scrollToTop = true)
                }
            }
            entry.isSeriesCollection && entry.collectionItems.isNotEmpty() -> {
                kinoRootScrollState = recycler.layoutManager?.onSaveInstanceState()
                kinoActiveSeries = entry
                kinoActiveMovieCollection = null
                val seasons = entry.collectionItems.map { it.seasonNum.coerceAtLeast(1) }.distinct().sorted()
                kinoActiveSeasonNum = if (seasons.size <= 1) seasons.firstOrNull() else null
                renderKinoGridState(scrollToTop = true)
            }
            entry.isMovieCollection && entry.collectionItems.isNotEmpty() -> {
                kinoRootScrollState = recycler.layoutManager?.onSaveInstanceState()
                kinoActiveMovieCollection = entry
                kinoActiveSeries = null
                kinoActiveSeasonNum = null
                renderKinoGridState(scrollToTop = true)
            }
            entry.versions.size >= 2 -> playKinoBestQuality(entry)
            else -> playEntry(entry)
        }
    }

    private fun pickBestKinoVersionIndex(versions: List<KinoVersion>): Int {
        if (versions.size <= 1) return 0
        var bestIdx = 0
        var bestScore = Int.MIN_VALUE
        versions.forEachIndexed { idx, v ->
            val hay = "${v.qualityLabel} ${v.rawTitle}".lowercase(Locale.US)
            var score = v.qualityRank
            if (hay.contains("imax")) score += 10000
            when {
                hay.contains("2160") || hay.contains("4k") || hay.contains("uhd") -> score += 4000
                hay.contains("1440") || hay.contains("2k") -> score += 3000
                hay.contains("1080") -> score += 2000
                hay.contains("720") -> score += 1000
                hay.contains("480") -> score += 400
            }
            if (hay.contains("dolby") || hay.contains("dovi") || Regex("\\bdv\\b").containsMatchIn(hay)) score += 350
            if (hay.contains("hdr")) score += 250
            if (hay.contains("remux") || hay.contains("bluray") || hay.contains("blu-ray")) score += 220
            else if (hay.contains("web-dl") || hay.contains("webdl")) score += 140
            if (hay.contains("60fps") || hay.contains("60 fps")) score += 120
            if (hay.contains("hevc") || hay.contains("x265") || hay.contains("h265")) score += 60
            if (score > bestScore) {
                bestScore = score
                bestIdx = idx
            }
        }
        return bestIdx
    }

    private fun playKinoBestQuality(entry: MediaEntry) {
        if (entry.versions.size >= 2) {
            entry.activeVersionIdx = pickBestKinoVersionIndex(entry.versions)
        }
        playEntry(entry)
    }

    private fun showKinoSeriesPicker(series: MediaEntry) {
        if (!isAdded) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)
        val tf = AppConfig.getTypeface(ctx)
        val episodes = series.collectionItems
        val seasons = episodes.map { it.seasonNum.coerceAtLeast(1) }.distinct().sorted()
        var selectedSeason = seasons.firstOrNull() ?: 1

        val dlg = Dialog(ctx)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = AppConfig.surfaceBg(ctx, p, 22)
            val pad = AppConfig.dp(ctx, 16, false)
            setPadding(pad, pad, pad, pad)
        }

        val hdr = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, AppConfig.dp(ctx, 10, false))
        }
        val titleCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(ctx).apply {
            text = series.title
            setTextColor(p.textPrimary)
            textSize = AppConfig.sp(ctx, 17f)
            typeface = tfBold
        })
        titleCol.addView(TextView(ctx).apply {
            text = series.subtitle
            setTextColor(p.textSecondary)
            textSize = AppConfig.sp(ctx, 12f)
            typeface = tf
        })
        val btnClose = Button(ctx).apply {
            text = "Close"
            isAllCaps = false
            typeface = tfBold
            minWidth = 0
            minimumWidth = 0
            background = AppConfig.roundedBg(ctx, p.surfaceContainer, 12)
            setTextColor(p.textPrimary)
            setPadding(AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 6, false))
            setOnClickListener { dlg.dismiss() }
        }
        hdr.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = 8 })
        hdr.addView(btnClose, LinearLayout.LayoutParams(-2, -2))
        root.addView(hdr)

        val seasonRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val seasonScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(seasonRow)
        }
        val epListBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val epScroll = ScrollView(ctx).apply { addView(epListBox) }

        val seasonBtns = mutableListOf<Pair<Int, Button>>()
        fun renderEpisodesForSeason(season: Int) {
            selectedSeason = season
            seasonBtns.forEach { (sNum, b) ->
                val sel = sNum == selectedSeason
                b.background = AppConfig.roundedBg(ctx, if (sel) p.primary else p.surfaceContainer, 14)
                b.setTextColor(if (sel) p.onPrimary else p.textPrimary)
            }
            epListBox.removeAllViews()
            val seasonEps = episodes.filter { it.seasonNum.coerceAtLeast(1) == selectedSeason }
            seasonEps.forEachIndexed { idx, ep ->
                val resumeMs = getEntryResumePosition(ctx, ep)
                val durLbl = ep.durationLabel.ifBlank { KinoParser.formatDurationLabel(getEntryResumeDuration(ctx, ep)) }
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = AppConfig.roundedBg(ctx, p.surfaceContainer, 14, p.outline)
                    val ph = AppConfig.dp(ctx, 10, false)
                    val pv = AppConfig.dp(ctx, 9, false)
                    setPadding(ph, pv, ph, pv)
                    setOnClickListener {
                        dlg.dismiss()
                        currentPlayingList = seasonEps
                        currentPlayingIndex = idx
                        playKinoBestQuality(ep)
                    }
                }
                val epBadge = TextView(ctx).apply {
                    text = "E${ep.episodeNum.toString().padStart(2, '0')}"
                    setTextColor(p.onPrimary)
                    textSize = AppConfig.sp(ctx, 12f)
                    typeface = tfBold
                    gravity = Gravity.CENTER
                    background = AppConfig.roundedBg(ctx, p.primary, 10)
                }
                val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                col.addView(TextView(ctx).apply {
                    text = ep.title
                    setTextColor(p.textPrimary)
                    textSize = AppConfig.sp(ctx, 13.5f)
                    typeface = tfBold
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                val metaText = buildList {
                    if (resumeMs > 5000L) add("▶ Resume ${formatTimeMs(resumeMs)}")
                    if (durLbl.isNotBlank()) add(durLbl)
                    if (ep.versions.size >= 2) add("${ep.versions.size} Formats")
                    else if (ep.qualityBadge.isNotBlank()) add(ep.qualityBadge)
                }.joinToString(" • ")
                col.addView(TextView(ctx).apply {
                    text = metaText.ifBlank { "Tap to play" }
                    setTextColor(if (resumeMs > 5000L) 0xFF38BDF8.toInt() else p.textSecondary)
                    textSize = AppConfig.sp(ctx, 11.5f)
                    typeface = tf
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                val badgeSz = AppConfig.dp(ctx, 40, false)
                row.addView(epBadge, LinearLayout.LayoutParams(badgeSz, badgeSz).apply { marginEnd = AppConfig.dp(ctx, 10, false) })
                row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
                epListBox.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 7, false) })
            }
        }

        if (seasons.size > 1) {
            seasons.forEach { sNum ->
                val b = Button(ctx).apply {
                    text = "Season $sNum"
                    isAllCaps = false
                    typeface = tfBold
                    minWidth = 0
                    minimumWidth = 0
                    textSize = AppConfig.sp(ctx, 12f)
                    setPadding(AppConfig.dp(ctx, 14, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 14, false), AppConfig.dp(ctx, 6, false))
                    setOnClickListener { renderEpisodesForSeason(sNum) }
                }
                seasonBtns.add(sNum to b)
                seasonRow.addView(b, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 6, false) })
            }
            root.addView(seasonScroll, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 10, false) })
        }

        root.addView(epScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        renderEpisodesForSeason(selectedSeason)

        dlg.setContentView(root)
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.CENTER)
            setLayout(
                (resources.displayMetrics.widthPixels * 0.68).toInt(),
                (resources.displayMetrics.heightPixels * 0.80).toInt()
            )
            AppConfig.styleDialogWindow(this)
        }
        dlg.show()
    }

    private fun showKinoMovieCollectionPicker(collection: MediaEntry) {
        if (!isAdded) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)
        val tf = AppConfig.getTypeface(ctx)
        val parts = collection.collectionItems

        val dlg = Dialog(ctx)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = AppConfig.surfaceBg(ctx, p, 22)
            val pad = AppConfig.dp(ctx, 16, false)
            setPadding(pad, pad, pad, pad)
        }

        val hdr = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, AppConfig.dp(ctx, 10, false))
        }
        val titleCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(ctx).apply {
            text = "${collection.title} Collection"
            setTextColor(p.textPrimary)
            textSize = AppConfig.sp(ctx, 17f)
            typeface = tfBold
        })
        titleCol.addView(TextView(ctx).apply {
            text = "${parts.size} Movies"
            setTextColor(p.textSecondary)
            textSize = AppConfig.sp(ctx, 12f)
            typeface = tf
        })
        val btnClose = Button(ctx).apply {
            text = "Close"
            isAllCaps = false
            typeface = tfBold
            minWidth = 0
            minimumWidth = 0
            background = AppConfig.roundedBg(ctx, p.surfaceContainer, 12)
            setTextColor(p.textPrimary)
            setPadding(AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 6, false))
            setOnClickListener { dlg.dismiss() }
        }
        hdr.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = 8 })
        hdr.addView(btnClose, LinearLayout.LayoutParams(-2, -2))
        root.addView(hdr)

        val listBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(ctx).apply { addView(listBox) }
        parts.forEachIndexed { idx, part ->
            val resumeMs = getEntryResumePosition(ctx, part)
            val durLbl = part.durationLabel.ifBlank { KinoParser.formatDurationLabel(getEntryResumeDuration(ctx, part)) }
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = AppConfig.roundedBg(ctx, p.surfaceContainer, 14, p.outline)
                val ph = AppConfig.dp(ctx, 10, false)
                val pv = AppConfig.dp(ctx, 9, false)
                setPadding(ph, pv, ph, pv)
                setOnClickListener {
                    dlg.dismiss()
                    currentPlayingList = parts
                    currentPlayingIndex = idx
                    playKinoBestQuality(part)
                }
            }
            val thumb = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                background = AppConfig.roundedBg(ctx, 0xFF0F172A.toInt(), 8)
                VektorIcons.set(this, R.drawable.ic_media)
            }
            loadThumbIntoView(lifecycleScope, thumbCache, thumb, part.thumbUrl)

            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(ctx).apply {
                text = part.title
                setTextColor(p.textPrimary)
                textSize = AppConfig.sp(ctx, 13.5f)
                typeface = tfBold
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
            val metaText = buildList {
                if (resumeMs > 5000L) add("▶ Resume ${formatTimeMs(resumeMs)}")
                if (durLbl.isNotBlank()) add(durLbl)
                if (part.versions.size >= 2) add("${part.versions.size} Formats")
                else if (part.qualityBadge.isNotBlank()) add(part.qualityBadge)
            }.joinToString(" • ")
            col.addView(TextView(ctx).apply {
                text = metaText.ifBlank { part.subtitle }
                setTextColor(if (resumeMs > 5000L) 0xFF38BDF8.toInt() else p.textSecondary)
                textSize = AppConfig.sp(ctx, 11.5f)
                typeface = tf
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            row.addView(thumb, LinearLayout.LayoutParams(AppConfig.dp(ctx, 48, false), AppConfig.dp(ctx, 68, false)).apply {
                marginEnd = AppConfig.dp(ctx, 10, false)
            })
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            listBox.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 7, false) })
        }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        dlg.setContentView(root)
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.CENTER)
            setLayout(
                (resources.displayMetrics.widthPixels * 0.68).toInt(),
                (resources.displayMetrics.heightPixels * 0.80).toInt()
            )
            AppConfig.styleDialogWindow(this)
        }
        dlg.show()
    }

    private fun showKinoVersionPicker(entry: MediaEntry, switchAtPosMs: Long?) {
        if (!isAdded) return
        val ctx = requireContext()
        val versions = entry.versions
        if (versions.size < 2) {
            playEntry(entry, forcedSeekMs = switchAtPosMs)
            return
        }
        val resumeMs = switchAtPosMs ?: getEntryResumePosition(ctx, entry)
        val labels = versions.mapIndexed { idx, v ->
            val activeMark = if (switchAtPosMs != null && idx == entry.activeVersionIdx) "✓ " else ""
            val durStr = v.durationLabel.ifBlank { entry.durationLabel }
            val durSuffix = if (durStr.isNotBlank()) " • $durStr" else ""
            "$activeMark${v.qualityLabel}$durSuffix"
        }

        AppConfig.showMinimalListDialog(ctx, entry.title, labels, subtitle = if (resumeMs > 5000L) "Resume ${formatTimeMs(resumeMs)}" else "Select Quality") { which ->
            entry.activeVersionIdx = which.coerceIn(0, versions.lastIndex)
            playEntry(entry, forcedSeekMs = switchAtPosMs)
        }
    }

    private fun refreshKinoContinueWatching(movies: List<MediaEntry>) {
        if (!isAdded || !::continueWatchingBox.isInitialized) return
        if (isKinoDrilledIn()) {
            continueShelfReady = false
            syncShelfPillsVisibility()
            return
        }
        val ctx = requireContext()
        val flatMovies = KinoParser.flattenAllKinoItems(movies)
        val resumed = flatMovies.mapNotNull { m ->
            val pos = getEntryResumePosition(ctx, m)
            if (pos > 5000L) Triple(m, pos, maxOf(m.durationMs, getEntryResumeDuration(ctx, m))) else null
        }.sortedByDescending { it.second }.take(8)

        if (currentTab != MediaSourceType.KINO || resumed.isEmpty() || kinoSearchQuery.isNotBlank()) {
            continueShelfReady = false
            syncShelfPillsVisibility()
            return
        }

        val p = AppConfig.getPalette(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)
        continueWatchingLabel.text = "Continue Watching"
        continueWatchingRow.removeAllViews()
        val cardW = AppConfig.dp(ctx, 154, false)
        val thumbH = AppConfig.dp(ctx, 102, false)

        resumed.forEach { (entry, posMs, durMs) ->
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = AppConfig.roundedBg(ctx, p.surfaceContainer, 14, p.outline)
                setPadding(AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 6, false))
                setOnClickListener {
                    val idx = flatMovies.indexOfFirst { it.groupKey == entry.groupKey || it.url == entry.url }.coerceAtLeast(0)
                    currentPlayingList = flatMovies
                    currentPlayingIndex = idx
                    openKinoEntry(entry)
                }
                setOnLongClickListener {
                    AppConfig.showMinimalConfirmDialog(
                        ctx,
                        title = "Remove from Continue Watching?",
                        message = entry.title,
                        confirmText = "Remove",
                        destructive = true
                    ) {
                        AppConfig.clearSharedResumePosition(ctx, entry.groupKey, getAllVersionUrls(entry))
                        tabCache[MediaSourceType.KINO]?.let { refreshKinoContinueWatching(it) }
                        listAdapter.notifyDataSetChanged()
                        Toast.makeText(ctx, "Removed from Continue Watching", Toast.LENGTH_SHORT).show()
                    }
                    true
                }
            }
            val thumbWrap = FrameLayout(ctx).apply {
                clipToOutline = true
                background = AppConfig.roundedBg(ctx, 0xFF0F172A.toInt(), 10)
            }
            val iv = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                VektorIcons.set(this, R.drawable.ic_media)
            }
            val badge = TextView(ctx).apply {
                text = "▶ ${formatTimeMs(posMs)}"
                setTextColor(Color.WHITE)
                textSize = 10f
                typeface = tfBold
                background = AppConfig.roundedBg(ctx, 0xCC000000.toInt(), 8)
                setPadding(AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 2, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 2, false))
            }
            val progTrack = View(ctx).apply { setBackgroundColor(0x66FFFFFF) }
            val frac = if (durMs > 10_000L) (posMs.toFloat() / durMs.toFloat()).coerceIn(0.06f, 0.98f) else 0.35f
            val innerW = (cardW - AppConfig.dp(ctx, 12, false)).coerceAtLeast(40)
            val progFill = View(ctx).apply { setBackgroundColor(p.primary) }

            thumbWrap.addView(iv, FrameLayout.LayoutParams(-1, -1))
            if (entry.qualityBadge.isNotBlank()) {
                val verPill = TextView(ctx).apply {
                    text = entry.qualityBadge
                    setTextColor(Color.WHITE)
                    textSize = 9.5f
                    typeface = tfBold
                    background = AppConfig.roundedBg(
                        ctx,
                        if (entry.versions.size >= 2) 0xDD1D4ED8.toInt() else 0xBB0F172A.toInt(),
                        7
                    )
                    setPadding(AppConfig.dp(ctx, 5, false), AppConfig.dp(ctx, 2, false), AppConfig.dp(ctx, 5, false), AppConfig.dp(ctx, 2, false))
                }
                thumbWrap.addView(verPill, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
                    val m = AppConfig.dp(ctx, 5, false)
                    setMargins(m, m, m, m)
                })
            }
            thumbWrap.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
                val m = AppConfig.dp(ctx, 5, false)
                setMargins(m, m, m, AppConfig.dp(ctx, 7, false))
            })
            thumbWrap.addView(progTrack, FrameLayout.LayoutParams(-1, AppConfig.dp(ctx, 3, false), Gravity.BOTTOM or Gravity.START))
            thumbWrap.addView(progFill, FrameLayout.LayoutParams((innerW * frac).toInt(), AppConfig.dp(ctx, 3, false), Gravity.BOTTOM or Gravity.START))

            val titleTv = TextView(ctx).apply {
                text = entry.title
                setTextColor(p.textPrimary)
                textSize = AppConfig.sp(ctx, 11.5f)
                typeface = tfBold
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            card.addView(thumbWrap, LinearLayout.LayoutParams(-1, thumbH))
            card.addView(titleTv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = AppConfig.dp(ctx, 4, false) })
            continueWatchingRow.addView(card, LinearLayout.LayoutParams(cardW, -2).apply {
                marginEnd = AppConfig.dp(ctx, 8, false)
            })
            loadThumbIntoView(lifecycleScope, thumbCache, iv, entry.thumbUrl)
        }
        continuePillBaseLabel = "Continue (${resumed.size})"
        continueShelfReady = true
        syncShelfPillsVisibility()
    }

    private fun launchKinoPostersAndTitles(ctx: Context, items: List<MediaEntry>) {
        kinoBgJob?.cancel()
        kinoBgJob = lifecycleScope.launch {
            var durationRefreshScheduled = false
            fun triggerDurationUiRefresh() {
                if (durationRefreshScheduled || !isAdded) return
                durationRefreshScheduled = true
                uiHandler.postDelayed({
                    durationRefreshScheduled = false
                    if (!isAdded) return@postDelayed
                    val cur = tabCache[MediaSourceType.KINO] ?: return@postDelayed
                    val regrouped = KinoParser.groupMultiVersions(ctx, cur)
                    tabCache[MediaSourceType.KINO] = regrouped
                    if (currentTab == MediaSourceType.KINO) {
                        val savedPos = recycler.layoutManager?.onSaveInstanceState()
                        syncActiveKinoDrillDown(regrouped)
                        if (kinoSearchQuery.isNotBlank()) {
                            filterKinoLibrary(kinoSearchQuery)
                        } else {
                            renderKinoGridState(scrollToTop = false)
                        }
                        if (savedPos != null) {
                            recycler.post { if (isAdded && currentTab == MediaSourceType.KINO) recycler.layoutManager?.onRestoreInstanceState(savedPos) }
                        }
                    }
                }, 900L)
            }

            // Priority 1: Pre-warm top 36 streams + automatically extract exact MPD video durations!
            launch {
                KinoParser.prewarmTopMovies(ctx, items, "", limit = 36) { _, _ ->
                    triggerDurationUiRefresh()
                }
            }

            // Priority 2: Resolve missing real filenames via HEAD =dv across all items (including nested collections)
            val titleJobs = mutableListOf<Job>()
            var anyTitleUpdated = false
            val flatItems = KinoParser.flattenAllKinoItems(items)
            flatItems.forEach { entry ->
                val vers = if (entry.versions.isNotEmpty()) entry.versions else listOf(KinoVersion(entry.title, entry.url, entry.baseMediaUrl))
                vers.forEach { v ->
                    val needsMeta = v.rawTitle.startsWith("Kino Movie #") ||
                        KinoParser.parseKinoMeta(v.rawTitle, v.baseMediaUrl).isUnresolvedNoise
                    if (needsMeta) {
                        titleJobs.add(
                            launch {
                                try {
                                    val (realTitle, _) = KinoParser.resolveRealTitleAndSize(ctx, v.baseMediaUrl, v.url)
                                    if (!realTitle.isNullOrBlank() && realTitle != v.rawTitle) {
                                        v.rawTitle = realTitle
                                        anyTitleUpdated = true
                                    }
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (_: Exception) {
                                }
                            }
                        )
                    }
                }
            }

            // Priority 3: Resolve HD posters for both top-level cards and nested collection parts/episodes!
            fun fetchPostersForList(targetList: List<MediaEntry>) {
                targetList.forEach { entry ->
                    if (!KinoParser.isHdPosterUrl(entry.thumbUrl)) {
                        launch {
                            try {
                                val probeTarget = entry.collectionItems.firstOrNull() ?: entry
                                val hdPoster = KinoParser.resolveHdPoster(ctx, probeTarget)
                                if (!hdPoster.isNullOrBlank() && isAdded) {
                                    entry.thumbUrl = hdPoster
                                    if (currentTab == MediaSourceType.KINO) {
                                        listAdapter.updateThumbByGroup(entry.groupKey, entry.url, hdPoster)
                                        if (getEntryResumePosition(ctx, probeTarget) > 5000L) {
                                            tabCache[MediaSourceType.KINO]?.let { refreshKinoContinueWatching(it) }
                                        }
                                    }
                                }
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (_: Exception) {
                            }
                        }
                    }
                    // Prefetch official Season Posters + Episode Titles & Stills for Web Series!
                    if (entry.isSeriesCollection) {
                        launch {
                            try {
                                val sMeta = KinoParser.resolveSeriesMetadata(ctx, entry.title)
                                if (sMeta != null && isAdded) {
                                    kinoSeriesMetaCache[entry.title.lowercase(Locale.US).trim()] = sMeta
                                    if (sMeta.showPoster.isNotBlank()) {
                                        entry.thumbUrl = sMeta.showPoster
                                        if (currentTab == MediaSourceType.KINO && !isKinoDrilledIn()) {
                                            listAdapter.updateThumbByGroup(entry.groupKey, entry.url, sMeta.showPoster)
                                        }
                                    }
                                    if (currentTab == MediaSourceType.KINO && kinoActiveSeries?.title?.equals(entry.title, ignoreCase = true) == true) {
                                        val st = recycler.layoutManager?.onSaveInstanceState()
                                        renderKinoGridState(scrollToTop = false)
                                        if (st != null) recycler.post { if (isAdded && currentTab == MediaSourceType.KINO) recycler.layoutManager?.onRestoreInstanceState(st) }
                                    }
                                }
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (_: Exception) {
                            }
                        }
                    }
                    // Also resolve individual part posters inside Movie Collections
                    if (entry.isMovieCollection) {
                        entry.collectionItems.forEach { part ->
                            if (!KinoParser.isHdPosterUrl(part.thumbUrl)) {
                                launch {
                                    try {
                                        val hd = KinoParser.resolveHdPoster(ctx, part)
                                        if (!hd.isNullOrBlank()) part.thumbUrl = hd
                                    } catch (ce: CancellationException) {
                                        throw ce
                                    } catch (_: Exception) {
                                    }
                                }
                            }
                        }
                    }
                }
            }

            fetchPostersForList(items)

            // Wait for HEAD title resolutions, then re-group multi-versions + collections + web series!
            titleJobs.forEach { it.join() }
            if (anyTitleUpdated && isAdded) {
                val regrouped = KinoParser.groupMultiVersions(ctx, items)
                tabCache[MediaSourceType.KINO] = regrouped
                if (currentTab == MediaSourceType.KINO) {
                    syncActiveKinoDrillDown(regrouped)
                    if (kinoSearchQuery.isNotBlank()) {
                        filterKinoLibrary(kinoSearchQuery)
                    } else {
                        renderKinoGridState()
                    }
                    showTransientStatus(null)
                }
                fetchPostersForList(regrouped)
            }
        }
    }

    private fun syncActiveKinoDrillDown(freshItems: List<MediaEntry>) {
        kinoActiveSeries?.let { cur ->
            val updated = freshItems.firstOrNull {
                it.isSeriesCollection && ((cur.groupKey.isNotBlank() && it.groupKey == cur.groupKey) || it.title.equals(cur.title, ignoreCase = true))
            }
            if (updated != null) kinoActiveSeries = updated
        }
        kinoActiveMovieCollection?.let { cur ->
            val updated = freshItems.firstOrNull {
                it.isMovieCollection && ((cur.groupKey.isNotBlank() && it.groupKey == cur.groupKey) || it.title.equals(cur.title, ignoreCase = true))
            }
            if (updated != null) kinoActiveMovieCollection = updated
        }
    }

    private fun loadKinoLibrary() {
        val ctx = requireContext()
        val albumUrl = AppConfig.getKinoAlbumUrl(ctx)
        kinoBgJob?.cancel()

        // Step 1: Instant 0 ms restore from disk cache if available
        val diskCached = KinoParser.loadCachedLibrary(ctx, albumUrl)
        if (diskCached.isNotEmpty()) {
            tabCache[MediaSourceType.KINO] = diskCached
            if (currentTab == MediaSourceType.KINO) {
                syncActiveKinoDrillDown(diskCached)
                if (kinoSearchQuery.isNotBlank()) {
                    filterKinoLibrary(kinoSearchQuery)
                } else {
                    renderKinoGridState()
                }
                showTransientStatus(null)
            }
            launchKinoPostersAndTitles(ctx, diskCached)
        } else {
            showTransientStatus("Loading Kino Library...")
        }

        // Step 2: Silent live refresh + HD posters + title resolution + pre-warming
        lifecycleScope.launch {
            try {
                val items = KinoParser.loadFromLink(ctx, albumUrl)
                if (!isAdded) return@launch
                if (items.isNotEmpty()) {
                    tabCache[MediaSourceType.KINO] = items
                    if (currentTab == MediaSourceType.KINO) {
                        syncActiveKinoDrillDown(items)
                        if (kinoSearchQuery.isNotBlank()) {
                            filterKinoLibrary(kinoSearchQuery)
                        } else {
                            renderKinoGridState()
                        }
                        showTransientStatus(null)
                    }
                    launchKinoPostersAndTitles(ctx, items)
                } else if (diskCached.isEmpty()) {
                    showTransientStatus("No movies found (check album URL in Settings)")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (diskCached.isEmpty() && isAdded) {
                    showTransientStatus("Kino error: ${e.localizedMessage ?: "Check internet"}")
                }
            }
        }
    }

    private fun handleSearchOrLoad() {
        val query = inputBox.text.toString().trim()
        if (currentTab == MediaSourceType.KINO) {
            kinoSearchQuery = query
            filterKinoLibrary(query)
            return
        }
        if (query.isBlank()) return

        val activeTab = currentTab
        activePlaylistBrowseId = null
        musicShowHistoryChip = false
        if (activeTab == MediaSourceType.YT_MUSIC) {
            musicShowPlaylistsPanel = false
            updateMusicModeView()
        }
        activePlaylistHeaderRow.isVisible = false
        renderPlaylistChips(activeTab)
        showTransientStatus("Searching...")
        feedLoadJob?.cancel()
        feedLoadJob = lifecycleScope.launch {
            try {
                val items = when (activeTab) {
                    MediaSourceType.YT_MUSIC -> prioritizeAudioSongs(YtExtractor.search(requireContext(), query, isMusic = true))
                    MediaSourceType.YOUTUBE -> YtExtractor.search(requireContext(), query, isMusic = false)
                    MediaSourceType.KINO -> emptyList()
                }
                if (!isAdded) return@launch
                tabCache[activeTab] = items
                if (currentTab == activeTab) {
                    listAdapter.submit(items)
                    showTransientStatus(if (items.isEmpty()) "No results found" else null)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (isAdded) showTransientStatus("Error: ${e.localizedMessage ?: "Check internet"}")
            }
        }
    }

    private var artLoadGen: Int = 0
    private fun loadSquareAlbumArt(rawThumbUrl: String, updateAccent: Boolean = true) {
        val gen = ++artLoadGen
        val canTint = updateAccent && (currentPlayingEntry == null || currentPlayingEntry?.sourceType == MediaSourceType.YT_MUSIC)
        val activeVidFallback = currentPlayingEntry?.takeIf { it.sourceType == MediaSourceType.YT_MUSIC }?.let { OfflineMusicManager.keyFor(it) } ?: ""
        val thumbUrl = rawThumbUrl.ifBlank {
            if (activeVidFallback.length == 11) "https://i.ytimg.com/vi/$activeVidFallback/hqdefault.jpg" else ""
        }
        if (thumbUrl.isBlank()) {
            lastMusicArtBmp = null
            VektorIcons.set(musicArt, R.drawable.ic_music_note)
            if (::compactArt.isInitialized) VektorIcons.set(compactArt, R.drawable.ic_music_note)
            if (canTint) clearFrostedTint()
            return
        }
        // 0ms instant hit from already-loaded list thumbCache!
        thumbCache.get(thumbUrl)?.let { cached ->
            if (!cached.isRecycled) {
                lastMusicArtBmp = cached
                VektorIcons.clear(musicArt)
                musicArt.imageTintList = null
                musicArt.clearColorFilter()
                musicArt.setPadding(0, 0, 0, 0)
                musicArt.scaleType = ImageView.ScaleType.CENTER_CROP
                musicArt.setImageBitmap(cached)
                if (::compactArt.isInitialized) {
                    VektorIcons.clear(compactArt)
                    compactArt.imageTintList = null
                    compactArt.clearColorFilter()
                    compactArt.setPadding(0, 0, 0, 0)
                    compactArt.scaleType = ImageView.ScaleType.CENTER_CROP
                    compactArt.setImageBitmap(cached)
                }
                if (canTint) scheduleLowPriorityFrostedTint(cached)
                return
            }
        }
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val appCtx = context?.applicationContext
                var loadedBmp: Bitmap? = null
                if (thumbUrl.startsWith("file://")) {
                    val lf = java.io.File(thumbUrl.removePrefix("file://"))
                    if (lf.exists() && lf.length() > 128L) loadedBmp = decodeFileDownsampledRgb565(lf.absolutePath, 512)
                } else {
                    val activeVid = currentPlayingEntry?.let { OfflineMusicManager.keyFor(it) } ?: ""
                    if (appCtx != null && activeVid.isNotBlank()) {
                        OfflineMusicManager.getLocalThumbFile(appCtx, activeVid)?.let { lf ->
                            if (lf.length() > 128L) loadedBmp = decodeFileDownsampledRgb565(lf.absolutePath, 512)
                        }
                    }
                    if (loadedBmp == null && appCtx != null) {
                        val artDir = java.io.File(appCtx.filesDir, "vektor_thumbs").apply { if (!exists()) mkdirs() }
                        val kh = sha256HexFast(thumbUrl)
                        val df = java.io.File(artDir, "$kh.img")
                        if (df.exists() && df.length() > 128L) {
                            loadedBmp = decodeFileDownsampledRgb565(df.absolutePath, 512)
                        }
                        if (loadedBmp == null) {
                            val urlsToTry = listOf(thumbUrl, thumbUrl.replace("sddefault.jpg", "hqdefault.jpg")).distinct()
                            for (u in urlsToTry) {
                                try {
                                    val req = Request.Builder().url(u).header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA).build()
                                    TurboNetwork.backgroundClient.newCall(req).execute().use { resp ->
                                        if (resp.isSuccessful) {
                                            val bytes = resp.body?.bytes()
                                            if (bytes != null && bytes.size > 128) {
                                                val dec = decodeDownsampledRgb565(bytes, 512)
                                                if (dec != null) {
                                                    loadedBmp = dec
                                                    runCatching { df.writeBytes(bytes) }
                                                    if (activeVid.isNotBlank() && OfflineMusicManager.isDownloaded(appCtx, activeVid)) {
                                                        val safe = activeVid.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(64)
                                                        runCatching { java.io.File(java.io.File(appCtx.filesDir, "offline_music"), "$safe.jpg").writeBytes(bytes) }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    if (loadedBmp != null) break
                                } catch (_: Exception) {}
                            }
                        }
                    }
                }
                val rawBmp = loadedBmp
                if (rawBmp != null) {
                    val side = minOf(rawBmp.width, (rawBmp.height * 0.75f).toInt().coerceAtLeast(1))
                    val x = ((rawBmp.width - side) / 2).coerceAtLeast(0)
                    val y = ((rawBmp.height - side) / 2).coerceAtLeast(0)
                    val square = Bitmap.createBitmap(rawBmp, x, y, side, side)
                    if (square != rawBmp) rawBmp.recycle()
                    withContext(Dispatchers.Main) {
                        if (isAdded && gen == artLoadGen) {
                            lastMusicArtBmp = square
                            VektorIcons.clear(musicArt)
                            musicArt.imageTintList = null
                            musicArt.clearColorFilter()
                            musicArt.setPadding(0, 0, 0, 0)
                            musicArt.scaleType = ImageView.ScaleType.CENTER_CROP
                            musicArt.setImageBitmap(square)
                            if (::compactArt.isInitialized) {
                                VektorIcons.clear(compactArt)
                                compactArt.imageTintList = null
                                compactArt.clearColorFilter()
                                compactArt.setPadding(0, 0, 0, 0)
                                compactArt.scaleType = ImageView.ScaleType.CENTER_CROP
                                compactArt.setImageBitmap(square)
                            }
                            if (canTint && (currentPlayingEntry == null || currentPlayingEntry?.sourceType == MediaSourceType.YT_MUSIC)) {
                                scheduleLowPriorityFrostedTint(square)
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun updatePlayerPanelVisibility(animate: Boolean, syncTheatre: Boolean = true) {
        if (!isAdded || !::mediaRoot.isInitialized) return
        val activeEntry = currentPlayingEntry
        val isMusicTab = (currentTab == MediaSourceType.YT_MUSIC)
        val isYtTab = (currentTab == MediaSourceType.YOUTUBE)
        val displayMusicEntry = if (activeEntry?.sourceType == MediaSourceType.YT_MUSIC) activeEntry else previewMusicEntry
        val rawWantVideo = playerPanelExpanded && activeEntry != null && activeEntry.sourceType != MediaSourceType.YT_MUSIC
        // When user switches to a different tab (e.g. Kino -> Music/YouTube), collapse the foreign video into the slim 1-line strip!
        val crossTabVideoMini = rawWantVideo && activeEntry?.sourceType != currentTab && !isFullscreen
        val wantVideo = rawWantVideo && !crossTabVideoMini
        val wantMusic = isMusicTab && !wantVideo && !crossTabVideoMini && (playerPanelExpanded || activeEntry?.sourceType == MediaSourceType.YT_MUSIC)
        val crossTabMusicMini = !isMusicTab && !wantVideo && activeEntry?.sourceType == MediaSourceType.YT_MUSIC

        if (syncTheatre) {
            val shouldTheatre = shouldUsePanelTheatreMode(wantVideo)
            if (shouldTheatre != isPanelTheatreMode) {
                setPanelTheatreMode(shouldTheatre, animate)
                if (shouldTheatre) return
            } else if (isPanelTheatreMode) {
                ensurePlayerViewHost(compact = false)
                videoContainer.isVisible = true
                videoContainer.alpha = 1f
                playerView.hideController()
                setVideoOverlayControlsVisible(false, animate = false)
                mediaRoot.post { updateVideoContainerAspectHeight() }
                return
            }
        }

        if (isFeedCompactMode && (isMusicTab || isYtTab || currentTab == MediaSourceType.KINO) && !isFullscreen) {
            videoContainer.isVisible = false
            musicControlCard.isVisible = false
            if (wantMusic || crossTabMusicMini || wantVideo) {
                compactPlayerCard.isVisible = true
                compactPlayerCard.translationY = 0f
                setAnimatedHeight(compactPlayerCard, ViewGroup.LayoutParams.WRAP_CONTENT)
                compactRestoreChip.isVisible = false
                val shownEntry = if (wantVideo) activeEntry else if (isMusicTab || crossTabMusicMini) displayMusicEntry else activeEntry
                configureCompactMiniBarContent(isMusicTab || crossTabMusicMini, isYtTab || currentTab == MediaSourceType.KINO, wantVideo, shownEntry)
            } else {
                ensurePlayerViewHost(compact = false)
                compactPlayerCard.isVisible = false
                compactRestoreText.text = if (currentTab == MediaSourceType.KINO) "▼ Show Search & Continue Watching" else "▼ Show Search & Recently Played"
                compactRestoreChip.isVisible = true
                compactRestoreChip.translationY = 0f
                setAnimatedHeight(compactRestoreChip, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            return
        }

        ensurePlayerViewHost(compact = false)
        compactRestoreChip.isVisible = false
        val wasVideoVisible = videoContainer.isVisible

        if (crossTabMusicMini && !isFullscreen) {
            configureCompactMiniBarContent(true, false, false, displayMusicEntry)
            compactPlayerCard.isVisible = true
            compactPlayerCard.translationY = 0f
            setAnimatedHeight(compactPlayerCard, ViewGroup.LayoutParams.WRAP_CONTENT)
        } else if (crossTabVideoMini && !isFullscreen) {
            configureCompactMiniBarContent(false, true, true, activeEntry)
            compactPlayerCard.isVisible = true
            compactPlayerCard.translationY = 0f
            setAnimatedHeight(compactPlayerCard, ViewGroup.LayoutParams.WRAP_CONTENT)
        } else {
            compactPlayerCard.isVisible = false
        }

        musicControlCard.isVisible = wantMusic
        if (wantMusic) {
            musicControlCard.translationY = 0f
            setAnimatedHeight(musicControlCard, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        if (wantVideo) {
            if (!wasVideoVisible && animate && !isFullscreen && AppConfig.isSmoothAnimations(requireContext()) && mediaRoot.width > 0) {
                videoContainer.isVisible = true
                val targetH = computeTargetVideoHeightPx().coerceAtLeast(AppConfig.dp(requireContext(), 140, false))
                setAnimatedHeight(videoContainer, 1)
                videoContainer.alpha = 0f
                val ctx = requireContext()
                ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = (AppConfig.getSwipeAnimDurationMs(ctx) * 0.78f).toLong().coerceIn(180L, 420L)
                    interpolator = PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f)
                    addUpdateListener { a ->
                        if (!isAdded) return@addUpdateListener
                        val t = a.animatedValue as Float
                        setAnimatedHeight(videoContainer, (targetH * t).roundToInt().coerceAtLeast(1))
                        videoContainer.alpha = t
                    }
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            if (!isAdded) return
                            videoContainer.alpha = 1f
                            updateVideoContainerAspectHeight()
                        }
                    })
                    start()
                }
            } else {
                videoContainer.isVisible = true
                videoContainer.alpha = 1f
                mediaRoot.post { updateVideoContainerAspectHeight() }
            }
            if (!isPanelTheatreMode) {
                playerView.showController()
            } else {
                playerView.hideController()
                setVideoOverlayControlsVisible(false, animate = false)
            }
        } else {
            videoContainer.isVisible = false
        }
    }

    private var tintJob: Job? = null
    private fun scheduleLowPriorityVideoThumbTint(rawThumbUrl: String) {
        val cur = currentPlayingEntry
        val thumbUrl = rawThumbUrl.ifBlank {
            val ytId = if (cur?.sourceType == MediaSourceType.YOUTUBE) {
                Regex("(?:v=|youtu\\.be/|shorts/)([A-Za-z0-9_-]{11})").find(cur.url)?.groupValues?.getOrNull(1)
            } else null
            if (!ytId.isNullOrBlank()) "https://i.ytimg.com/vi/$ytId/hqdefault.jpg" else ""
        }
        if (thumbUrl.isBlank()) {
            clearFrostedTint()
            return
        }
        thumbCache[thumbUrl]?.let { cached ->
            scheduleLowPriorityFrostedTint(cached)
            return
        }
        tintJob?.cancel()
        tintJob = lifecycleScope.launch(Dispatchers.IO) {
            try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_LOWEST) } catch (_: Exception) {}
            delay(160L)
            try {
                if (thumbUrl.startsWith("file://")) {
                    val lf = java.io.File(thumbUrl.removePrefix("file://"))
                    if (lf.exists()) {
                        val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                        val bmp = BitmapFactory.decodeFile(lf.absolutePath, opts)
                        if (bmp != null) {
                            thumbCache.put(thumbUrl, bmp)
                            scheduleLowPriorityFrostedTint(bmp)
                        }
                    }
                    return@launch
                }
                val urlsToTry = listOf(thumbUrl, thumbUrl.replace("sddefault.jpg", "hqdefault.jpg")).distinct()
                for (u in urlsToTry) {
                    val req = Request.Builder()
                        .url(u)
                        .header("User-Agent", "Mozilla/5.0 (Linux; Android 9)")
                        .build()
                    val decoded = try {
                        TurboNetwork.fastProbeClient.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) null
                            else {
                                val bytes = resp.body?.bytes() ?: return@use null
                                val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                            }
                        }
                    } catch (_: Exception) { null }
                    if (decoded != null) {
                        thumbCache.put(thumbUrl, decoded)
                        scheduleLowPriorityFrostedTint(decoded)
                        break
                    }
                }
            } catch (_: Exception) {}
        }
    }

    private fun clearFrostedTint() {
        tintJob?.cancel()
        if (AppConfig.activeMonotoneHue >= 0f || AppConfig.activeMusicTintColor != 0) {
            AppConfig.activeMonotoneHue = -1f
            AppConfig.activeMusicTintColor = 0
            AppConfig.activeMusicSecondaryAccent = 0
            AppConfig.invalidatePaletteCache()
            (activity as? MainActivity)?.applyGlobalAppearance(rebuildSettings = false)
        }
    }
    private fun scheduleLowPriorityFrostedTint(bmp: Bitmap) {
        if (context == null) return
        tintJob?.cancel()
        tintJob = lifecycleScope.launch(Dispatchers.Default) {
            delay(220L)
            try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_LOWEST) } catch (_: Exception) {}
            if (currentPlayingEntry == null || bmp.isRecycled) return@launch
            val w = bmp.width; val h = bmp.height
            if (w <= 2 || h <= 2) return@launch
            val hsv = FloatArray(3)
            val bucketScore = FloatArray(12)
            val bucketHueSum = FloatArray(12)
            val bucketWeightSum = FloatArray(12)
            val bucketBestCol = IntArray(12)
            val bucketBestPixScore = FloatArray(12) { -1f }
            val steps = 10
            for (yi in 1 until steps) {
                val py = (h * yi) / steps
                for (xi in 1 until steps) {
                    val px = (w * xi) / steps
                    val pxCol = bmp.getPixel(px, py)
                    Color.colorToHSV(pxCol, hsv)
                    val sat = hsv[1]; val v = hsv[2]
                    if (sat > 0.24f && v in 0.20f..0.98f) {
                        val bIdx = ((hsv[0] / 30f).toInt()).coerceIn(0, 11)
                        // Strongly favor vivid, vibrant pixels over muted grey backgrounds
                        val pixScore = (sat * sat * 2.8f) + (v * 0.55f)
                        bucketScore[bIdx] += pixScore
                        bucketHueSum[bIdx] += hsv[0] * pixScore
                        bucketWeightSum[bIdx] += pixScore
                        if (pixScore > bucketBestPixScore[bIdx]) {
                            bucketBestPixScore[bIdx] = pixScore
                            bucketBestCol[bIdx] = pxCol
                        }
                    }
                }
            }
            var bestIdx = -1
            var bestMax = 0f
            for (i in 0 until 12) {
                if (bucketScore[i] > bestMax) { bestMax = bucketScore[i]; bestIdx = i }
            }
            // Pick a second well-separated contrasting hue (>= 45° away) for richer monotone harmony
            var secondIdx = -1
            var secondMax = 0f
            if (bestIdx >= 0) {
                for (i in 0 until 12) {
                    val dist = kotlin.math.min(kotlin.math.abs(i - bestIdx), 12 - kotlin.math.abs(i - bestIdx))
                    if (dist >= 2 && bucketScore[i] > secondMax) {
                        secondMax = bucketScore[i]
                        secondIdx = i
                    }
                }
            }
            val newHue = if (bestIdx >= 0 && bucketWeightSum[bestIdx] > 0f) {
                (bucketHueSum[bestIdx] / bucketWeightSum[bestIdx]).coerceIn(0f, 359.9f)
            } else -1f
            val primaryColor = if (bestIdx >= 0) bucketBestCol[bestIdx] else 0
            val secondaryColor = if (secondIdx >= 0 && secondMax > bestMax * 0.22f) bucketBestCol[secondIdx] else 0

            withContext(Dispatchers.Main) {
                if (!isAdded || currentPlayingEntry == null) return@withContext
                val prevHue = AppConfig.activeMonotoneHue
                val hueDiff = if (prevHue < 0f || newHue < 0f) 999f else {
                    val d = kotlin.math.abs(prevHue - newHue)
                    kotlin.math.min(d, 360f - d)
                }
                if (hueDiff >= 4f || (prevHue < 0f) != (newHue < 0f)) {
                    AppConfig.activeMonotoneHue = newHue
                    AppConfig.activeMusicTintColor = primaryColor
                    AppConfig.activeMusicSecondaryAccent = secondaryColor
                    AppConfig.invalidatePaletteCache()
                    (activity as? MainActivity)?.applyGlobalAppearance(rebuildSettings = false)
                }
            }
        }
    }

    private fun collapsePlayerPanel(stopVideo: Boolean) {
        if (isFullscreen) toggleFullscreen()
        saveCurrentResume()
        playerPanelExpanded = false
        if (stopVideo && ::player.isInitialized && currentPlayingEntry?.sourceType != MediaSourceType.YT_MUSIC) {
            player.pause()
        }
        updatePlayerPanelVisibility(animate = true)
    }

    private fun buildDataSourceFactory(headers: Map<String, String>, userAgent: String): DataSource.Factory {
        val cleanHeaders = headers.filterKeys { !it.equals("User-Agent", ignoreCase = true) }
        val upstream = OkHttpDataSource.Factory(TurboNetwork.mediaClient).setUserAgent(userAgent)
        if (cleanHeaders.isNotEmpty()) upstream.setDefaultRequestProperties(cleanHeaders)
        val cache = if (isAdded) getOrCreateMediaCache(requireContext()) else null
        return if (cache != null) {
            CacheDataSource.Factory()
                .setCache(cache)
                .setUpstreamDataSourceFactory(upstream)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        } else {
            upstream
        }
    }

    private fun playEntry(entry: MediaEntry, forcedSeekMs: Long? = null, actionLabel: String = "Loading", autoPlay: Boolean = true, recordHistory: Boolean = true) {
        val ctx = context ?: return
        val myGen = ++playRequestGen
        activePlayJob?.cancel()
        prefetchJob?.cancel()
        // Save previous playback state on main thread (ExoPlayer requires main thread access)
        saveCurrentResume()
        // Immediately stop previous track audio so user gets instant feedback on Next/Prev spam!
        if (::player.isInitialized && entry.sourceType == MediaSourceType.YT_MUSIC) {
            try {
                player.playWhenReady = false
                player.stop()
            } catch (_: Exception) {}
        }
        val prevEntry = currentPlayingEntry
        if (recordHistory && prevEntry != null && prevEntry.url != entry.url && prevEntry.sourceType == entry.sourceType) {
            if (playBackStack.lastOrNull()?.url != prevEntry.url) {
                playBackStack.add(prevEntry)
                if (playBackStack.size > 60) playBackStack.removeAt(0)
            }
            if (actionLabel != "Next") playForwardStack.clear()
        }
        currentPlayingEntry = entry
        upNextDismissedForUrl = null
        if (::kinoUpNextCapsule.isInitialized) kinoUpNextCapsule.isVisible = false
        playerPanelExpanded = true
        failedStreamUrls.clear()
        lastLoadedStream = null
        lastKinoBaseClean = ""
        lastKinoIsDash = false
        lastKinoProgHeight = 0
        ytAutoRetryCount = 0
        if (currentPlayingList.none { it.url == entry.url }) isRadioMixActive = false

        val srcHint = if (entry.sourceType == MediaSourceType.YT_MUSIC) "JioSaavn 320 kbps" else "HD"
        if (entry.sourceType == MediaSourceType.YT_MUSIC) {
            previewMusicEntry = entry
            currentLyricsResult = null
            lastHighlightedLyricIdx = -1
        }
        setTrackLoadingState(true, entry, if (actionLabel != "Loading") "$actionLabel • $srcHint" else srcHint)
        updatePlayerPanelVisibility(animate = false)
        notifyMiniPlayerState()

        activePlayJob = lifecycleScope.launch {
            try {
                // Coalesce heavy disk/UI side-effects briefly so 10x rapid Next-Next-Next taps stay zero-lag!
                val appCtx = ctx.applicationContext
                if (entry.sourceType == MediaSourceType.YT_MUSIC) {
                    val quickCache = streamUrlCache["${entry.url}|true"]
                    val isCached = quickCache != null && System.currentTimeMillis() - quickCache.first < 90 * 60_000L
                    if (!isCached) {
                        // Tiny yield so rapid Next spam cancels stale requests BEFORE hitting network/disk
                        kotlinx.coroutines.delay(90L)
                    }
                    if (myGen != playRequestGen || !isAdded) return@launch
                }
                launch(Dispatchers.IO) {
                    try {
                        AppConfig.saveLastPlayedMedia(appCtx, entry)
                        if (entry.sourceType == MediaSourceType.YOUTUBE || entry.sourceType == MediaSourceType.YT_MUSIC) {
                            AppConfig.addMediaHistory(appCtx, entry)
                        }
                    } catch (_: Exception) {}
                }
                if (entry.sourceType == MediaSourceType.YT_MUSIC) {
                    loadSquareAlbumArt(entry.thumbUrl)
                    populateUpNextMusicQueue(entry)
                    refreshShuffleLyricsBtnStyles()
                    if (isLyricsPanelOpen) fetchAndRenderLyricsForCurrentTrack()
                } else {
                    scheduleLowPriorityVideoThumbTint(entry.thumbUrl)
                }
                if (entry.sourceType == MediaSourceType.YOUTUBE || entry.sourceType == MediaSourceType.YT_MUSIC) {
                    refreshHistoryShelf(isMusic = entry.sourceType == MediaSourceType.YT_MUSIC)
                }

                requestMediaAudioFocus()
                when (entry.sourceType) {
                    MediaSourceType.KINO -> playKinoFast(entry, forcedSeekMs, myGen, autoPlay)
                    MediaSourceType.YT_MUSIC -> {
                        val localF = OfflineMusicManager.getLocalFile(appCtx, OfflineMusicManager.keyFor(entry))
                        if (localF != null) {
                            withContext(Dispatchers.Main) {
                                if (!isAdded || myGen != playRequestGen) return@withContext
                                playerPanelExpanded = true
                                updatePlayerPanelVisibility(animate = true)
                                btnAudioTrack.isVisible = false
                                btnVersionSwitch.isVisible = false
                                if (::btnVideoRadio.isInitialized) btnVideoRadio.isVisible = false
                                player.trackSelectionParameters = player.trackSelectionParameters
                                    .buildUpon()
                                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                                    .build()
                                val localDsf = androidx.media3.datasource.DefaultDataSource.Factory(appCtx)
                                val localSrc = ProgressiveMediaSource.Factory(localDsf)
                                    .createMediaSource(MediaItem.fromUri(android.net.Uri.fromFile(localF)))
                                player.setMediaSource(localSrc, true)
                                player.seekTo(if (forcedSeekMs != null && forcedSeekMs > 0L) forcedSeekMs else 0L)
                                player.prepare()
                                player.playWhenReady = autoPlay
                                setTrackLoadingState(false, entry, "Offline Audio")
                                showTransientStatus("Offline Audio • ${OfflineMusicManager.formatBytes(localF.length())}")
                            }
                        } else {
                            playYouTubeOrMusicNative(entry, audioOnly = true, forcedSeekMs = forcedSeekMs, myGen = myGen, autoPlay = autoPlay)
                        }
                    }
                    MediaSourceType.YOUTUBE -> playYouTubeOrMusicNative(entry, audioOnly = false, forcedSeekMs = forcedSeekMs, myGen = myGen, autoPlay = autoPlay)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (isAdded && myGen == playRequestGen) {
                    setTrackLoadingState(false, entry, "")
                    showTransientStatus("Playback error: ${e.localizedMessage}")
                }
            }
        }
    }

    private suspend fun playKinoFast(entry: MediaEntry, forcedSeekMs: Long? = null, myGen: Long = playRequestGen, autoPlay: Boolean = true) {
        val ctx = context ?: return
        val activeVer = entry.versions.getOrNull(entry.activeVersionIdx) ?: entry.versions.firstOrNull()
        val playUrl = activeVer?.url ?: entry.url
        val playBase = activeVer?.baseMediaUrl ?: entry.baseMediaUrl
        val resolved = KinoParser.resolveFastStream(playUrl, playBase, "")
        if (myGen != playRequestGen || !isAdded) return
        if (resolved.durationMs >= 30_000L) {
            val baseClean = playBase.substringBefore("=").trim()
            if (baseClean.isNotBlank()) AppConfig.saveKinoCachedDurationMs(ctx, baseClean, resolved.durationMs)
            entry.durationMs = resolved.durationMs
            entry.durationLabel = KinoParser.formatDurationLabel(resolved.durationMs)
            activeVer?.let {
                it.durationMs = resolved.durationMs
                it.durationLabel = entry.durationLabel
            }
        }

        playerPanelExpanded = true
        updatePlayerPanelVisibility(animate = true)
        btnAudioTrack.isVisible = true
        btnAudioTrack.text = "Audio"
        if (entry.versions.size >= 2 && activeVer != null) {
            btnVersionSwitch.text = "${activeVer.qualityLabel} ▾"
            btnVersionSwitch.isVisible = true
        } else {
            btnVersionSwitch.isVisible = false
        }

        val dsf = buildDataSourceFactory(resolved.headers, TurboNetwork.CHROME_DESKTOP_UA)
        kinoProgressiveFallbackAttempted = !resolved.isDash
        val mediaSource = if (resolved.isDash) {
            val xml = resolved.dashManifestXml
            val parsedManifest = if (!xml.isNullOrBlank()) {
                withContext(Dispatchers.IO) {
                    try {
                        DashManifestParser().parse(Uri.parse(resolved.url), xml.byteInputStream(Charsets.UTF_8))
                    } catch (_: Exception) {
                        null
                    }
                }
            } else null
            if (parsedManifest != null) {
                DashMediaSource.Factory(dsf).createMediaSource(parsedManifest)
            } else {
                DashMediaSource.Factory(dsf).createMediaSource(MediaItem.Builder().setUri(resolved.url).setCustomCacheKey("kino_${OfflineMusicManager.keyFor(entry)}").build())
            }
        } else {
            ProgressiveMediaSource.Factory(dsf).createMediaSource(MediaItem.Builder().setUri(resolved.url).setCustomCacheKey("kino_${OfflineMusicManager.keyFor(entry)}").build())
        }

        val qTag = activeVer?.qualityLabel?.ifBlank { null } ?: "HD"
        lastKinoBaseClean = playBase.substringBefore("=").trim()
        lastKinoIsDash = resolved.isDash
        lastKinoHeaders = resolved.headers
        lastKinoQualityTag = qTag
        if (::btnVideoRadio.isInitialized) btnVideoRadio.isVisible = false
        lastKinoProgHeight = when {
            resolved.url.contains("=m18") -> 360
            resolved.url.contains("=m22") -> 720
            resolved.url.contains("=m37") -> 1080
            else -> 0
        }

        currentPlayingUrl = playUrl
        lastAppliedVideoCapH = -1
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
            .build()
        if (::playerView.isInitialized && playerView.player !== player) {
            playerView.player = player
        }
        applyAdaptiveVideoResolutionCap(allowVariantReload = false)
        player.setMediaSource(mediaSource)
        player.prepare()
        val resumeMs = forcedSeekMs ?: getEntryResumePosition(ctx, entry)
        if (resumeMs > 5000L) player.seekTo(resumeMs)
        player.playWhenReady = autoPlay
        val capNow = computeDesiredVideoMaxHeight()
        val resHint = if (capNow >= 2160) "Max" else "${capNow}p"
        val tag = if (resolved.isDash) "DASH • Auto $resHint" else "Direct"
        showTransientStatus(null)
        notifyMiniPlayerState()
    }

    private suspend fun playYouTubeOrMusicNative(entry: MediaEntry, audioOnly: Boolean, forcedSeekMs: Long? = null, myGen: Long = playRequestGen, autoPlay: Boolean = true) {
        val ctx = context ?: return
        val desiredMaxH = if (audioOnly) 360 else computeDesiredVideoMaxHeight()
        val cacheKey = "${entry.url}|$audioOnly"
        val cachedPair = streamUrlCache[cacheKey]
        val cachedStream = if (cachedPair != null && System.currentTimeMillis() - cachedPair.first < 90 * 60_000L && !failedStreamUrls.contains(cachedPair.second.videoUrl)) {
            cachedPair.second
        } else null

        var stream: YtPlayableStream? = cachedStream
        // PRIMARY: JioSaavn 320 kbps AAC (~150 ms) for all Music tracks!
        if (stream == null && audioOnly && entry.sourceType == MediaSourceType.YT_MUSIC && ytAutoRetryCount == 0) {
            stream = JioSaavnExtractor.resolve320Stream(entry.title, entry.subtitle, failedStreamUrls)
            if (myGen != playRequestGen || !isAdded) return
            if (stream != null) {
                streamUrlCache[cacheKey] = System.currentTimeMillis() to stream
            } else {
                withContext(Dispatchers.Main) {
                    if (isAdded && myGen == playRequestGen) {
                        setTrackLoadingState(true, entry, "YouTube fallback")
                    }
                }
            }
        }
        // FALLBACK: YouTube (YtExtractor) if JioSaavn has no match or fails!
        if (stream == null) {
            stream = YtExtractor.getPlayableStream(
                ctx,
                entry.url,
                audioOnly = audioOnly,
                skipUrls = failedStreamUrls,
                maxHeight = desiredMaxH
            )?.also { streamUrlCache[cacheKey] = System.currentTimeMillis() to it }
        }
        if (myGen != playRequestGen || !isAdded) return

        if (stream != null) {
            lastLoadedStream = stream
            playerPanelExpanded = true
            updatePlayerPanelVisibility(animate = false)
            btnAudioTrack.isVisible = false
            btnVersionSwitch.isVisible = false
            if (::btnVideoRadio.isInitialized) btnVideoRadio.isVisible = !audioOnly

            val dsf = buildDataSourceFactory(stream.headers, stream.userAgent)
            val mediaSource = when {
                stream.isHls -> HlsMediaSource.Factory(dsf).createMediaSource(MediaItem.fromUri(stream.videoUrl))
                !stream.audioUrl.isNullOrBlank() -> {
                    val vItem = MediaItem.Builder().setUri(stream.videoUrl).setCustomCacheKey("yt_v_${OfflineMusicManager.keyFor(entry)}_${stream.selectedHeight}").build()
                    val aItem = MediaItem.Builder().setUri(stream.audioUrl).setCustomCacheKey("yt_a_${OfflineMusicManager.keyFor(entry)}").build()
                    val vSrc = ProgressiveMediaSource.Factory(dsf).createMediaSource(vItem)
                    val aSrc = ProgressiveMediaSource.Factory(dsf).createMediaSource(aItem)
                    MergingMediaSource(vSrc, aSrc)
                }
                else -> {
                    val mItem = MediaItem.Builder().setUri(stream.videoUrl).setCustomCacheKey("yt_m_${OfflineMusicManager.keyFor(entry)}_${entry.sourceType.name}").build()
                    ProgressiveMediaSource.Factory(dsf).createMediaSource(mItem)
                }
            }

            currentPlayingUrl = entry.url
            if (!audioOnly) {
                player.trackSelectionParameters = player.trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
                    .build()
                if (::playerView.isInitialized && playerView.player !== player) {
                    playerView.player = player
                }
                applyAdaptiveVideoResolutionCap(allowVariantReload = false)
            }
            player.setMediaSource(mediaSource, true)
            val resumeMs = when {
                forcedSeekMs != null -> forcedSeekMs
                audioOnly -> 0L
                else -> getEntryResumePosition(ctx, entry)
            }
            player.seekTo(if (resumeMs > 3000L) resumeMs else 0L)
            player.prepare()
            player.playWhenReady = autoPlay
            val qualityBadge = when {
                stream.sourceLabel.contains("JioSaavn") -> stream.sourceLabel
                audioOnly -> "YouTube Audio"
                else -> ""
            }
            setTrackLoadingState(false, entry, qualityBadge)
            scheduleNextTrackPrefetch(audioOnly)
            showTransientStatus(null)
            notifyMiniPlayerState()
        } else {
            setTrackLoadingState(false, entry, "")
            showTransientStatus("Stream restricted — sign in via Google Account in Settings or try another result")
        }
    }

    private var navVoiceDuckAnim: android.animation.ValueAnimator? = null
    fun setNavVoiceDuck(ducked: Boolean) {
        isNavDucked = ducked
        if (!::player.isInitialized) return
        val target = targetDuckVolume()
        navVoiceDuckAnim?.cancel()
        navVoiceDuckAnim = android.animation.ValueAnimator.ofFloat(player.volume, target).apply {
            duration = if (ducked) 180L else 360L
            addUpdateListener { anim ->
                if (::player.isInitialized) player.volume = anim.animatedValue as Float
            }
            start()
        }
    }

    fun swcPlayPause() {
        if (!::player.isInitialized) return
        if (player.isPlaying) {
            player.pause()
        } else if (currentPlayingEntry == null && currentTab == MediaSourceType.YT_MUSIC) {
            val startTrack = previewMusicEntry
                ?: AppConfig.getMediaHistory(requireContext(), isMusic = true).firstOrNull()
                ?: tabCache[MediaSourceType.YT_MUSIC]?.firstOrNull()
            if (startTrack != null) {
                playEntry(startTrack)
                return
            }
        } else {
            requestMediaAudioFocus()
            player.play()
        }
        notifyMiniPlayerState()
    }

    private var swcHeldKeyCode: Int = KeyEvent.KEYCODE_UNKNOWN
    private var swcDidHoldSeek: Boolean = false
    private var swcSeekDir: Int = 0
    private var lastSwcKeySig: String = ""
    private var lastSwcKeyWallMs: Long = 0L

    private fun swcSeekStepMs(): Long {
        return when (currentPlayingEntry?.sourceType) {
            MediaSourceType.YOUTUBE, MediaSourceType.KINO -> 10_000L
            else -> 5_000L
        }
    }

    private var lastSwcSeekStepWallMs: Long = 0L

    // Topway TS9 SWC learning systems often emit ACTION_DOWN without ACTION_UP on single taps.
    // Never start an infinite seek loop waiting for ACTION_UP; instead fire Next/Prev after 240ms
    // if no UP and no hardware repeat arrives, and only seek while real repeat/FF/RW events arrive.
    private val swcTapFallbackRunnable = Runnable {
        val code = swcHeldKeyCode
        val didSeek = swcDidHoldSeek
        stopSwcHoldSeek()
        if (!isAdded || didSeek) return@Runnable
        when (code) {
            KeyEvent.KEYCODE_MEDIA_NEXT -> swcNext()
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> swcPrev()
        }
    }

    private fun stopSwcHoldSeek() {
        uiHandler.removeCallbacks(swcTapFallbackRunnable)
        swcSeekDir = 0
        swcHeldKeyCode = KeyEvent.KEYCODE_UNKNOWN
        swcDidHoldSeek = false
    }

    fun swcSeekBy(deltaMs: Long) {
        if (!isAdded || !::player.isInitialized) return
        val dur = player.duration
        val cur = player.currentPosition.coerceAtLeast(0L)
        val maxPos = if (dur > 1000L) dur - 500L else (cur + deltaMs).coerceAtLeast(0L)
        val target = (cur + deltaMs).coerceIn(0L, maxPos.coerceAtLeast(0L))
        player.seekTo(target)
        val posSec = (target / 1000L).toInt()
        val timeStr = formatTimeMs(target)
        if (currentPlayingEntry?.sourceType == MediaSourceType.YT_MUSIC) {
            if (::musicSeek.isInitialized) musicSeek.progress = posSec
            if (::compactSeek.isInitialized) compactSeek.progress = posSec
            if (::musicTimeCur.isInitialized) musicTimeCur.text = timeStr
            if (::compactTimeCur.isInitialized) compactTimeCur.text = timeStr
            val arrow = if (deltaMs > 0L) "⏩" else "⏪"
            showTransientStatus("$arrow $timeStr")
        } else {
            val secDelta = kotlin.math.abs(deltaMs / 1000L)
            val hud = if (deltaMs > 0L) "+${secDelta}s ⏩  $timeStr" else "⏪ -${secDelta}s  $timeStr"
            showGestureHud(hud)
        }
    }

    fun handleSwcMediaKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        val isSupported = when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_MEDIA_REWIND,
            KeyEvent.KEYCODE_MEDIA_STEP_FORWARD,
            KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD -> true
            else -> false
        }
        if (!isSupported) return false

        // Deduplicate identical events delivered via both MediaSession and Activity.dispatchKeyEvent
        val now = android.os.SystemClock.uptimeMillis()
        val sig = "$code:${event.action}:${event.eventTime}:${event.repeatCount}"
        if (sig == lastSwcKeySig && (now - lastSwcKeyWallMs) < 40L) return true
        lastSwcKeySig = sig
        lastSwcKeyWallMs = now

        when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    swcPlayPause()
                }
                return true
            }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_MEDIA_STEP_FORWARD,
            KeyEvent.KEYCODE_MEDIA_REWIND,
            KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD -> {
                val dir = if (code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || code == KeyEvent.KEYCODE_MEDIA_STEP_FORWARD) 1 else -1
                if (event.action == KeyEvent.ACTION_DOWN) {
                    uiHandler.removeCallbacks(swcTapFallbackRunnable)
                    if (event.repeatCount == 0 || (now - lastSwcSeekStepWallMs) >= 180L) {
                        lastSwcSeekStepWallMs = now
                        swcSeekBy(dir * swcSeekStepMs())
                    }
                    return true
                } else if (event.action == KeyEvent.ACTION_UP) {
                    stopSwcHoldSeek()
                    return true
                }
            }
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                val dir = if (code == KeyEvent.KEYCODE_MEDIA_NEXT) 1 else -1
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (event.repeatCount == 0) {
                        stopSwcHoldSeek()
                        swcHeldKeyCode = code
                        swcDidHoldSeek = false
                        uiHandler.postDelayed(swcTapFallbackRunnable, 240L)
                    } else {
                        uiHandler.removeCallbacks(swcTapFallbackRunnable)
                        swcHeldKeyCode = code
                        swcDidHoldSeek = true
                        if ((now - lastSwcSeekStepWallMs) >= 180L) {
                            lastSwcSeekStepWallMs = now
                            swcSeekBy(dir * swcSeekStepMs())
                        }
                    }
                    return true
                } else if (event.action == KeyEvent.ACTION_UP) {
                    val wasPending = swcHeldKeyCode == code
                    val wasHoldSeek = swcDidHoldSeek
                    stopSwcHoldSeek()
                    if (wasPending && !wasHoldSeek) {
                        if (code == KeyEvent.KEYCODE_MEDIA_NEXT) swcNext() else swcPrev()
                    }
                    return true
                }
            }
        }
        return false
    }

    fun swcNext() {
        val activeSrc = currentPlayingEntry?.sourceType
        val fwdIdx = if (activeSrc != null) {
            playForwardStack.indexOfLast { it.sourceType == activeSrc }
        } else {
            playForwardStack.lastIndex
        }
        if (fwdIdx >= 0) {
            val nextFromHistory = playForwardStack.removeAt(fwdIdx)
            val listIdx = currentPlayingList.indexOfFirst { it.url == nextFromHistory.url }
            if (listIdx >= 0) currentPlayingIndex = listIdx
            playEntry(nextFromHistory, actionLabel = "Next", recordHistory = true)
            return
        }
        if (currentPlayingList.isEmpty()) {
            val fallback = tabCache[MediaSourceType.YT_MUSIC].orEmpty()
            if (fallback.isEmpty()) {
                showTransientStatus("No songs queued yet")
                return
            }
            currentPlayingList = fallback
            currentPlayingIndex = 0
        } else {
            currentPlayingIndex = if (isMusicShuffleEnabled && currentPlayingList.size > 2) {
                val recentUrls = playBackStack.takeLast(minOf(6, currentPlayingList.size - 2)).map { it.url }.toSet()
                var nextIdx = -1
                repeat(12) {
                    val cand = kotlin.random.Random.nextInt(currentPlayingList.size)
                    if (cand != currentPlayingIndex && currentPlayingList[cand].url !in recentUrls) {
                        nextIdx = cand
                        return@repeat
                    }
                }
                if (nextIdx < 0) {
                    nextIdx = (currentPlayingIndex + 1 + kotlin.random.Random.nextInt(currentPlayingList.size - 1)) % currentPlayingList.size
                }
                nextIdx
            } else {
                (currentPlayingIndex + 1) % currentPlayingList.size
            }
        }
        playEntry(currentPlayingList[currentPlayingIndex], actionLabel = "Next")
    }

    private fun refreshShuffleLyricsBtnStyles() {
        if (!isAdded || !::btnMusicShuffle.isInitialized) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        btnMusicShuffle.background = if (isMusicShuffleEnabled) AppConfig.roundedBg(ctx, p.primary, 999) else AppConfig.floatingSurfaceBg(ctx, p, 999)
        btnMusicShuffle.setColorFilter(if (isMusicShuffleEnabled) p.onPrimary else p.textPrimary)
        btnMusicLyrics.background = if (isLyricsPanelOpen) AppConfig.roundedBg(ctx, p.primary, 999) else AppConfig.floatingSurfaceBg(ctx, p, 999)
        btnMusicLyrics.setColorFilter(if (isLyricsPanelOpen) p.onPrimary else p.textPrimary)
        val key = (currentPlayingEntry ?: previewMusicEntry)?.url.orEmpty()
        val react = AppConfig.getTrackReaction(ctx, key)
        if (::btnMusicLike.isInitialized) {
            val liked = react == 1
            btnMusicLike.background = if (liked) AppConfig.roundedBg(ctx, p.primary, 999) else AppConfig.floatingSurfaceBg(ctx, p, 999)
            btnMusicLike.setColorFilter(if (liked) p.onPrimary else p.textPrimary)
        }
        if (::btnMusicDislike.isInitialized) {
            val disliked = react == -1
            btnMusicDislike.background = if (disliked) AppConfig.roundedBg(ctx, 0xFFEF4444.toInt(), 999) else AppConfig.floatingSurfaceBg(ctx, p, 999)
            btnMusicDislike.setColorFilter(if (disliked) Color.WHITE else p.textPrimary)
        }
        if (::btnMusicRadio.isInitialized) {
            btnMusicRadio.background = if (isRadioMixActive) AppConfig.roundedBg(ctx, p.primary, 999) else AppConfig.floatingSurfaceBg(ctx, p, 999)
            btnMusicRadio.setColorFilter(if (isRadioMixActive) p.onPrimary else p.textPrimary)
        }
        if (::btnVideoRadio.isInitialized) {
            val showVidRadio = currentPlayingEntry?.sourceType == MediaSourceType.YOUTUBE
            btnVideoRadio.isVisible = showVidRadio
            btnVideoRadio.background = if (isRadioMixActive) AppConfig.roundedBg(ctx, p.primary, 12) else AppConfig.roundedBg(ctx, 0x88000000.toInt(), 12)
            btnVideoRadio.setColorFilter(if (isRadioMixActive) p.onPrimary else Color.WHITE)
        }
    }

    private fun fetchAndRenderLyricsForCurrentTrack() {
        if (!isAdded || !::lyricsPanelBox.isInitialized) return
        val entry = currentPlayingEntry ?: previewMusicEntry
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)
        lyricsFetchJob?.cancel()
        lyricsPanelBox.removeAllViews()
        if (entry == null) {
            lyricsPanelBox.addView(TextView(ctx).apply {
                text = "Play a song to view lyrics"
                gravity = Gravity.CENTER
                setTextColor(p.textSecondary)
                textSize = AppConfig.sp(ctx, 12.5f)
            })
            return
        }
        lyricsPanelBox.addView(TextView(ctx).apply {
            text = "Finding lyrics for ${entry.title}..."
            gravity = Gravity.CENTER
            setTextColor(p.textSecondary)
            textSize = AppConfig.sp(ctx, 12f)
        })
        lyricsFetchJob = lifecycleScope.launch {
            val playerReadyForEntry = ::player.isInitialized &&
                player.playbackState == Player.STATE_READY &&
                currentPlayingUrl == entry.url &&
                player.duration in 20_000L..1_800_000L
            val liveDurMs = if (playerReadyForEntry) player.duration else entry.durationMs
            val durSec = if (liveDurMs in 20_000L..1_800_000L) (liveDurMs / 1000L).toInt() else 0
            if (playerReadyForEntry) lyricsFetchedRealDurForUrl = entry.url
            val res = LyricsManager.fetchLyrics(ctx, entry.title, entry.subtitle, entry.url, durSec)
            if (!isAdded || (currentPlayingEntry?.url != entry.url && previewMusicEntry?.url != entry.url)) return@launch
            currentLyricsResult = res
            lastHighlightedLyricIdx = -1
            lyricsPanelBox.removeAllViews()
            if (res == null) {
                lyricsPanelBox.addView(TextView(ctx).apply {
                    text = "Lyrics unavailable for this track"
                    gravity = Gravity.CENTER
                    setTextColor(p.textSecondary)
                    textSize = AppConfig.sp(ctx, 12.5f)
                })
                return@launch
            }
            if (res.synced.isNotEmpty()) {
                res.synced.forEachIndexed { idx, line ->
                    lyricsPanelBox.addView(TextView(ctx).apply {
                        tag = idx
                        text = line.text
                        gravity = Gravity.CENTER
                        textSize = AppConfig.sp(ctx, 13f)
                        typeface = tfBold
                        setTextColor(p.textSecondary)
                        setPadding(0, AppConfig.dp(ctx, 4, false), 0, AppConfig.dp(ctx, 4, false))
                        setOnClickListener {
                            if (::player.isInitialized) player.seekTo(line.timeMs)
                        }
                    })
                }
                if (::player.isInitialized) syncLyricsHighlight(player.currentPosition)
            } else {
                lyricsPanelBox.addView(TextView(ctx).apply {
                    text = res.plain
                    gravity = Gravity.CENTER
                    textSize = AppConfig.sp(ctx, 12.5f)
                    setTextColor(p.textPrimary)
                    setLineSpacing(AppConfig.dp(ctx, 4, false).toFloat(), 1f)
                })
            }
        }
    }

    private fun syncLyricsHighlight(posMs: Long) {
        val res = currentLyricsResult ?: return
        if (res.synced.isEmpty() || !::lyricsPanelBox.isInitialized) return
        var activeIdx = -1
        for (i in res.synced.indices) {
            if (res.synced[i].timeMs <= posMs + 120L) activeIdx = i else break
        }
        if (activeIdx == lastHighlightedLyricIdx || activeIdx < 0) return
        val ctx = context ?: return
        val p = AppConfig.getPalette(ctx)
        val activeColor = if (p.isDark) Color.WHITE else p.primary
        for (i in 0 until lyricsPanelBox.childCount) {
            val tv = lyricsPanelBox.getChildAt(i) as? TextView ?: continue
            if (i == activeIdx) {
                tv.setTextColor(activeColor)
                tv.alpha = 1f
                tv.textSize = AppConfig.sp(ctx, 15f)
            } else {
                tv.setTextColor(p.textSecondary)
                tv.alpha = if (i < activeIdx) 0.42f else 0.66f
                tv.textSize = AppConfig.sp(ctx, 12.5f)
            }
        }
        lastHighlightedLyricIdx = activeIdx
        (lyricsPanelBox.getChildAt(activeIdx) as? TextView)?.let { activeTv ->
            val scrollYTarget = (activeTv.top + activeTv.height / 2 - lyricsPanelScroll.height / 2).coerceAtLeast(0)
            lyricsPanelScroll.smoothScrollTo(0, scrollYTarget)
        }
    }

    private fun renderOfflineMixPanel() {
        if (!isAdded || !::offlineMixBox.isInitialized) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val tf = AppConfig.getTypeface(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)
        offlineMixBox.removeAllViews()

        val info = OfflineMusicManager.getStorageInfo(ctx)
        val dp4 = AppConfig.dp(ctx, 4, false)
        val dp8 = AppConfig.dp(ctx, 8, false)
        val dp10 = AppConfig.dp(ctx, 10, false)
        val dp12 = AppConfig.dp(ctx, 12, false)
        val dp14 = AppConfig.dp(ctx, 14, false)

        // Clean Header: Title + Storage + Close
        val hdr = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp10)
        }
        hdr.addView(TextView(ctx).apply {
            text = "Save Offline  •  ${info.count} saved (${OfflineMusicManager.formatBytes(info.usedBytes)})"
            textSize = AppConfig.sp(ctx, 13f)
            typeface = tfBold
            setTextColor(p.textPrimary)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp8 })
        hdr.addView(Button(ctx).apply {
            text = "Done"
            isAllCaps = false
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            textSize = AppConfig.sp(ctx, 11.5f)
            typeface = tfBold
            background = AppConfig.roundedBg(ctx, p.surfaceContainer, 12, p.outline)
            setTextColor(p.textPrimary)
            setPadding(dp12, AppConfig.dp(ctx, 5, false), dp12, AppConfig.dp(ctx, 5, false))
            setOnClickListener {
                musicShowOfflineMixPanel = false
                updateMusicModeView()
            }
        })
        offlineMixBox.addView(hdr)

        // Live Progress Bar (only visible while downloading)
        val progressCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = AppConfig.roundedBg(ctx, p.surfaceContainer, 14, p.primary)
            setPadding(dp12, dp8, dp12, dp8)
            visibility = View.GONE
        }
        val progTop = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val statusTv = TextView(ctx).apply {
            textSize = AppConfig.sp(ctx, 11.5f)
            typeface = tfBold
            setTextColor(p.textPrimary)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val btnStop = Button(ctx).apply {
            text = "Stop"
            isAllCaps = false
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            textSize = AppConfig.sp(ctx, 11f)
            typeface = tfBold
            background = AppConfig.roundedBg(ctx, 0xFFDC2626.toInt(), 10)
            setTextColor(Color.WHITE)
            setPadding(dp10, dp4, dp10, dp4)
            setOnClickListener {
                offlineMixDownloadJob?.cancel()
                offlineMixDownloadJob = null
                progressCard.visibility = View.GONE
                showTransientStatus("Download stopped")
            }
        }
        progTop.addView(statusTv, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp8 })
        progTop.addView(btnStop)
        val progBar = android.widget.ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
        }
        progressCard.addView(progTop)
        progressCard.addView(progBar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp4 })
        offlineMixBox.addView(progressCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp10 })

        fun startDownload(entries: List<MediaEntry>, maxCount: Int = 30) {
            val todo = entries
                .filter { it.sourceType == MediaSourceType.YT_MUSIC }
                .distinctBy { OfflineMusicManager.keyFor(it) }
                .filter { OfflineMusicManager.keyFor(it).isNotBlank() && !OfflineMusicManager.isDownloaded(ctx, OfflineMusicManager.keyFor(it)) }
                .take(maxCount)
            if (todo.isEmpty()) {
                showTransientStatus("Already saved offline ✓")
                return
            }
            offlineMixDownloadJob?.cancel()
            progressCard.visibility = View.VISIBLE
            progBar.progress = 0
            statusTv.text = "Starting (${todo.size} songs)..."
            offlineMixDownloadJob = lifecycleScope.launch {
                var saved = 0
                for ((i, song) in todo.withIndex()) {
                    if (!isAdded) break
                    progBar.progress = (((i + 1) * 100) / todo.size).coerceIn(1, 100)
                    statusTv.text = "Saving ${i + 1}/${todo.size}: ${song.title}"
                    val resolved = try { YtExtractor.getStrictAudioDownloadStream(ctx, song.url) } catch (_: Exception) { null }
                    val url = resolved?.videoUrl.orEmpty()
                    val ua = resolved?.userAgent.orEmpty()
                    if (url.isNotBlank() && OfflineMusicManager.downloadEntry(ctx, song, url, ua)) saved++
                }
                if (isAdded) {
                    progressCard.visibility = View.GONE
                    showTransientStatus("Saved $saved/${todo.size} offline ✓")
                    renderPlaylistChips(MediaSourceType.YT_MUSIC)
                    renderOfflineMixPanel()
                }
            }
        }

        fun addSimpleTile(title: String, subtitle: String, btnLabel: String, primary: Boolean, onClick: () -> Unit) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = AppConfig.surfaceBg(ctx, p, 14)
                setPadding(dp14, dp12, dp12, dp12)
            }
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(ctx).apply {
                text = title
                textSize = AppConfig.sp(ctx, 13f)
                typeface = tfBold
                setTextColor(p.textPrimary)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            col.addView(TextView(ctx).apply {
                text = subtitle
                textSize = AppConfig.sp(ctx, 11f)
                typeface = tf
                setTextColor(p.textSecondary)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            val btn = Button(ctx).apply {
                text = btnLabel
                isAllCaps = false
                minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
                textSize = AppConfig.sp(ctx, 12f)
                typeface = tfBold
                background = if (primary) AppConfig.roundedBg(ctx, p.primary, 12) else AppConfig.roundedBg(ctx, p.surfaceContainer, 12, p.outline)
                setTextColor(if (primary) p.onPrimary else p.textPrimary)
                setPadding(dp14, dp8, dp14, dp8)
                setOnClickListener { onClick() }
            }
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp10 })
            row.addView(btn)
            offlineMixBox.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp8 })
        }

        // 1. This Song (Now Playing)
        val activeSong = currentPlayingEntry?.takeIf { it.sourceType == MediaSourceType.YT_MUSIC } ?: previewMusicEntry
        if (activeSong != null) {
            val key = OfflineMusicManager.keyFor(activeSong)
            val saved = key.isNotBlank() && OfflineMusicManager.isDownloaded(ctx, key)
            addSimpleTile(
                title = "Save This Song",
                subtitle = if (saved) "${activeSong.title}  •  Saved ✓" else activeSong.title,
                btnLabel = if (saved) "Delete" else "Download",
                primary = !saved
            ) {
                if (saved) {
                    OfflineMusicManager.deleteDownload(ctx, key)
                    showTransientStatus("Removed from Downloads")
                    renderPlaylistChips(MediaSourceType.YT_MUSIC)
                    renderOfflineMixPanel()
                } else {
                    startDownload(listOf(activeSong), maxCount = 1)
                }
            }
        }

        // 2. Current Queue / Playlist
        val queue = currentPlayingList
            .filter { it.sourceType == MediaSourceType.YT_MUSIC }
            .ifEmpty { tabCache[MediaSourceType.YT_MUSIC].orEmpty() }
            .distinctBy { OfflineMusicManager.keyFor(it) }
        val newInQueue = queue.filter { OfflineMusicManager.keyFor(it).isNotBlank() && !OfflineMusicManager.isDownloaded(ctx, OfflineMusicManager.keyFor(it)) }
        addSimpleTile(
            title = "Save Current Queue",
            subtitle = if (newInQueue.isEmpty()) "All ${queue.size} songs already saved ✓" else "${newInQueue.size} new songs (~${newInQueue.size * 4} MB)",
            btnLabel = if (newInQueue.isEmpty()) "Saved ✓" else "Save All",
            primary = newInQueue.isNotEmpty()
        ) {
            startDownload(newInQueue, maxCount = 30)
        }

        // 3. One simple Auto-Save Recent row
        val autoRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = AppConfig.surfaceBg(ctx, p, 14)
            setPadding(dp14, dp10, dp12, dp10)
        }
        val autoCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        autoCol.addView(TextView(ctx).apply {
            text = "Auto-Save Recent Songs"
            textSize = AppConfig.sp(ctx, 12.5f)
            typeface = tfBold
            setTextColor(p.textPrimary)
        })
        autoCol.addView(TextView(ctx).apply {
            text = "Automatically keep recent 20 songs offline"
            textSize = AppConfig.sp(ctx, 11f)
            typeface = tf
            setTextColor(p.textSecondary)
        })
        val sw = android.widget.Switch(ctx).apply {
            isChecked = AppConfig.isOfflineMixAutoEnabled(ctx)
            setOnCheckedChangeListener { _, checked ->
                AppConfig.setOfflineMixAutoEnabled(ctx, checked)
                AppConfig.setOfflineMixSongCount(ctx, 20)
            }
        }
        autoRow.addView(autoCol, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp8 })
        autoRow.addView(sw)
        offlineMixBox.addView(autoRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp8 })

        // 4. Download Playlist (Signed-in YT Music Playlists OR Quick Mix Playlists)
        val ytPlaylists = playlistCache[MediaSourceType.YT_MUSIC].orEmpty()
        val plCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = AppConfig.surfaceBg(ctx, p, 14)
            setPadding(dp14, dp10, dp12, dp8)
        }
        plCard.addView(TextView(ctx).apply {
            text = "Download Playlist"
            textSize = AppConfig.sp(ctx, 12.5f)
            typeface = tfBold
            setTextColor(p.textPrimary)
            setPadding(0, 0, 0, AppConfig.dp(ctx, 6, false))
        })
        if (ytPlaylists.isNotEmpty()) {
            ytPlaylists.take(8).forEach { pl ->
                val pRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp4, 0, dp4)
                }
                pRow.addView(TextView(ctx).apply {
                    text = pl.title
                    textSize = AppConfig.sp(ctx, 12f)
                    typeface = tf
                    setTextColor(p.textPrimary)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp8 })
                pRow.addView(Button(ctx).apply {
                    text = "Download"
                    isAllCaps = false
                    minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
                    textSize = AppConfig.sp(ctx, 11.5f)
                    typeface = tfBold
                    background = AppConfig.roundedBg(ctx, p.surfaceContainer, 10, p.outline)
                    setTextColor(p.textPrimary)
                    setPadding(dp12, AppConfig.dp(ctx, 6, false), dp12, AppConfig.dp(ctx, 6, false))
                    setOnClickListener {
                        progressCard.visibility = View.VISIBLE
                        progBar.progress = 0
                        statusTv.text = "Loading ${pl.title}..."
                        offlineMixDownloadJob?.cancel()
                        offlineMixDownloadJob = lifecycleScope.launch {
                            val tracks = try { YtExtractor.fetchPlaylistItems(ctx, pl.browseId, isMusic = true) } catch (_: Exception) { emptyList() }
                            if (!isAdded) return@launch
                            if (tracks.isEmpty()) {
                                progressCard.visibility = View.GONE
                                showTransientStatus("Could not load ${pl.title}")
                            } else {
                                startDownload(tracks, maxCount = 30)
                            }
                        }
                    }
                })
                plCard.addView(pRow, LinearLayout.LayoutParams(-1, -2))
            }
        } else {
            val quickMixes = listOf(
                "Top Bollywood" to "top bollywood hit songs 2025 2026 audio",
                "Romantic Drive" to "best bollywood romantic hindi songs arijit singh",
                "Punjabi Hits" to "latest punjabi hit songs driving mix",
                "90s Retro" to "90s bollywood evergreen hit hindi songs",
                "Lo-Fi Night Drive" to "hindi lofi slow reverb night drive songs"
            )
            quickMixes.forEach { (mTitle, mQuery) ->
                val pRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp4, 0, dp4)
                }
                pRow.addView(TextView(ctx).apply {
                    text = mTitle
                    textSize = AppConfig.sp(ctx, 12f)
                    typeface = tf
                    setTextColor(p.textPrimary)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp8 })
                pRow.addView(Button(ctx).apply {
                    text = "Download"
                    isAllCaps = false
                    minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
                    textSize = AppConfig.sp(ctx, 11.5f)
                    typeface = tfBold
                    background = AppConfig.roundedBg(ctx, p.surfaceContainer, 10, p.outline)
                    setTextColor(p.textPrimary)
                    setPadding(dp12, AppConfig.dp(ctx, 6, false), dp12, AppConfig.dp(ctx, 6, false))
                    setOnClickListener {
                        progressCard.visibility = View.VISIBLE
                        progBar.progress = 0
                        statusTv.text = "Finding $mTitle..."
                        offlineMixDownloadJob?.cancel()
                        offlineMixDownloadJob = lifecycleScope.launch {
                            val tracks = try { YtExtractor.search(ctx, mQuery, isMusic = true) } catch (_: Exception) { emptyList() }
                            if (!isAdded) return@launch
                            if (tracks.isEmpty()) {
                                progressCard.visibility = View.GONE
                                showTransientStatus("No tracks found for $mTitle")
                            } else {
                                startDownload(tracks, maxCount = 20)
                            }
                        }
                    }
                })
                plCard.addView(pRow, LinearLayout.LayoutParams(-1, -2))
            }
        }
        offlineMixBox.addView(plCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp8 })

        // 5. Visual Storage Usage Bar (Device Used vs Free + Offline Music share)
        val statFs = try { android.os.StatFs(ctx.filesDir.absolutePath) } catch (_: Exception) { null }
        val totalBytes = statFs?.totalBytes?.coerceAtLeast(1L) ?: (info.freeBytes + info.usedBytes).coerceAtLeast(1L)
        val availBytes = statFs?.availableBytes ?: info.freeBytes
        val usedDeviceBytes = (totalBytes - availBytes).coerceAtLeast(0L)
        val usedPct = ((usedDeviceBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)

        val storageCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = AppConfig.surfaceBg(ctx, p, 14)
            setPadding(dp14, dp10, dp14, dp12)
        }
        val stHdr = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        stHdr.addView(TextView(ctx).apply {
            text = "Device Storage"
            textSize = AppConfig.sp(ctx, 12f)
            typeface = tfBold
            setTextColor(p.textPrimary)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        stHdr.addView(TextView(ctx).apply {
            text = "$usedPct% full  •  ${OfflineMusicManager.formatBytes(availBytes)} free"
            textSize = AppConfig.sp(ctx, 11f)
            typeface = tfBold
            setTextColor(if (usedPct >= 88) 0xFFEF4444.toInt() else p.textSecondary)
        })
        storageCard.addView(stHdr)

        val barTrack = FrameLayout(ctx).apply {
            background = AppConfig.roundedBg(ctx, p.surfaceContainer, 999, p.outline)
            clipToOutline = true
        }
        val barFill = View(ctx).apply {
            background = AppConfig.roundedBg(ctx, if (usedPct >= 88) 0xFFEF4444.toInt() else p.primary, 999)
        }
        barTrack.addView(barFill, FrameLayout.LayoutParams(0, -1, Gravity.START))
        barTrack.post {
            val fillW = ((barTrack.width * usedPct) / 100f).toInt().coerceAtLeast(AppConfig.dp(ctx, 6, false))
            barFill.layoutParams = FrameLayout.LayoutParams(fillW, -1, Gravity.START)
        }
        storageCard.addView(barTrack, LinearLayout.LayoutParams(-1, AppConfig.dp(ctx, 8, false)).apply {
            topMargin = dp8
            bottomMargin = AppConfig.dp(ctx, 6, false)
        })
        storageCard.addView(TextView(ctx).apply {
            text = "${OfflineMusicManager.formatBytes(usedDeviceBytes)} / ${OfflineMusicManager.formatBytes(totalBytes)} used  •  Offline Music: ${OfflineMusicManager.formatBytes(info.usedBytes)} (${info.count} songs)"
            textSize = AppConfig.sp(ctx, 10.5f)
            typeface = tf
            setTextColor(p.textSecondary)
        })
        offlineMixBox.addView(storageCard, LinearLayout.LayoutParams(-1, -2))
    }
    fun handleBackPressIfNeeded(): Boolean {
        if (isFullscreen) {
            toggleFullscreen()
            return true
        }
        return false
    }

    fun swcPrev() {
        val activeSrc = currentPlayingEntry?.sourceType
        val backIdx = if (activeSrc != null) {
            playBackStack.indexOfLast { it.sourceType == activeSrc }
        } else {
            playBackStack.lastIndex
        }
        if (backIdx >= 0) {
            currentPlayingEntry?.let { cur ->
                if (playForwardStack.lastOrNull()?.url != cur.url) {
                    playForwardStack.add(cur)
                    if (playForwardStack.size > 60) playForwardStack.removeAt(0)
                }
            }
            val prev = playBackStack.removeAt(backIdx)
            val listIdx = currentPlayingList.indexOfFirst { it.url == prev.url }
            if (listIdx >= 0) currentPlayingIndex = listIdx
            playEntry(prev, actionLabel = "Prev", recordHistory = false)
            return
        }
        if (currentPlayingList.isEmpty()) {
            val fallback = tabCache[MediaSourceType.YT_MUSIC].orEmpty()
            if (fallback.isEmpty()) {
                showTransientStatus("No songs queued yet")
                return
            }
            currentPlayingList = fallback
            currentPlayingIndex = 0
        } else {
            val safeIdx = currentPlayingIndex.coerceIn(0, currentPlayingList.lastIndex)
            currentPlayingIndex = if (safeIdx <= 0) currentPlayingList.lastIndex else safeIdx - 1
        }
        playEntry(currentPlayingList[currentPlayingIndex], actionLabel = "Prev", recordHistory = false)
    }

    private fun saveCurrentResume() {
        val active = currentPlayingEntry
        val c = context ?: return
        if (active == null && currentPlayingUrl == null) return
        if (isAdded && ::player.isInitialized && player.playbackState != Player.STATE_IDLE) {
            val pos = player.currentPosition.coerceAtLeast(0L)
            AppConfig.setLastMediaPosMs(c, pos)
            AppConfig.setLastMediaWasPlaying(c, player.isPlaying)
            AppConfig.setLastMediaTab(c, currentTab.name)
            if (pos > 2000L) {
                val dur = player.duration.coerceAtLeast(0L)
                if (active != null) {
                    saveEntryResume(active, pos, dur)
                } else {
                    currentPlayingUrl?.let { url ->
                        AppConfig.saveResumePosition(c, url, pos, dur)
                    }
                }
                if (currentTab == MediaSourceType.KINO) {
                    tabCache[MediaSourceType.KINO]?.let { refreshKinoContinueWatching(it) }
                }
            }
        }
    }

    private fun toggleFullscreen() {
        if (!isFullscreen && isPanelTheatreMode) {
            setPanelTheatreMode(false, animate = false)
        }
        if (!isFullscreen && (isFeedCompactMode || compactSlideAnim != null)) {
            isFeedCompactMode = false
            resetCollapsibleWrappersImmediate()
            searchBar.isVisible = true
            statusText.isVisible = statusText.text.isNotBlank()
        }
        ensurePlayerViewHost(compact = false)
        val fsContainer = requireActivity().findViewById<FrameLayout>(R.id.fullscreenContainer)
        (videoContainer.parent as? ViewGroup)?.removeView(videoContainer)
        isFullscreen = !isFullscreen

        if (isFullscreen) {
            VektorIcons.set(btnInPlayerFullscreen, R.drawable.ic_fullscreen_exit)
            fsContainer.removeAllViews()
            fsContainer.addView(videoContainer, FrameLayout.LayoutParams(-1, -1))
            fsContainer.isVisible = true
            applyAdaptiveVideoResolutionCap(allowVariantReload = true)
        } else {
            VektorIcons.set(btnInPlayerFullscreen, R.drawable.ic_fullscreen)
            fsContainer.removeAllViews()
            fsContainer.isVisible = false
            val insertIdx = mediaRoot.indexOfChild(musicControlCard).coerceAtLeast(0)
            mediaRoot.addView(videoContainer, insertIdx, LinearLayout.LayoutParams(-1, AppConfig.dp(requireContext(), 210, false)))
            mediaRoot.post {
                evaluatePanelTheatreMode(animate = false)
                updateVideoContainerAspectHeight()
                applyAdaptiveVideoResolutionCap(allowVariantReload = true)
            }
        }
    }

    private val videoSongHintRx = Regex(
        "\\b(official\\s+video|full\\s+video|music\\s+video|video\\s+song|lyrical\\s+video|4k\\s+video|hd\\s+video|teaser|trailer)\\b",
        RegexOption.IGNORE_CASE
    )

    private fun prioritizeAudioSongs(items: List<MediaEntry>): List<MediaEntry> {
        if (items.size <= 1) return items
        val audioFirst = ArrayList<MediaEntry>(items.size)
        val videoLater = ArrayList<MediaEntry>()
        for (item in items) {
            val hay = "${item.title} ${item.subtitle}"
            if (videoSongHintRx.containsMatchIn(hay)) {
                videoLater.add(item)
            } else {
                audioFirst.add(item)
            }
        }
        if (audioFirst.isEmpty() || videoLater.isEmpty()) return items
        audioFirst.addAll(videoLater)
        return audioFirst
    }

    override fun onStart() {
        super.onStart()
        // Seamlessly re-attach video surface when returning from Home or another app
        if (::playerView.isInitialized && ::player.isInitialized && playerView.player !== player) {
            playerView.player = player
        }
    }

    override fun onPause() {
        super.onPause()
        saveCurrentResume()
    }

    override fun onStop() {
        super.onStop()
        // Detach only the video surface (NEVER pause ExoPlayer!) so both Music & Videos
        // continue playing smoothly in the background on Android 9 / Topway TS9.
        if (::playerView.isInitialized && ::player.isInitialized && player.isPlaying) {
            playerView.player = null
        }
    }

    private fun attachSwcMediaSession(ctx: Context, targetPlayer: ExoPlayer) {
        try { mediaSession?.release() } catch (_: Exception) {}
        mediaSession = null
        try {
            val swcPlayer = object : ForwardingPlayer(targetPlayer) {
                override fun getAvailableCommands(): Player.Commands {
                    return super.getAvailableCommands().buildUpon()
                        .addAll(
                            Player.COMMAND_SEEK_TO_NEXT,
                            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                            Player.COMMAND_SEEK_TO_PREVIOUS,
                            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                            Player.COMMAND_SEEK_FORWARD,
                            Player.COMMAND_SEEK_BACK
                        )
                        .build()
                }

                override fun isCommandAvailable(command: Int): Boolean {
                    return when (command) {
                        Player.COMMAND_SEEK_TO_NEXT,
                        Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                        Player.COMMAND_SEEK_TO_PREVIOUS,
                        Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                        Player.COMMAND_SEEK_FORWARD,
                        Player.COMMAND_SEEK_BACK -> true
                        else -> super.isCommandAvailable(command)
                    }
                }

                override fun hasNextMediaItem(): Boolean = true
                override fun hasPreviousMediaItem(): Boolean = true
                override fun seekToNext() { uiHandler.post { swcNext() } }
                override fun seekToNextMediaItem() { uiHandler.post { swcNext() } }
                override fun seekToPrevious() { uiHandler.post { swcPrev() } }
                override fun seekToPreviousMediaItem() { uiHandler.post { swcPrev() } }
                override fun seekForward() { uiHandler.post { swcSeekBy(swcSeekStepMs()) } }
                override fun seekBack() { uiHandler.post { swcSeekBy(-swcSeekStepMs()) } }
            }
            mediaSession = MediaSession.Builder(ctx, swcPlayer)
                .setCallback(object : MediaSession.Callback {
                    @Suppress("DEPRECATION")
                    override fun onMediaButtonEvent(
                        session: MediaSession,
                        controllerInfo: MediaSession.ControllerInfo,
                        intent: Intent
                    ): Boolean {
                        val ev = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT)
                        if (ev != null && handleSwcMediaKeyEvent(ev)) {
                            return true
                        }
                        return super.onMediaButtonEvent(session, controllerInfo, intent)
                    }
                })
                .build()
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        panelTheatreAnim?.cancel()
        panelTheatreAnim = null
        compactSlideAnim?.cancel()
        compactSlideAnim = null
        activePlayJob?.cancel()
        upNextRadioJob?.cancel()
        pendingResSwitchJob?.cancel()
        kinoBgJob?.cancel()
        feedLoadJob?.cancel()
        suggestJob?.cancel()
        uiHandler.removeCallbacksAndMessages(null)
        audioFocusRequest?.let { req ->
            try { audioManager?.abandonAudioFocusRequest(req) } catch (_: Exception) {}
        }
        saveCurrentResume()
        context?.let { VektorPlaybackService.stop(it) }
        stopSwcHoldSeek()
        releaseShadowPlayer()
        try { mediaSession?.release() } catch (_: Exception) {}
        if (::player.isInitialized) player.release()
    }

    private class SimpleMediaAdapter(
        private val ctx: Context,
        private val scope: CoroutineScope,
        private val thumbCache: LruCache<String, Bitmap>,
        private val onItemClick: (List<MediaEntry>, Int) -> Unit
    ) : RecyclerView.Adapter<SimpleMediaAdapter.VH>() {

        private val items = mutableListOf<MediaEntry>()
        private var itemsSnapshot: List<MediaEntry> = emptyList()

        fun submit(newItems: List<MediaEntry>) {
            val oldList = items.toList()
            val diff = androidx.recyclerview.widget.DiffUtil.calculateDiff(object : androidx.recyclerview.widget.DiffUtil.Callback() {
                override fun getOldListSize(): Int = oldList.size
                override fun getNewListSize(): Int = newItems.size
                override fun areItemsTheSame(o: Int, n: Int): Boolean =
                    oldList[o].url == newItems[n].url && oldList[o].sourceType == newItems[n].sourceType
                override fun areContentsTheSame(o: Int, n: Int): Boolean {
                    val a = oldList[o]; val b = newItems[n]
                    return a.title == b.title && a.subtitle == b.subtitle && a.thumbUrl == b.thumbUrl && a.qualityBadge == b.qualityBadge
                }
            })
            items.clear()
            items.addAll(newItems)
            itemsSnapshot = newItems.toList()
            diff.dispatchUpdatesTo(this)
        }

        fun updateThumbByGroup(groupKey: String, url: String, newThumb: String) {
            val idx = items.indexOfFirst { (groupKey.isNotBlank() && it.groupKey == groupKey) || it.url == url }
            if (idx >= 0) {
                items[idx].thumbUrl = newThumb
                notifyItemChanged(idx)
            }
        }

        override fun getItemViewType(position: Int): Int {
            return if (items[position].sourceType == MediaSourceType.KINO) 1 else 0
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            if (viewType == 1) {
                // Kino v4.6.0 Style Cinematic Poster Card (2-column Grid) with Multi-Version Badge
                val m = AppConfig.dp(ctx, 5, false)
                val cornerPx = AppConfig.dp(ctx, 14, false).toFloat()
                val card = FrameLayout(parent.context).apply {
                    outlineProvider = object : android.view.ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: android.graphics.Outline) {
                            outline.setRoundRect(0, 0, view.width, view.height, cornerPx)
                        }
                    }
                    clipToOutline = true
                    foreground = AppConfig.posterGlassRimDrawable(ctx, 14)
                    layoutParams = RecyclerView.LayoutParams(-1, AppConfig.dp(ctx, 174, false)).apply {
                        setMargins(m, m, m, m)
                    }
                }
                val thumb = ImageView(parent.context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }
                val scrim = View(parent.context).apply {
                    background = GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        intArrayOf(0x0E000000, 0x1E0D1118, 0xEB0B0F17.toInt())
                    )
                }
                val badgeTv = TextView(parent.context).apply {
                    setTextColor(Color.WHITE)
                    textSize = 10f
                    maxLines = 1
                    visibility = View.GONE
                    setPadding(AppConfig.dp(ctx, 7, false), AppConfig.dp(ctx, 3, false), AppConfig.dp(ctx, 7, false), AppConfig.dp(ctx, 3, false))
                }
                val textCol = LinearLayout(parent.context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 4, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 7, false))
                }
                val title = TextView(parent.context).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
                val sub = TextView(parent.context).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                val progBar = View(parent.context).apply { visibility = View.GONE }
                textCol.addView(title)
                textCol.addView(sub)
                card.addView(thumb, FrameLayout.LayoutParams(-1, -1))
                card.addView(scrim, FrameLayout.LayoutParams(-1, -1))
                card.addView(badgeTv, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
                    val bm = AppConfig.dp(ctx, 7, false)
                    setMargins(bm, bm, bm, bm)
                })
                card.addView(textCol, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
                card.addView(progBar, FrameLayout.LayoutParams(-1, AppConfig.dp(ctx, 3, false), Gravity.BOTTOM or Gravity.START))
                return VH(card, thumb, title, sub, progBar, badgeTv, isKinoGrid = true)
            }

            // YouTube / Music Row with Thumbnail
            val hGap = AppConfig.dp(ctx, 3, false)
            val row = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply {
                    setMargins(hGap, 0, hGap, AppConfig.dp(ctx, 7, false))
                }
            }
            val thumb = ImageView(parent.context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
            }
            val textCol = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
            }
            val title = TextView(parent.context).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            val sub = TextView(parent.context).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            textCol.addView(title)
            textCol.addView(sub)
            row.addView(thumb, LinearLayout.LayoutParams(AppConfig.dp(ctx, 100, false), AppConfig.dp(ctx, 56, false)).apply {
                marginEnd = AppConfig.dp(ctx, 10, false)
            })
            row.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f))
            return VH(row, thumb, title, sub, null, null, isKinoGrid = false)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val p = AppConfig.getPalette(ctx)
            val tfBold = AppConfig.getTypeface(ctx, extraBold = true)
            val tfReg = AppConfig.getTypeface(ctx)
            val themeHash = (p.surfaceContainer * 31) xor (p.outline * 17) xor (p.textPrimary) xor (if (p.isDark) 1 else 0)

            if (holder.isKinoGrid) {
                if (holder.boundThemeHash != themeHash) {
                    holder.boundThemeHash = themeHash
                    holder.itemView.background = AppConfig.roundedBg(ctx, 0xFF0F172A.toInt(), 14, p.outline)
                    holder.title.textSize = AppConfig.sp(ctx, 12.5f)
                    holder.title.setTextColor(Color.WHITE)
                    holder.title.typeface = tfBold
                    holder.sub.textSize = AppConfig.sp(ctx, 10.5f)
                    holder.sub.typeface = tfReg
                    holder.badgeTv?.typeface = tfBold
                }
                val cachedBmp = if (item.thumbUrl.isNotBlank()) thumbCache.get(item.thumbUrl) else null
                if (cachedBmp != null) {
                    holder.thumb.tag = item.thumbUrl
                    holder.thumb.setImageBitmap(cachedBmp)
                } else {
                    holder.thumb.setImageDrawable(StoryPosterDrawable(item.title, item.qualityBadge))
                    if (item.thumbUrl.isNotBlank()) {
                        loadThumbIntoView(scope, thumbCache, holder.thumb, item.thumbUrl, maxDim = 420)
                    } else {
                        holder.thumb.tag = ""
                    }
                }

                holder.title.text = item.title

                holder.badgeTv?.apply {
                    if (item.qualityBadge.isNotBlank()) {
                        text = item.qualityBadge
                        val isHighlighted = item.isSeriesCollection || item.isMovieCollection || item.versions.size >= 2
                        val pillColor = if (isHighlighted) p.primary else 0xCC0F172A.toInt()
                        val fgColor = if (isHighlighted) p.onPrimary else Color.WHITE
                        if (holder.boundBadgeColor != pillColor) {
                            holder.boundBadgeColor = pillColor
                            background = AppConfig.roundedBg(ctx, pillColor, 8)
                            setTextColor(fgColor)
                        }
                        visibility = View.VISIBLE
                    } else {
                        visibility = View.GONE
                    }
                }

                val isClubbed = item.isSeriesCollection || item.isMovieCollection
                val allUrls = if (item.versions.isEmpty()) listOf(item.url) else (listOf(item.url) + item.versions.map { it.url }).distinct()
                val resumeMs = if (isClubbed) 0L else AppConfig.getSharedResumePosition(ctx, item.groupKey, allUrls)
                val durMs = AppConfig.getSharedResumeDuration(ctx, item.groupKey, allUrls)
                if (resumeMs > 5000L) {
                    val sec = (resumeMs / 1000L).coerceAtLeast(0L)
                    val ts = String.format(Locale.US, "%d:%02d", sec / 60L, sec % 60L)
                    val verSuffix = if (item.versions.size >= 2) " • ${item.versions.size} Formats" else ""
                    holder.sub.isVisible = true
                    holder.sub.text = "▶ Resume $ts$verSuffix"
                    holder.sub.setTextColor(p.primary)
                    holder.progBar?.apply {
                        visibility = View.VISIBLE
                        setBackgroundColor(p.primary)
                        val frac = if (durMs > 10_000L) (resumeMs.toFloat() / durMs.toFloat()).coerceIn(0.08f, 0.98f) else 0.35f
                        post {
                            val pw = (holder.itemView.width * frac).toInt().coerceAtLeast(12)
                            layoutParams = (layoutParams as FrameLayout.LayoutParams).apply { width = pw }
                        }
                    }
                } else {
                    val cleanSub = item.subtitle.trim()
                    holder.sub.text = cleanSub
                    holder.sub.isVisible = cleanSub.isNotBlank()
                    holder.sub.setTextColor(0xFFCBD5E1.toInt())
                    holder.progBar?.visibility = View.GONE
                }
                holder.itemView.setOnClickListener { val pIdx = holder.bindingAdapterPosition; if (pIdx in itemsSnapshot.indices) onItemClick(itemsSnapshot, pIdx) }
                return
            }

            if (holder.boundThemeHash != themeHash) {
                holder.boundThemeHash = themeHash
                val padH = AppConfig.dp(ctx, 8, false)
                val padV = AppConfig.dp(ctx, 6, false)
                holder.itemView.background = AppConfig.floatingSurfaceBg(ctx, p, 14)
                holder.itemView.setPadding(padH, padV, padH, padV)
                holder.thumb.background = AppConfig.roundedBg(ctx, p.surface, 10)
                holder.title.textSize = AppConfig.sp(ctx, 12.5f)
                holder.title.setTextColor(p.textPrimary)
                holder.title.typeface = tfBold
                holder.sub.textSize = AppConfig.sp(ctx, 10.5f)
                holder.sub.setTextColor(p.textSecondary)
                holder.sub.typeface = tfReg
            }

            val isMusic = item.sourceType == MediaSourceType.YT_MUSIC
            val thumbW = AppConfig.dp(ctx, if (isMusic) 42 else 82, false)
            val thumbH = AppConfig.dp(ctx, if (isMusic) 42 else 46, false)
            (holder.thumb.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                if (lp.width != thumbW || lp.height != thumbH) {
                    lp.width = thumbW
                    lp.height = thumbH
                    holder.thumb.layoutParams = lp
                }
            }
            val cachedBmp = if (item.thumbUrl.isNotBlank()) thumbCache.get(item.thumbUrl) else null
            if (cachedBmp != null) {
                holder.thumb.tag = item.thumbUrl
                holder.thumb.setImageBitmap(cachedBmp)
            } else {
                VektorIcons.set(holder.thumb, if (isMusic) R.drawable.ic_music_note else R.drawable.ic_media)
                loadThumbIntoView(scope, thumbCache, holder.thumb, item.thumbUrl, maxDim = 280)
            }

            holder.title.text = item.title
            holder.sub.text = item.subtitle

            holder.itemView.setOnClickListener { val pIdx = holder.bindingAdapterPosition; if (pIdx in itemsSnapshot.indices) onItemClick(itemsSnapshot, pIdx) }
        }

        override fun getItemCount(): Int = items.size

        class VH(
            v: View,
            val thumb: ImageView,
            val title: TextView,
            val sub: TextView,
            val progBar: View?,
            val badgeTv: TextView?,
            val isKinoGrid: Boolean,
            var boundThemeHash: Int = 0,
            var boundBadgeColor: Int = 0
        ) : RecyclerView.ViewHolder(v)
    }

    companion object {
        @Volatile private var sharedMediaCache: SimpleCache? = null
        private val HEX_CHARS = "0123456789abcdef".toCharArray()
        private fun sha256HexFast(input: String): String {
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
            val out = CharArray(digest.size * 2)
            for (i in digest.indices) {
                val v = digest[i].toInt() and 0xFF
                out[i * 2] = HEX_CHARS[v ushr 4]
                out[i * 2 + 1] = HEX_CHARS[v and 0x0F]
            }
            return String(out)
        }
        private val inFlightThumbs = java.util.concurrent.ConcurrentHashMap<String, MutableList<java.lang.ref.WeakReference<ImageView>>>()

        private fun decodeFileDownsampledRgb565(path: String, maxDim: Int): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            val w = bounds.outWidth
            val h = bounds.outHeight
            var sample = 1
            if (w > 0 && h > 0) {
                while ((w / (sample * 2)) >= maxDim || (h / (sample * 2)) >= maxDim) {
                    sample *= 2
                }
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            return BitmapFactory.decodeFile(path, opts)
        }

        private fun decodeDownsampledRgb565(bytes: ByteArray, maxDim: Int): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val w = bounds.outWidth
            val h = bounds.outHeight
            var sample = 1
            if (w > 0 && h > 0) {
                while ((w / (sample * 2)) >= maxDim || (h / (sample * 2)) >= maxDim) {
                    sample *= 2
                }
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        }

        private fun loadThumbIntoView(
            scope: CoroutineScope,
            cache: LruCache<String, Bitmap>,
            iv: ImageView,
            url: String,
            maxDim: Int = 320
        ) {
            iv.tag = url
            if (url.isBlank()) return
            cache.get(url)?.let { cached ->
                iv.setImageBitmap(cached)
                return
            }
            val ref = java.lang.ref.WeakReference(iv)
            val existing = inFlightThumbs[url]
            if (existing != null) {
                synchronized(existing) { existing.add(ref) }
                return
            }
            val waiters = mutableListOf(ref)
            val prev = inFlightThumbs.putIfAbsent(url, waiters)
            if (prev != null) {
                synchronized(prev) { prev.add(ref) }
                return
            }
            val appCtx = iv.context.applicationContext
            scope.launch(Dispatchers.IO) {
                var bmp: Bitmap? = null
                try {
                    if (url.startsWith("file://")) {
                        val lf = java.io.File(url.removePrefix("file://"))
                        if (lf.exists() && lf.length() > 128L) {
                            bmp = decodeFileDownsampledRgb565(lf.absolutePath, maxDim)
                            bmp?.let { cache.put(url, it) }
                        }
                    } else {
                    val thumbDir = java.io.File(appCtx.filesDir, "vektor_thumbs").apply { if (!exists()) mkdirs() }
                    val keyHash = sha256HexFast(url)
                    val diskFile = java.io.File(thumbDir, "$keyHash.img")
                    if (diskFile.exists() && diskFile.length() > 128L) {
                        bmp = decodeFileDownsampledRgb565(diskFile.absolutePath, maxDim)
                        bmp?.let { cache.put(url, it) }
                    }
                    if (bmp == null) {
                        val rb = Request.Builder()
                            .url(url)
                            .header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA)
                        if (url.contains("googleusercontent.com")) {
                            rb.header("Origin", "https://photos.google.com")
                            rb.header("Referer", "https://photos.google.com/")
                        }
                        TurboNetwork.backgroundClient.newCall(rb.build()).execute().use { resp ->
                            if (resp.isSuccessful) {
                                val bytes = resp.body?.bytes()
                                if (bytes != null && bytes.size > 128) {
                                    bmp = decodeDownsampledRgb565(bytes, maxDim)
                                    if (bmp != null) {
                                        cache.put(url, bmp!!)
                                        try { diskFile.writeBytes(bytes) } catch (_: Exception) {}
                                    }
                                }
                            }
                        }
                    }
                    }
                } catch (_: Exception) {
                } finally {
                    val list = inFlightThumbs.remove(url)
                    val decoded = bmp
                    if (decoded != null && list != null) {
                        val targets = synchronized(list) { list.mapNotNull { it.get() } }
                        if (targets.isNotEmpty()) {
                            withContext(Dispatchers.Main) {
                                for (target in targets) {
                                    if (target.tag == url) target.setImageBitmap(decoded)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
