package com.car.dash

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.util.Log
import android.util.LruCache
import android.widget.HorizontalScrollView
import kotlinx.coroutines.CoroutineScope
import okhttp3.Request
import android.view.GestureDetector
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.MediaSession
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import android.graphics.drawable.GradientDrawable
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URL
import java.util.Locale

@OptIn(UnstableApi::class)
class MediaHubFragment : Fragment() {

    private var currentTab = MediaSourceType.KINO
    private lateinit var player: ExoPlayer
    private var mediaSession: MediaSession? = null
    private lateinit var playerView: PlayerView
    private lateinit var videoContainer: FrameLayout
    private lateinit var btnInPlayerFullscreen: ImageButton
    private lateinit var btnAudioTrack: Button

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

    private lateinit var mediaRoot: LinearLayout
    private lateinit var searchBar: LinearLayout
    private lateinit var inputBox: EditText
    private lateinit var suggestBox: LinearLayout
    private lateinit var actionBtn: Button
    private lateinit var micBtn: ImageButton
    private lateinit var statusText: TextView
    private lateinit var continueWatchingBox: LinearLayout
    private lateinit var continueWatchingLabel: TextView
    private lateinit var continueWatchingRow: LinearLayout
    private lateinit var recycler: RecyclerView
    private lateinit var listAdapter: SimpleMediaAdapter
    private val thumbCache = LruCache<String, Bitmap>(80)
    private lateinit var btnMusic: Button
    private lateinit var btnYt: Button
    private lateinit var btnKino: Button

    private val tabCache = mutableMapOf<MediaSourceType, List<MediaEntry>>()
    private var currentPlayingList: List<MediaEntry> = emptyList()
    private var currentPlayingIndex: Int = -1
    private var currentPlayingEntry: MediaEntry? = null
    private var currentPlayingUrl: String? = null
    private var activePlayJob: Job? = null
    private var kinoBgJob: Job? = null
    private var suggestJob: Job? = null
    private var suppressSuggest = false
    private var isFullscreen = false
    private var playerPanelExpanded = false
    private lateinit var btnCollapseVideo: ImageButton
    private lateinit var btnCollapseMusic: ImageButton
    private var kinoProgressiveFallbackAttempted = false
    private var radioFetching = false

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
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> player.volume = 0.22f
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
                player.volume = 1.0f
                if (pausedByTransientFocusLoss) {
                    pausedByTransientFocusLoss = false
                    player.play()
                }
            }
        }
    }

    private val uiHandler = Handler(Looper.getMainLooper())
    private val seekTick = object : Runnable {
        override fun run() {
            if (::player.isInitialized && ::musicSeek.isInitialized && musicControlCard.isVisible) {
                val dur = player.duration.coerceAtLeast(1L)
                val pos = player.currentPosition.coerceAtLeast(0L)
                musicSeek.max = (dur / 1000L).toInt().coerceAtLeast(1)
                musicSeek.progress = (pos / 1000L).toInt()
                musicTimeCur.text = formatTimeMs(pos)
                musicTimeTotal.text = if (player.duration > 0) formatTimeMs(dur) else "--:--"
                btnMusicPlayPause.setImageResource(if (player.isPlaying) R.drawable.ic_pause else R.drawable.ic_media)
            }
            notifyMiniPlayerState()
            uiHandler.postDelayed(this, 800L)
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

        // Ultra-snappy first-frame buffer profile (250ms initial playback threshold!)
        val fastLoadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(12_000, 45_000, 250, 1_000)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        player = ExoPlayer.Builder(ctx)
            .setLoadControl(fastLoadControl)
            .build()
            .apply {
                trackSelectionParameters = trackSelectionParameters
                    .buildUpon()
                    .setPreferredAudioLanguages("hi", "hin", "en")
                    .build()
                addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_ENDED) handleTrackEnded()
                        notifyMiniPlayerState()
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (::btnMusicPlayPause.isInitialized) {
                            btnMusicPlayPause.setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_media)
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
                            statusText.text = "Playing (Direct Fallback): ${entry.title}"
                        } else if ((entry.sourceType == MediaSourceType.YOUTUBE || entry.sourceType == MediaSourceType.YT_MUSIC) && ytAutoRetryCount < 3) {
                            ytAutoRetryCount++
                            Log.w("VektorYT", "ExoPlayer error=${error.errorCodeName} src=${lastLoadedStream?.sourceLabel} retry=${ytAutoRetryCount}/3")
                            lastLoadedStream?.let { s ->
                                failedStreamUrls.add(s.videoUrl)
                                s.audioUrl?.let { failedStreamUrls.add(it) }
                            }
                            statusText.text = "Switching backup stream (${ytAutoRetryCount}/3)..."
                            activePlayJob?.cancel()
                            activePlayJob = lifecycleScope.launch {
                                playYouTubeOrMusicNative(entry, audioOnly = entry.sourceType == MediaSourceType.YT_MUSIC)
                            }
                        } else {
                            Log.e("VektorYT", "Final ExoPlayer failure: ${error.errorCodeName} msg=${error.message}")
                            statusText.text = "Stream unavailable (${error.errorCodeName}) — tap retry or next"
                        }
                    }
                })
            }

        try {
            mediaSession = MediaSession.Builder(ctx, player).build()
        } catch (_: Exception) {
        }

        mediaRoot = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        val tabBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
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
            setPadding(0, AppConfig.dp(ctx, 8, false), 0, AppConfig.dp(ctx, 4, false))
        }
        inputBox = EditText(ctx).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            imeOptions = EditorInfo.IME_ACTION_SEARCH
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
                    if (suppressSuggest || currentTab == MediaSourceType.KINO) return
                    val q = s?.toString().orEmpty().trim()
                    if (q.isEmpty()) {
                        suggestBox.isVisible = false
                        loadDefaultFeedForTab(isMusic = currentTab == MediaSourceType.YT_MUSIC)
                    } else {
                        scheduleSuggestions(q)
                    }
                }
            })
        }
        micBtn = ImageButton(ctx).apply {
            setImageResource(R.drawable.ic_mic)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setOnClickListener {
                (activity as? MainActivity)?.startVoiceInput { spoken ->
                    suppressSuggest = true
                    inputBox.setText(spoken)
                    suppressSuggest = false
                    suggestBox.isVisible = false
                    handleSearchOrLoad()
                }
            }
        }
        actionBtn = makeCompactBtn(ctx, "Search") {
            hideKeyboard(inputBox)
            suggestBox.isVisible = false
            handleSearchOrLoad()
        }

        searchBar.addView(inputBox, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = gap })
        searchBar.addView(micBtn, LinearLayout.LayoutParams(AppConfig.dp(ctx, 40), AppConfig.dp(ctx, 38)).apply { marginEnd = gap })
        searchBar.addView(actionBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        suggestBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }

        videoContainer = FrameLayout(ctx).apply {
            clipToOutline = true
            visibility = View.GONE
        }
        playerView = PlayerView(ctx).apply {
            this.player = this@MediaHubFragment.player
            useController = true
            controllerShowTimeoutMs = 3000
            setBackgroundColor(Color.BLACK)
        }

        val doubleTapDetector = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                val w = playerView.width.coerceAtLeast(1)
                val delta = if (e.x < w / 2f) -10_000L else 10_000L
                val target = (player.currentPosition + delta).coerceAtLeast(0L)
                player.seekTo(target)
                Toast.makeText(ctx, if (delta > 0) "+10s" else "-10s", Toast.LENGTH_SHORT).show()
                return true
            }
        })
        playerView.setOnTouchListener { _, ev ->
            doubleTapDetector.onTouchEvent(ev)
            false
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

        btnInPlayerFullscreen = ImageButton(ctx).apply {
            setImageResource(R.drawable.ic_fullscreen)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = AppConfig.roundedBg(ctx, 0x88000000.toInt(), 12)
            setColorFilter(Color.WHITE)
            setOnClickListener { toggleFullscreen() }
        }
        videoContainer.addView(playerView, FrameLayout.LayoutParams(-1, -1))
        videoContainer.addView(
            btnAudioTrack,
            FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
                val m = AppConfig.dp(ctx, 10, false)
                setMargins(m, m, m, m)
            }
        )
        btnCollapseVideo = ImageButton(ctx).apply {
            setImageResource(R.drawable.ic_close)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = AppConfig.roundedBg(ctx, 0x88000000.toInt(), 12)
            setColorFilter(Color.WHITE)
            setOnClickListener { collapsePlayerPanel(stopVideo = true) }
        }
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

        musicControlCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
        }
        musicArt = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageResource(R.drawable.ic_music_note)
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
        btnMusicPrev = makeMusicIcon(ctx, R.drawable.ic_prev) { swcPrev() }
        btnMusicPlayPause = makeMusicIcon(ctx, R.drawable.ic_media) { swcPlayPause() }
        btnMusicNext = makeMusicIcon(ctx, R.drawable.ic_next) { swcNext() }
        val mBtnSz = AppConfig.dp(ctx, 44)
        btnRow.addView(btnMusicPrev, LinearLayout.LayoutParams(mBtnSz, mBtnSz).apply { marginEnd = AppConfig.dp(ctx, 22) })
        btnRow.addView(btnMusicPlayPause, LinearLayout.LayoutParams(AppConfig.dp(ctx, 56), AppConfig.dp(ctx, 56)).apply { marginEnd = AppConfig.dp(ctx, 22) })
        btnRow.addView(btnMusicNext, LinearLayout.LayoutParams(mBtnSz, mBtnSz))

        val musicTopHeader = FrameLayout(ctx)
        val artSz = AppConfig.dp(ctx, 152)
        musicTopHeader.addView(musicArt, FrameLayout.LayoutParams(artSz, artSz, Gravity.CENTER_HORIZONTAL))
        btnCollapseMusic = ImageButton(ctx).apply {
            setImageResource(R.drawable.ic_close)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setOnClickListener { collapsePlayerPanel(stopVideo = false) }
        }
        musicTopHeader.addView(
            btnCollapseMusic,
            FrameLayout.LayoutParams(AppConfig.dp(ctx, 32, false), AppConfig.dp(ctx, 32, false), Gravity.TOP or Gravity.END)
        )
        musicControlCard.addView(musicTopHeader, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 8, false) })
        musicControlCard.addView(musicTitle, LinearLayout.LayoutParams(-1, -2))
        musicControlCard.addView(musicArtist, LinearLayout.LayoutParams(-1, -2))
        musicControlCard.addView(seekRow, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = AppConfig.dp(ctx, 6, false)
            bottomMargin = AppConfig.dp(ctx, 6, false)
        })
        musicControlCard.addView(btnRow)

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
            currentPlayingList = list
            currentPlayingIndex = index
            playEntry(list[index])
        }
        recycler = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            adapter = listAdapter
        }

        mediaRoot.addView(tabBar)
        mediaRoot.addView(searchBar)
        mediaRoot.addView(suggestBox, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 4, false) })
        mediaRoot.addView(videoContainer, LinearLayout.LayoutParams(-1, 0, 1.15f))
        mediaRoot.addView(musicControlCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 6, false) })
        mediaRoot.addView(statusText)
        mediaRoot.addView(continueWatchingBox, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 6, false) })
        mediaRoot.addView(recycler, LinearLayout.LayoutParams(-1, 0, 1.0f))

        applyAppearance()
        switchTab(MediaSourceType.KINO)
        uiHandler.post(seekTick)
        return mediaRoot
    }

    private fun scheduleSuggestions(query: String) {
        suggestJob?.cancel()
        if (query.length < 2) {
            suggestBox.isVisible = false
            suggestBox.removeAllViews()
            return
        }
        suggestJob = lifecycleScope.launch {
            delay(220L)
            val list = YtExtractor.fetchSearchSuggestions(query)
            if (!isAdded) return@launch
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
        if (entry.sourceType == MediaSourceType.YT_MUSIC || entry.sourceType == MediaSourceType.YOUTUBE) {
            if (currentPlayingIndex + 1 < currentPlayingList.size) {
                swcNext()
            } else if (!radioFetching) {
                radioFetching = true
                statusText.text = "Loading Radio Up Next..."
                lifecycleScope.launch {
                    try {
                        val related = YtExtractor.fetchRelatedSongs(
                            requireContext(),
                            entry.url,
                            isMusic = entry.sourceType == MediaSourceType.YT_MUSIC
                        )
                        if (related.isNotEmpty()) {
                            val merged = currentPlayingList + related
                            currentPlayingList = merged
                            tabCache[entry.sourceType] = merged
                            if (currentTab == entry.sourceType) listAdapter.submit(merged)
                            currentPlayingIndex++
                            playEntry(merged[currentPlayingIndex])
                        }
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
        (activity as? MainActivity)?.updateMiniPlayer(
            title = entry?.title.orEmpty(),
            isPlaying = player.isPlaying,
            hasMedia = entry != null
        )
    }

    private fun formatTimeMs(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        return String.format(Locale.US, "%d:%02d", totalSec / 60L, totalSec % 60L)
    }

    fun onGoogleLoginUpdated() {
        if (isAdded) YtExtractor.refreshAuth(requireContext())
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
            setImageResource(resId)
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
            minWidth = 0
            minimumWidth = 0
            setOnClickListener { onClick() }
        }
    }

    fun applyAppearance() {
        if (!isAdded || !::mediaRoot.isInitialized) return
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        val tf = AppConfig.getTypeface(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)

        val pad = AppConfig.dp(ctx, 10)
        val btnH = AppConfig.dp(ctx, 38)
        val btnPadH = AppConfig.dp(ctx, 12)
        val btnPadV = AppConfig.dp(ctx, 4)

        mediaRoot.background = AppConfig.surfaceBg(ctx, p, 24)
        mediaRoot.setPadding(pad, AppConfig.dp(ctx, 8), pad, AppConfig.dp(ctx, 8))

        listOf(btnMusic, btnYt, btnKino, actionBtn).forEach { b ->
            b.textSize = AppConfig.sp(ctx, 13.5f)
            b.typeface = tfBold
            b.minHeight = btnH
            b.minimumHeight = btnH
            b.setPadding(btnPadH, btnPadV, btnPadH, btnPadV)
        }
        micBtn.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 18)
        micBtn.setColorFilter(p.textPrimary)
        actionBtn.background = AppConfig.roundedBg(ctx, p.primary, 18)
        actionBtn.setTextColor(p.onPrimary)

        inputBox.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 20)
        inputBox.setPadding(AppConfig.dp(ctx, 14), AppConfig.dp(ctx, 8), AppConfig.dp(ctx, 14), AppConfig.dp(ctx, 8))
        inputBox.setTextColor(p.textPrimary)
        inputBox.setHintTextColor(p.textSecondary)
        inputBox.textSize = AppConfig.sp(ctx, 14f)
        inputBox.typeface = tf

        videoContainer.background = AppConfig.roundedBg(ctx, Color.BLACK, 18)

        musicControlCard.background = AppConfig.surfaceBg(ctx, p, 20)
        musicControlCard.setPadding(AppConfig.dp(ctx, 14), AppConfig.dp(ctx, 12), AppConfig.dp(ctx, 14), AppConfig.dp(ctx, 12))
        musicArt.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 20)
        val artSz = AppConfig.dp(ctx, 152)
        (musicArt.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.width = artSz
            lp.height = artSz
            musicArt.layoutParams = lp
        }
        if (::btnCollapseMusic.isInitialized) {
            btnCollapseMusic.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 16)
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
        musicTimeTotal.setTextColor(p.textSecondary)
        musicTimeTotal.textSize = AppConfig.sp(ctx, 11.5f)
        btnMusicPrev.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 22)
        btnMusicPrev.setColorFilter(p.textPrimary)
        btnMusicPlayPause.background = AppConfig.roundedBg(ctx, p.primary, 28)
        btnMusicPlayPause.setColorFilter(p.onPrimary)
        btnMusicNext.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 22)
        btnMusicNext.setColorFilter(p.textPrimary)

        statusText.setTextColor(p.textSecondary)
        statusText.textSize = AppConfig.sp(ctx, 12.5f)
        statusText.typeface = tf
        statusText.setPadding(AppConfig.dp(ctx, 4), AppConfig.dp(ctx, 6), AppConfig.dp(ctx, 4), AppConfig.dp(ctx, 6))
        if (::continueWatchingLabel.isInitialized) {
            continueWatchingLabel.setTextColor(p.textPrimary)
            continueWatchingLabel.textSize = AppConfig.sp(ctx, 13f)
            continueWatchingLabel.typeface = tfBold
        }

        updateTabColors()
        listAdapter.notifyDataSetChanged()
    }

    private fun updateTabColors() {
        val ctx = requireContext()
        val p = AppConfig.getPalette(ctx)
        fun style(btn: Button, active: Boolean) {
            btn.background = AppConfig.roundedBg(ctx, if (active) p.primary else p.surfaceContainer, 20)
            btn.setTextColor(if (active) p.onPrimary else p.textPrimary)
        }
        style(btnMusic, currentTab == MediaSourceType.YT_MUSIC)
        style(btnYt, currentTab == MediaSourceType.YOUTUBE)
        style(btnKino, currentTab == MediaSourceType.KINO)
    }

    fun reloadKinoFromConfig() {
        tabCache.remove(MediaSourceType.KINO)
        if (currentTab == MediaSourceType.KINO) switchTab(MediaSourceType.KINO)
    }

    private fun switchTab(tab: MediaSourceType) {
        currentTab = tab
        updateTabColors()
        suggestBox.isVisible = false
        val isKino = (tab == MediaSourceType.KINO)
        recycler.layoutManager = if (isKino) GridLayoutManager(requireContext(), 2) else LinearLayoutManager(requireContext())
        val cached = tabCache[tab].orEmpty()
        listAdapter.submit(cached)

        searchBar.isVisible = !isKino
        btnAudioTrack.isVisible = isKino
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
                    statusText.text = "Suggested Music (${cached.size})"
                }
            }
            MediaSourceType.YOUTUBE -> {
                inputBox.setText("")
                inputBox.hint = "Search YouTube Videos..."
                refreshHistoryShelf(isMusic = false)
                if (cached.isEmpty()) {
                    loadDefaultFeedForTab(isMusic = false)
                } else {
                    statusText.text = "Suggested Videos (${cached.size})"
                }
            }
            MediaSourceType.KINO -> {
                statusText.text = "Kino Turbo • Hindi Priority + Auto-Resume"
                if (cached.isEmpty()) {
                    loadKinoLibrary()
                } else {
                    refreshKinoContinueWatching(cached)
                }
            }
        }
        suppressSuggest = false
    }

    private fun refreshHistoryShelf(isMusic: Boolean) {
        if (!isAdded || !::continueWatchingBox.isInitialized) return
        val expectedTab = if (isMusic) MediaSourceType.YT_MUSIC else MediaSourceType.YOUTUBE
        if (currentTab != expectedTab) return
        val ctx = requireContext()
        val history = AppConfig.getMediaHistory(ctx, isMusic)
        if (history.isEmpty()) {
            continueWatchingBox.isVisible = false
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
                background = AppConfig.roundedBg(ctx, p.surfaceContainer, 14, if (p.isGlass) p.outline else 0)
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
        continueWatchingBox.isVisible = true
    }

    private fun loadDefaultFeedForTab(isMusic: Boolean) {
        val ctx = requireContext()
        val tab = if (isMusic) MediaSourceType.YT_MUSIC else MediaSourceType.YOUTUBE
        val history = AppConfig.getMediaHistory(ctx, isMusic)
        refreshHistoryShelf(isMusic)
        statusText.text = if (isMusic) "Loading Suggested Music..." else "Loading Suggested Videos..."

        lifecycleScope.launch {
            try {
                val suggestedRaw = if (history.isNotEmpty()) {
                    YtExtractor.fetchRelatedSongs(ctx, history.first().url, isMusic = isMusic)
                } else {
                    emptyList()
                }
                val suggested = if (suggestedRaw.isNotEmpty()) {
                    suggestedRaw
                } else {
                    val q = if (isMusic) "Arijit Singh Bollywood top hits" else "Trending India 4K videos"
                    YtExtractor.search(ctx, q, isMusic = isMusic).take(14)
                }
                if (!isAdded) return@launch
                if (suggested.isNotEmpty()) {
                    tabCache[tab] = suggested
                    if (currentTab == tab) {
                        listAdapter.submit(suggested)
                        statusText.text = if (isMusic) "Suggested Music (${suggested.size})" else "Suggested Videos (${suggested.size})"
                    }
                }
            } catch (_: Exception) {
                if (isAdded && currentTab == tab) {
                    statusText.text = if (isMusic) "Search Music above..." else "Search YouTube above..."
                }
            }
        }
    }

    private fun refreshKinoContinueWatching(movies: List<MediaEntry>) {
        if (!isAdded || !::continueWatchingBox.isInitialized) return
        val ctx = requireContext()
        val resumed = movies.mapNotNull { m ->
            val pos = AppConfig.getResumePosition(ctx, m.url)
            if (pos > 5000L) Triple(m, pos, AppConfig.getResumeDuration(ctx, m.url)) else null
        }.sortedByDescending { it.second }.take(8)

        if (currentTab != MediaSourceType.KINO || resumed.isEmpty()) {
            continueWatchingBox.isVisible = false
            return
        }

        val p = AppConfig.getPalette(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)
        continueWatchingLabel.text = "Continue Watching"
        continueWatchingRow.removeAllViews()
        val cardW = AppConfig.dp(ctx, 162, false)
        val thumbH = AppConfig.dp(ctx, 90, false)

        resumed.forEach { (entry, posMs, durMs) ->
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = AppConfig.roundedBg(ctx, p.surfaceContainer, 14, if (p.isGlass) p.outline else 0)
                setPadding(AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 6, false), AppConfig.dp(ctx, 6, false))
                setOnClickListener {
                    val idx = movies.indexOfFirst { it.url == entry.url }.coerceAtLeast(0)
                    currentPlayingList = movies
                    currentPlayingIndex = idx
                    playEntry(entry)
                }
            }
            val thumbWrap = FrameLayout(ctx).apply {
                clipToOutline = true
                background = AppConfig.roundedBg(ctx, 0xFF0F172A.toInt(), 10)
            }
            val iv = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageResource(R.drawable.ic_media)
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
        continueWatchingBox.isVisible = true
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
                listAdapter.submit(diskCached)
                refreshKinoContinueWatching(diskCached)
                statusText.text = "${diskCached.size} movies ready (Instant Cache)"
            }
            // Pre-warm streams immediately on isolated backgroundClient!
            kinoBgJob = lifecycleScope.launch {
                KinoParser.prewarmTopMovies(diskCached, "", limit = 12)
            }
        } else {
            statusText.text = "Loading Kino Library..."
        }

        // Step 2: Silent live refresh + throttled background title resolution + pre-warming
        lifecycleScope.launch {
            try {
                val items = KinoParser.loadFromLink(ctx, albumUrl)
                if (!isAdded) return@launch
                if (items.isNotEmpty()) {
                    tabCache[MediaSourceType.KINO] = items
                    if (currentTab == MediaSourceType.KINO) {
                        listAdapter.submit(items)
                        refreshKinoContinueWatching(items)
                        statusText.text = "${items.size} movies ready (Turbo DASH)"
                    }
                    kinoBgJob?.cancel()
                    kinoBgJob = launch {
                        // Priority 1: Pre-warm top 12 movies first so any tap starts in 0ms
                        launch { KinoParser.prewarmTopMovies(items, "", limit = 12) }
                        // Priority 2: Gently resolve unknown titles (throttled Semaphore(2) on backgroundClient)
                        items.forEachIndexed { idx, entry ->
                            if (entry.title.startsWith("Kino Movie #")) {
                                launch {
                                    val real = KinoParser.resolveRealTitle(ctx, entry)
                                    if (!real.isNullOrBlank() && isAdded) {
                                        entry.title = real
                                        if (currentTab == MediaSourceType.KINO) listAdapter.notifyItemChanged(idx)
                                    }
                                }
                            }
                        }
                    }
                } else if (diskCached.isEmpty()) {
                    statusText.text = "No movies found (check album URL in Settings)"
                }
            } catch (e: Exception) {
                if (diskCached.isEmpty()) {
                    statusText.text = "Kino error: ${e.localizedMessage ?: "Check internet"}"
                }
            }
        }
    }

    private fun handleSearchOrLoad() {
        val query = inputBox.text.toString().trim()
        if (query.isBlank()) return

        val activeTab = currentTab
        statusText.text = "Searching..."
        lifecycleScope.launch {
            try {
                val items = when (activeTab) {
                    MediaSourceType.YT_MUSIC -> YtExtractor.search(requireContext(), query, isMusic = true)
                    MediaSourceType.YOUTUBE -> YtExtractor.search(requireContext(), query, isMusic = false)
                    MediaSourceType.KINO -> KinoParser.loadFromLink(requireContext(), AppConfig.getKinoAlbumUrl(requireContext()))
                }
                tabCache[activeTab] = items
                if (currentTab == activeTab) {
                    listAdapter.submit(items)
                    statusText.text = if (items.isEmpty()) "No results found" else "Up Next (${items.size})"
                }
            } catch (e: Exception) {
                statusText.text = "Error: ${e.localizedMessage ?: "Check internet"}"
            }
        }
    }

    private fun loadSquareAlbumArt(thumbUrl: String) {
        if (thumbUrl.isBlank()) {
            musicArt.setImageResource(R.drawable.ic_music_note)
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val rawBmp = URL(thumbUrl).openStream().use { BitmapFactory.decodeStream(it) }
                    ?: URL(thumbUrl.replace("sddefault.jpg", "hqdefault.jpg")).openStream().use { BitmapFactory.decodeStream(it) }
                if (rawBmp != null) {
                    val side = minOf(rawBmp.width, (rawBmp.height * 0.75f).toInt().coerceAtLeast(1))
                    val x = ((rawBmp.width - side) / 2).coerceAtLeast(0)
                    val y = ((rawBmp.height - side) / 2).coerceAtLeast(0)
                    val square = Bitmap.createBitmap(rawBmp, x, y, side, side)
                    if (square != rawBmp) rawBmp.recycle()
                    withContext(Dispatchers.Main) {
                        if (isAdded) musicArt.setImageBitmap(square)
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun updatePlayerPanelVisibility(animate: Boolean) {
        if (!isAdded || !::mediaRoot.isInitialized) return
        if (animate && AppConfig.isSmoothAnimations(requireContext())) {
            TransitionManager.beginDelayedTransition(mediaRoot, AutoTransition().apply { duration = 260L })
        }
        val activeEntry = currentPlayingEntry
        val isMusicTab = (currentTab == MediaSourceType.YT_MUSIC)
        val showVideo = playerPanelExpanded && activeEntry != null && activeEntry.sourceType != MediaSourceType.YT_MUSIC && !isMusicTab
        val showMusic = playerPanelExpanded && activeEntry != null && activeEntry.sourceType == MediaSourceType.YT_MUSIC && isMusicTab
        videoContainer.isVisible = showVideo
        musicControlCard.isVisible = showMusic
    }

    private fun collapsePlayerPanel(stopVideo: Boolean) {
        if (isFullscreen) toggleFullscreen()
        playerPanelExpanded = false
        if (stopVideo && ::player.isInitialized && currentPlayingEntry?.sourceType != MediaSourceType.YT_MUSIC) {
            player.pause()
        }
        updatePlayerPanelVisibility(animate = true)
    }

    private fun buildDataSourceFactory(headers: Map<String, String>, userAgent: String): OkHttpDataSource.Factory {
        val cleanHeaders = headers.filterKeys { !it.equals("User-Agent", ignoreCase = true) }
        val factory = OkHttpDataSource.Factory(TurboNetwork.mediaClient).setUserAgent(userAgent)
        if (cleanHeaders.isNotEmpty()) factory.setDefaultRequestProperties(cleanHeaders)
        return factory
    }

    private fun playEntry(entry: MediaEntry) {
        activePlayJob?.cancel()
        saveCurrentResume()
        currentPlayingEntry = entry
        playerPanelExpanded = true
        failedStreamUrls.clear()
        lastLoadedStream = null
        ytAutoRetryCount = 0

        statusText.text = "Starting: ${entry.title}..."
        musicTitle.text = entry.title
        musicArtist.text = entry.subtitle
        if (entry.sourceType == MediaSourceType.YT_MUSIC) loadSquareAlbumArt(entry.thumbUrl)
        if (entry.sourceType == MediaSourceType.YOUTUBE || entry.sourceType == MediaSourceType.YT_MUSIC) {
            AppConfig.addMediaHistory(requireContext(), entry)
            refreshHistoryShelf(isMusic = entry.sourceType == MediaSourceType.YT_MUSIC)
        }
        updatePlayerPanelVisibility(animate = true)
        notifyMiniPlayerState()

        activePlayJob = lifecycleScope.launch {
            try {
                requestMediaAudioFocus()
                when (entry.sourceType) {
                    MediaSourceType.KINO -> playKinoFast(entry)
                    MediaSourceType.YT_MUSIC -> playYouTubeOrMusicNative(entry, audioOnly = true)
                    MediaSourceType.YOUTUBE -> playYouTubeOrMusicNative(entry, audioOnly = false)
                }
            } catch (e: Exception) {
                statusText.text = "Playback error: ${e.localizedMessage}"
            }
        }
    }

    private suspend fun playKinoFast(entry: MediaEntry) {
        val ctx = requireContext()
        val resolved = KinoParser.resolveFastStream(entry, "")

        playerPanelExpanded = true
        updatePlayerPanelVisibility(animate = true)
        btnAudioTrack.isVisible = true
        btnAudioTrack.text = "Audio"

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
                DashMediaSource.Factory(dsf).createMediaSource(MediaItem.fromUri(resolved.url))
            }
        } else {
            ProgressiveMediaSource.Factory(dsf).createMediaSource(MediaItem.fromUri(resolved.url))
        }

        currentPlayingUrl = entry.url
        player.setMediaSource(mediaSource)
        player.prepare()
        val resumeMs = AppConfig.getResumePosition(ctx, entry.url)
        if (resumeMs > 5000L) player.seekTo(resumeMs)
        player.play()
        val tag = if (resolved.isDash) "DASH Instant" else "Turbo Direct"
        statusText.text = "Playing ($tag): ${entry.title}"
        notifyMiniPlayerState()
    }

    private suspend fun playYouTubeOrMusicNative(entry: MediaEntry, audioOnly: Boolean) {
        val ctx = requireContext()
        val stream = YtExtractor.getPlayableStream(ctx, entry.url, audioOnly = audioOnly, skipUrls = failedStreamUrls)
        if (stream != null) {
            lastLoadedStream = stream
            playerPanelExpanded = true
            updatePlayerPanelVisibility(animate = true)
            btnAudioTrack.isVisible = false

            val dsf = buildDataSourceFactory(stream.headers, stream.userAgent)
            val mediaSource = when {
                stream.isHls -> HlsMediaSource.Factory(dsf).createMediaSource(MediaItem.fromUri(stream.videoUrl))
                !stream.audioUrl.isNullOrBlank() -> {
                    val vSrc = ProgressiveMediaSource.Factory(dsf).createMediaSource(MediaItem.fromUri(stream.videoUrl))
                    val aSrc = ProgressiveMediaSource.Factory(dsf).createMediaSource(MediaItem.fromUri(stream.audioUrl))
                    MergingMediaSource(vSrc, aSrc)
                }
                else -> ProgressiveMediaSource.Factory(dsf).createMediaSource(MediaItem.fromUri(stream.videoUrl))
            }

            currentPlayingUrl = entry.url
            player.setMediaSource(mediaSource)
            player.prepare()
            player.play()
            val srcTag = if (stream.sourceLabel.isNotBlank()) " (${stream.sourceLabel})" else ""
            statusText.text = "Playing$srcTag: ${entry.title}"
            notifyMiniPlayerState()
        } else {
            statusText.text = "Stream restricted — sign in via microG in Settings or try another result"
        }
    }

    fun swcPlayPause() {
        if (!::player.isInitialized) return
        if (player.isPlaying) {
            player.pause()
        } else {
            requestMediaAudioFocus()
            player.play()
        }
        notifyMiniPlayerState()
    }

    fun swcNext() {
        if (currentPlayingList.isEmpty()) return
        currentPlayingIndex = (currentPlayingIndex + 1) % currentPlayingList.size
        playEntry(currentPlayingList[currentPlayingIndex])
    }

    fun swcPrev() {
        if (currentPlayingList.isEmpty()) return
        currentPlayingIndex = if (currentPlayingIndex <= 0) currentPlayingList.lastIndex else currentPlayingIndex - 1
        playEntry(currentPlayingList[currentPlayingIndex])
    }

    private fun saveCurrentResume() {
        val url = currentPlayingUrl ?: return
        if (::player.isInitialized && player.currentPosition > 5000L) {
            AppConfig.saveResumePosition(requireContext(), url, player.currentPosition, player.duration.coerceAtLeast(0L))
            if (currentTab == MediaSourceType.KINO) {
                tabCache[MediaSourceType.KINO]?.let { refreshKinoContinueWatching(it) }
            }
        }
    }

    private fun toggleFullscreen() {
        val fsContainer = requireActivity().findViewById<FrameLayout>(R.id.fullscreenContainer)
        (videoContainer.parent as? ViewGroup)?.removeView(videoContainer)
        isFullscreen = !isFullscreen

        if (isFullscreen) {
            btnInPlayerFullscreen.setImageResource(R.drawable.ic_fullscreen_exit)
            fsContainer.removeAllViews()
            fsContainer.addView(videoContainer, FrameLayout.LayoutParams(-1, -1))
            fsContainer.isVisible = true
        } else {
            btnInPlayerFullscreen.setImageResource(R.drawable.ic_fullscreen)
            fsContainer.removeAllViews()
            fsContainer.isVisible = false
            mediaRoot.addView(videoContainer, 3, LinearLayout.LayoutParams(-1, 0, 1.15f))
        }
    }

    override fun onPause() {
        super.onPause()
        saveCurrentResume()
    }

    override fun onDestroy() {
        super.onDestroy()
        activePlayJob?.cancel()
        kinoBgJob?.cancel()
        suggestJob?.cancel()
        uiHandler.removeCallbacksAndMessages(null)
        audioFocusRequest?.let { req ->
            try { audioManager?.abandonAudioFocusRequest(req) } catch (_: Exception) {}
        }
        saveCurrentResume()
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

        fun submit(newItems: List<MediaEntry>) {
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        }

        override fun getItemViewType(position: Int): Int {
            return if (items[position].sourceType == MediaSourceType.KINO) 1 else 0
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            if (viewType == 1) {
                // Kino-App Style 16:9 Cinematic Poster Card (2-column Grid)
                val m = AppConfig.dp(ctx, 5, false)
                val card = FrameLayout(parent.context).apply {
                    clipToOutline = true
                    layoutParams = RecyclerView.LayoutParams(-1, AppConfig.dp(ctx, 134, false)).apply {
                        setMargins(m, m, m, m)
                    }
                }
                val thumb = ImageView(parent.context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }
                val scrim = View(parent.context).apply {
                    background = GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        intArrayOf(0x11000000, 0x33000000, 0xDD070B14.toInt())
                    )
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
                card.addView(textCol, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
                card.addView(progBar, FrameLayout.LayoutParams(-1, AppConfig.dp(ctx, 3, false), Gravity.BOTTOM or Gravity.START))
                return VH(card, thumb, title, sub, progBar, isKinoGrid = true)
            }

            // YouTube / Music Row with Thumbnail
            val row = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply {
                    bottomMargin = AppConfig.dp(ctx, 7, false)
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
            return VH(row, thumb, title, sub, null, isKinoGrid = false)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val p = AppConfig.getPalette(ctx)

            if (holder.isKinoGrid) {
                holder.itemView.background = AppConfig.roundedBg(ctx, 0xFF0F172A.toInt(), 14, if (p.isGlass) p.outline else 0x33FFFFFF)
                holder.thumb.setImageResource(R.drawable.ic_media)
                loadThumbIntoView(scope, thumbCache, holder.thumb, item.thumbUrl)

                holder.title.text = item.title
                holder.title.textSize = AppConfig.sp(ctx, 12.5f)
                holder.title.setTextColor(Color.WHITE)
                holder.title.typeface = AppConfig.getTypeface(ctx, extraBold = true)

                val resumeMs = AppConfig.getResumePosition(ctx, item.url)
                val durMs = AppConfig.getResumeDuration(ctx, item.url)
                if (resumeMs > 5000L) {
                    val sec = (resumeMs / 1000L).coerceAtLeast(0L)
                    val ts = String.format(Locale.US, "%d:%02d", sec / 60L, sec % 60L)
                    holder.sub.text = "▶ Resume $ts"
                    holder.sub.setTextColor(0xFF38BDF8.toInt())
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
                    holder.sub.text = "Hindi • DASH"
                    holder.sub.setTextColor(0xFFCBD5E1.toInt())
                    holder.progBar?.visibility = View.GONE
                }
                holder.sub.textSize = AppConfig.sp(ctx, 10.5f)
                holder.sub.typeface = AppConfig.getTypeface(ctx)
                holder.itemView.setOnClickListener { onItemClick(items.toList(), position) }
                return
            }

            val padH = AppConfig.dp(ctx, 10)
            val padV = AppConfig.dp(ctx, 8)
            holder.itemView.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 16, if (p.isGlass) p.outline else 0)
            holder.itemView.setPadding(padH, padV, padH, padV)

            val isMusic = item.sourceType == MediaSourceType.YT_MUSIC
            val thumbW = AppConfig.dp(ctx, if (isMusic) 56 else 100, false)
            val thumbH = AppConfig.dp(ctx, if (isMusic) 56 else 56, false)
            (holder.thumb.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                if (lp.width != thumbW || lp.height != thumbH) {
                    lp.width = thumbW
                    lp.height = thumbH
                    holder.thumb.layoutParams = lp
                }
            }
            holder.thumb.background = AppConfig.roundedBg(ctx, p.surface, 10)
            holder.thumb.setImageResource(if (isMusic) R.drawable.ic_music_note else R.drawable.ic_media)
            loadThumbIntoView(scope, thumbCache, holder.thumb, item.thumbUrl)

            holder.title.text = item.title
            holder.title.textSize = AppConfig.sp(ctx, 14f)
            holder.title.setTextColor(p.textPrimary)
            holder.title.typeface = AppConfig.getTypeface(ctx, extraBold = true)

            holder.sub.text = item.subtitle
            holder.sub.textSize = AppConfig.sp(ctx, 11.5f)
            holder.sub.setTextColor(p.textSecondary)
            holder.sub.typeface = AppConfig.getTypeface(ctx)

            holder.itemView.setOnClickListener { onItemClick(items.toList(), position) }
        }

        override fun getItemCount(): Int = items.size

        class VH(
            v: View,
            val thumb: ImageView,
            val title: TextView,
            val sub: TextView,
            val progBar: View?,
            val isKinoGrid: Boolean
        ) : RecyclerView.ViewHolder(v)
    }

    companion object {
        private fun loadThumbIntoView(
            scope: CoroutineScope,
            cache: LruCache<String, Bitmap>,
            iv: ImageView,
            url: String
        ) {
            iv.tag = url
            if (url.isBlank()) return
            cache.get(url)?.let { cached ->
                iv.setImageBitmap(cached)
                return
            }
            scope.launch(Dispatchers.IO) {
                try {
                    val rb = Request.Builder()
                        .url(url)
                        .header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA)
                    if (url.contains("googleusercontent.com")) {
                        rb.header("Origin", "https://photos.google.com")
                        rb.header("Referer", "https://photos.google.com/")
                    }
                    TurboNetwork.backgroundClient.newCall(rb.build()).execute().use { resp ->
                        if (!resp.isSuccessful) return@use
                        val bytes = resp.body?.bytes() ?: return@use
                        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@use
                        cache.put(url, bmp)
                        withContext(Dispatchers.Main) {
                            if (iv.tag == url) iv.setImageBitmap(bmp)
                        }
                    }
                } catch (_: Exception) {
                }
            }
        }
    }
}
