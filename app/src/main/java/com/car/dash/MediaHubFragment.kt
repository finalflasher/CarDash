package com.car.dash

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.launch

class MediaHubFragment : Fragment() {

    private var currentTab = MediaSourceType.KINO
    private lateinit var player: ExoPlayer
    private lateinit var playerView: PlayerView
    private lateinit var mediaRoot: LinearLayout
    private lateinit var inputBox: EditText
    private lateinit var actionBtn: Button
    private lateinit var micBtn: Button
    private lateinit var statusText: TextView
    private lateinit var listAdapter: SimpleMediaAdapter
    private lateinit var btnMusic: Button
    private lateinit var btnYt: Button
    private lateinit var btnKino: Button
    private lateinit var btnFull: Button

    private val tabCache = mutableMapOf<MediaSourceType, List<MediaEntry>>()
    private var currentPlayingList: List<MediaEntry> = emptyList()
    private var currentPlayingIndex: Int = -1
    private var currentPlayingUrl: String? = null
    private var isFullscreen = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()

        player = ExoPlayer.Builder(ctx).build().apply {
            trackSelectionParameters = trackSelectionParameters
                .buildUpon()
                .setPreferredAudioLanguages("hi", "hin", "en")
                .build()
        }

        mediaRoot = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }

        val tabBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        btnMusic = makeCompactBtn(ctx, "YT Music") { switchTab(MediaSourceType.YT_MUSIC) }
        btnYt = makeCompactBtn(ctx, "YouTube") { switchTab(MediaSourceType.YOUTUBE) }
        btnKino = makeCompactBtn(ctx, "Kino") { switchTab(MediaSourceType.KINO) }
        btnFull = makeCompactBtn(ctx, "⛶") { toggleFullscreen() }

        val gap = AppConfig.dp(ctx, 6, false)
        tabBar.addView(btnMusic, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = gap })
        tabBar.addView(btnYt, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = gap })
        tabBar.addView(btnKino, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = gap })
        tabBar.addView(btnFull, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val searchBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, AppConfig.dp(ctx, 8, false), 0, AppConfig.dp(ctx, 8, false))
        }
        inputBox = EditText(ctx).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    handleSearchOrLoad()
                    true
                } else false
            }
        }
        micBtn = makeCompactBtn(ctx, "🎤") {
            (activity as? MainActivity)?.startVoiceInput { spoken ->
                inputBox.setText(spoken)
                handleSearchOrLoad()
            }
        }
        actionBtn = makeCompactBtn(ctx, "Go") { handleSearchOrLoad() }

        searchBar.addView(inputBox, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = gap })
        searchBar.addView(micBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = gap })
        searchBar.addView(actionBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        playerView = PlayerView(ctx).apply {
            this.player = this@MediaHubFragment.player
            useController = true
            controllerShowTimeoutMs = 3000
            clipToOutline = true
        }

        statusText = TextView(ctx).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        listAdapter = SimpleMediaAdapter(ctx) { list, index ->
            currentPlayingList = list
            currentPlayingIndex = index
            playEntry(list[index])
        }
        val recycler = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            adapter = listAdapter
        }

        mediaRoot.addView(tabBar)
        mediaRoot.addView(searchBar)
        mediaRoot.addView(playerView, LinearLayout.LayoutParams(-1, 0, 1.1f))
        mediaRoot.addView(statusText)
        mediaRoot.addView(recycler, LinearLayout.LayoutParams(-1, 0, 1.0f))

        applyAppearance()
        switchTab(MediaSourceType.KINO)
        return mediaRoot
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

        mediaRoot.setBackgroundColor(p.surface)
        mediaRoot.setPadding(pad, AppConfig.dp(ctx, 8), pad, AppConfig.dp(ctx, 8))

        listOf(btnMusic, btnYt, btnKino, btnFull, micBtn, actionBtn).forEach { b ->
            b.textSize = AppConfig.sp(ctx, 13.5f)
            b.typeface = tfBold
            b.minHeight = btnH
            b.minimumHeight = btnH
            b.setPadding(btnPadH, btnPadV, btnPadH, btnPadV)
        }
        btnFull.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 18)
        btnFull.setTextColor(p.textPrimary)
        micBtn.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 18)
        micBtn.setTextColor(p.textPrimary)
        actionBtn.background = AppConfig.roundedBg(ctx, p.primary, 18)
        actionBtn.setTextColor(p.onPrimary)

        inputBox.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 20)
        inputBox.setPadding(AppConfig.dp(ctx, 14), AppConfig.dp(ctx, 8), AppConfig.dp(ctx, 14), AppConfig.dp(ctx, 8))
        inputBox.setTextColor(p.textPrimary)
        inputBox.setHintTextColor(p.textSecondary)
        inputBox.textSize = AppConfig.sp(ctx, 14f)
        inputBox.typeface = tf

        playerView.background = AppConfig.roundedBg(ctx, Color.BLACK, 18)

        statusText.setTextColor(p.textSecondary)
        statusText.textSize = AppConfig.sp(ctx, 12.5f)
        statusText.typeface = tf
        statusText.setPadding(AppConfig.dp(ctx, 4), AppConfig.dp(ctx, 6), AppConfig.dp(ctx, 4), AppConfig.dp(ctx, 6))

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
        if (currentTab == MediaSourceType.KINO) {
            switchTab(MediaSourceType.KINO)
        }
    }

    private fun switchTab(tab: MediaSourceType) {
        currentTab = tab
        updateTabColors()
        val cached = tabCache[tab].orEmpty()
        listAdapter.submit(cached)

        when (tab) {
            MediaSourceType.YT_MUSIC -> {
                inputBox.setText("")
                inputBox.hint = "Search YT Music (e.g. Arijit Singh)..."
                actionBtn.text = "Search"
                statusText.text = "YT Music • Background Audio Ready"
            }
            MediaSourceType.YOUTUBE -> {
                inputBox.setText("")
                inputBox.hint = "Search YouTube Videos..."
                actionBtn.text = "Search"
                statusText.text = "YouTube • Ad-Free Stream"
            }
            MediaSourceType.KINO -> {
                val savedLink = AppConfig.getKinoAlbumUrl(requireContext())
                inputBox.setText(savedLink)
                inputBox.hint = "Kino Google Photos Album URL..."
                actionBtn.text = "Load"
                statusText.text = "Kino Cinema • Hindi Priority + Auto-Resume"
                if (cached.isEmpty()) {
                    handleSearchOrLoad()
                }
            }
        }
    }

    private fun handleSearchOrLoad() {
        val query = inputBox.text.toString().trim()
        if (query.isBlank()) return

        val activeTab = currentTab
        statusText.text = "Loading..."
        lifecycleScope.launch {
            try {
                val items = when (activeTab) {
                    MediaSourceType.YT_MUSIC -> YtExtractor.search(query, isMusic = true)
                    MediaSourceType.YOUTUBE -> YtExtractor.search(query, isMusic = false)
                    MediaSourceType.KINO -> {
                        AppConfig.setKinoAlbumUrl(requireContext(), query)
                        KinoParser.loadFromLink(query)
                    }
                }
                tabCache[activeTab] = items
                if (currentTab == activeTab) {
                    listAdapter.submit(items)
                    statusText.text = if (items.isEmpty()) {
                        "No items found (check album link / internet)"
                    } else {
                        "${items.size} items ready"
                    }
                }
            } catch (e: Exception) {
                statusText.text = "Error: ${e.localizedMessage ?: "Check internet"}"
            }
        }
    }

    private fun playEntry(entry: MediaEntry) {
        saveCurrentResume()
        statusText.text = "Buffering: ${entry.title}"

        lifecycleScope.launch {
            try {
                val streamUrl = when (entry.sourceType) {
                    MediaSourceType.KINO -> entry.url
                    MediaSourceType.YT_MUSIC -> YtExtractor.getPlayableUrl(entry.url, audioOnly = true)
                    MediaSourceType.YOUTUBE -> YtExtractor.getPlayableUrl(entry.url, audioOnly = false)
                }
                if (streamUrl.isNullOrBlank()) {
                    statusText.text = "Stream unavailable — try another item"
                    Toast.makeText(requireContext(), "Stream unavailable", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                currentPlayingUrl = entry.url
                player.setMediaItem(MediaItem.fromUri(streamUrl))
                player.prepare()
                if (entry.sourceType == MediaSourceType.KINO) {
                    val resumeMs = AppConfig.getResumePosition(requireContext(), entry.url)
                    if (resumeMs > 5000L) player.seekTo(resumeMs)
                }
                player.play()
                statusText.text = "Playing: ${entry.title}"
            } catch (e: Exception) {
                statusText.text = "Playback error: ${e.localizedMessage}"
            }
        }
    }

    fun swcPlayPause() {
        if (!::player.isInitialized) return
        if (player.isPlaying) player.pause() else player.play()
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
            AppConfig.saveResumePosition(requireContext(), url, player.currentPosition)
        }
    }

    private fun toggleFullscreen() {
        val fsContainer = requireActivity().findViewById<FrameLayout>(R.id.fullscreenContainer)
        (playerView.parent as? ViewGroup)?.removeView(playerView)
        isFullscreen = !isFullscreen

        if (isFullscreen) {
            fsContainer.removeAllViews()
            fsContainer.addView(playerView, FrameLayout.LayoutParams(-1, -1))
            val exitBtn = Button(requireContext()).apply {
                text = "✕ Exit"
                textSize = AppConfig.sp(requireContext(), 15f)
                setTextColor(Color.WHITE)
                background = AppConfig.roundedBg(requireContext(), 0xCC181D26.toInt(), 20)
                setOnClickListener { toggleFullscreen() }
            }
            fsContainer.addView(
                exitBtn,
                FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
                    val m = AppConfig.dp(requireContext(), 14, false)
                    setMargins(m, m, m, m)
                }
            )
            fsContainer.isVisible = true
        } else {
            fsContainer.removeAllViews()
            fsContainer.isVisible = false
            mediaRoot.addView(playerView, 2, LinearLayout.LayoutParams(-1, 0, 1.1f))
        }
    }

    override fun onPause() {
        super.onPause()
        saveCurrentResume()
    }

    override fun onDestroy() {
        super.onDestroy()
        saveCurrentResume()
        if (::player.isInitialized) player.release()
    }

    private class SimpleMediaAdapter(
        private val ctx: Context,
        private val onItemClick: (List<MediaEntry>, Int) -> Unit
    ) : RecyclerView.Adapter<SimpleMediaAdapter.VH>() {

        private val items = mutableListOf<MediaEntry>()

        fun submit(newItems: List<MediaEntry>) {
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val box = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply {
                    bottomMargin = AppConfig.dp(ctx, 6, false)
                }
            }
            val title = TextView(parent.context).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val sub = TextView(parent.context).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            box.addView(title)
            box.addView(sub)
            return VH(box, title, sub)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val p = AppConfig.getPalette(ctx)
            val padH = AppConfig.dp(ctx, 14)
            val padV = AppConfig.dp(ctx, 9)
            holder.itemView.background = AppConfig.roundedBg(ctx, p.surfaceContainer, 16)
            holder.itemView.setPadding(padH, padV, padH, padV)

            holder.title.text = item.title
            holder.title.textSize = AppConfig.sp(ctx, 14.5f)
            holder.title.setTextColor(p.textPrimary)
            holder.title.typeface = AppConfig.getTypeface(ctx, extraBold = true)

            holder.sub.text = item.subtitle
            holder.sub.textSize = AppConfig.sp(ctx, 11.5f)
            holder.sub.setTextColor(p.textSecondary)
            holder.sub.typeface = AppConfig.getTypeface(ctx)

            holder.itemView.setOnClickListener { onItemClick(items.toList(), position) }
        }

        override fun getItemCount(): Int = items.size

        class VH(v: View, val title: TextView, val sub: TextView) : RecyclerView.ViewHolder(v)
    }
}
