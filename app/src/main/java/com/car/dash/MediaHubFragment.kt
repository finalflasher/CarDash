package com.car.dash

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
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

    private enum class Tab { YT_MUSIC, YOUTUBE, KINO }

    private var currentTab = Tab.YT_MUSIC
    private lateinit var player: ExoPlayer
    private lateinit var playerView: PlayerView
    private lateinit var mediaRoot: LinearLayout
    private lateinit var inputBox: EditText
    private lateinit var actionBtn: Button
    private lateinit var statusText: TextView
    private lateinit var listAdapter: SimpleMediaAdapter
    private lateinit var btnMusic: Button
    private lateinit var btnYt: Button
    private lateinit var btnKino: Button

    private var isFullscreen = false
    private var fsExitButton: Button? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()

        player = ExoPlayer.Builder(ctx).build().apply {
            // Prioritize Hindi audio tracks automatically (Kino Movies/Series)
            trackSelectionParameters = trackSelectionParameters
                .buildUpon()
                .setPreferredAudioLanguages("hi", "hin", "en")
                .build()
        }

        mediaRoot = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF141822.toInt())
            setPadding(14, 14, 14, 14)
        }

        // Top 3 Tabs + Fullscreen Button
        val tabBar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        btnMusic = makeTabButton(ctx, "YT Music") { switchTab(Tab.YT_MUSIC) }
        btnYt = makeTabButton(ctx, "YouTube") { switchTab(Tab.YOUTUBE) }
        btnKino = makeTabButton(ctx, "Kino") { switchTab(Tab.KINO) }
        val btnFull = Button(ctx).apply {
            text = "⛶"
            textSize = 22f
            setTextColor(Color.WHITE)
            setBackgroundColor(0xFF1C2230.toInt())
            setOnClickListener { toggleFullscreen() }
        }

        tabBar.addView(btnMusic, LinearLayout.LayoutParams(0, 74, 1f).apply { marginEnd = 8 })
        tabBar.addView(btnYt, LinearLayout.LayoutParams(0, 74, 1f).apply { marginEnd = 8 })
        tabBar.addView(btnKino, LinearLayout.LayoutParams(0, 74, 1f).apply { marginEnd = 8 })
        tabBar.addView(btnFull, LinearLayout.LayoutParams(86, 74))

        // Search / Kino Album Link Bar
        val searchBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 10, 0, 10)
        }
        inputBox = EditText(ctx).apply {
            hint = "Search YT Music..."
            textSize = 20f
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF94A3B8.toInt())
            setBackgroundColor(0xFF1C2230.toInt())
            setPadding(20, 12, 20, 12)
            isSingleLine = true
        }
        actionBtn = Button(ctx).apply {
            text = "Go"
            textSize = 20f
            setTextColor(Color.WHITE)
            setBackgroundColor(0xFF3B82F6.toInt())
            setOnClickListener { handleSearchOrLoad() }
        }
        searchBar.addView(inputBox, LinearLayout.LayoutParams(0, 68, 1f).apply { marginEnd = 8 })
        searchBar.addView(actionBtn, LinearLayout.LayoutParams(120, 68))

        // Video / Audio PlayerView (with tap-to-show onscreen controls)
        playerView = PlayerView(ctx).apply {
            this.player = this@MediaHubFragment.player
            useController = true
            controllerShowTimeoutMs = 3000
            setBackgroundColor(Color.BLACK)
        }

        statusText = TextView(ctx).apply {
            text = "Ready • Select a track or search"
            textSize = 18f
            setTextColor(0xFF94A3B8.toInt())
            setPadding(6, 8, 6, 8)
        }

        // Results / Library List
        listAdapter = SimpleMediaAdapter { entry -> playEntry(entry) }
        val recycler = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            adapter = listAdapter
        }

        mediaRoot.addView(tabBar)
        mediaRoot.addView(searchBar)
        mediaRoot.addView(playerView, LinearLayout.LayoutParams(-1, 0, 1.15f))
        mediaRoot.addView(statusText)
        mediaRoot.addView(recycler, LinearLayout.LayoutParams(-1, 0, 1f))

        switchTab(Tab.YT_MUSIC)
        return mediaRoot
    }

    private fun makeTabButton(ctx: Context, label: String, onClick: () -> Unit): Button {
        return Button(ctx).apply {
            text = label
            textSize = 19f
            setTextColor(Color.WHITE)
            setOnClickListener { onClick() }
        }
    }

    private fun switchTab(tab: Tab) {
        currentTab = tab
        val activeColor = 0xFF3B82F6.toInt()
        val idleColor = 0xFF1C2230.toInt()
        btnMusic.setBackgroundColor(if (tab == Tab.YT_MUSIC) activeColor else idleColor)
        btnYt.setBackgroundColor(if (tab == Tab.YOUTUBE) activeColor else idleColor)
        btnKino.setBackgroundColor(if (tab == Tab.KINO) activeColor else idleColor)

        val prefs = requireContext().getSharedPreferences("cardash", Context.MODE_PRIVATE)
        when (tab) {
            Tab.YT_MUSIC -> {
                inputBox.setText("")
                inputBox.hint = "Search YT Music (e.g. Arijit Singh)..."
                actionBtn.text = "Search"
                statusText.text = "YT Music Built-in Audio Player"
            }
            Tab.YOUTUBE -> {
                inputBox.setText("")
                inputBox.hint = "Search YouTube Videos..."
                actionBtn.text = "Search"
                statusText.text = "YouTube via NewPipeExtractor (Ad-Free)"
            }
            Tab.KINO -> {
                val savedLink = prefs.getString("kino_album_url", "") ?: ""
                inputBox.setText(savedLink)
                inputBox.hint = "Paste Google Photos Album / .mpd link..."
                actionBtn.text = "Load"
                statusText.text = "Kino Cinema • DASH + Hindi Audio Priority"
                if (savedLink.isBlank()) {
                    listAdapter.submit(KinoParser.defaultDemoItems())
                } else {
                    handleSearchOrLoad()
                }
            }
        }
    }

    private fun handleSearchOrLoad() {
        val query = inputBox.text.toString().trim()
        if (query.isBlank()) return

        statusText.text = "Loading..."
        lifecycleScope.launch {
            try {
                val items = when (currentTab) {
                    Tab.YT_MUSIC -> YtExtractor.search(query, isMusic = true)
                    Tab.YOUTUBE -> YtExtractor.search(query, isMusic = false)
                    Tab.KINO -> {
                        requireContext().getSharedPreferences("cardash", Context.MODE_PRIVATE)
                            .edit().putString("kino_album_url", query).apply()
                        KinoParser.loadFromLink(query)
                    }
                }
                listAdapter.submit(items)
                statusText.text = "${items.size} items loaded"
            } catch (e: Exception) {
                statusText.text = "Error: ${e.localizedMessage ?: "Check internet"}"
            }
        }
    }

    private fun playEntry(entry: MediaEntry) {
        statusText.text = "Buffering: ${entry.title}"
        lifecycleScope.launch {
            try {
                val streamUrl = if (currentTab == Tab.KINO) {
                    entry.url
                } else {
                    YtExtractor.getPlayableUrl(entry.url, audioOnly = entry.isAudioOnly)
                }
                if (streamUrl.isNullOrBlank()) {
                    Toast.makeText(requireContext(), "Stream unavailable", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                player.setMediaItem(MediaItem.fromUri(streamUrl))
                player.prepare()
                player.play()
                statusText.text = "Playing: ${entry.title}"
            } catch (e: Exception) {
                statusText.text = "Playback error: ${e.localizedMessage}"
            }
        }
    }

    private fun toggleFullscreen() {
        val fsContainer = requireActivity().findViewById<FrameLayout>(R.id.fullscreenContainer)
        (playerView.parent as? ViewGroup)?.removeView(playerView)
        isFullscreen = !isFullscreen

        if (isFullscreen) {
            fsContainer.removeAllViews()
            fsContainer.addView(playerView, FrameLayout.LayoutParams(-1, -1))
            fsExitButton = Button(requireContext()).apply {
                text = "✕ Exit Fullscreen"
                textSize = 20f
                setTextColor(Color.WHITE)
                setBackgroundColor(0xAA111622.toInt())
                setOnClickListener { toggleFullscreen() }
            }
            fsContainer.addView(
                fsExitButton,
                FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
                    setMargins(20, 20, 20, 20)
                }
            )
            fsContainer.isVisible = true
        } else {
            fsContainer.removeAllViews()
            fsContainer.isVisible = false
            mediaRoot.addView(playerView, 2, LinearLayout.LayoutParams(-1, 0, 1.15f))
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        player.release()
    }

    private class SimpleMediaAdapter(
        private val onItemClick: (MediaEntry) -> Unit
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
                setBackgroundColor(0xFF1C2230.toInt())
                setPadding(22, 16, 22, 16)
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply {
                    bottomMargin = 10
                }
            }
            val title = TextView(parent.context).apply {
                textSize = 21f
                setTextColor(Color.WHITE)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                maxLines = 1
            }
            val sub = TextView(parent.context).apply {
                textSize = 16f
                setTextColor(0xFF94A3B8.toInt())
                maxLines = 1
            }
            box.addView(title)
            box.addView(sub)
            return VH(box, title, sub)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.title.text = item.title
            holder.sub.text = item.subtitle
            holder.itemView.setOnClickListener { onItemClick(item) }
        }

        override fun getItemCount(): Int = items.size

        class VH(v: View, val title: TextView, val sub: TextView) : RecyclerView.ViewHolder(v)
    }
}
