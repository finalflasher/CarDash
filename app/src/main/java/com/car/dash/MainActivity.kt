package com.car.dash

import android.Manifest
import android.accounts.Account
import android.accounts.AccountManager
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognizerIntent
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private var leftWeight = 55f
    private var dockOpen = true
    private var dockAnimator: ValueAnimator? = null
    private var voiceCallback: ((String) -> Unit)? = null
    private var accountPickerCallback: ((Account?) -> Unit)? = null

    private lateinit var rootFrame: View
    private lateinit var splitRoot: LinearLayout
    private lateinit var panelA: View
    private lateinit var panelB: View
    private lateinit var divider: View
    private lateinit var leftDock: View
    private lateinit var dockContent: LinearLayout
    private lateinit var dockClock: TextClock
    private lateinit var edgePill: ImageButton

    private lateinit var miniPlayerPill: LinearLayout
    private lateinit var miniPlayerTitle: TextView
    private lateinit var btnMiniPrev: ImageButton
    private lateinit var btnMiniPlayPause: ImageButton
    private lateinit var btnMiniNext: ImageButton
    private var lastMiniTitle = ""
    private var lastMiniPlaying = false
    private var lastMiniHasMedia = false

    private val voiceLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val matches = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val text = matches?.firstOrNull()
            if (!text.isNullOrBlank()) voiceCallback?.invoke(text)
        }
        voiceCallback = null
    }

    private val accountPickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        val cb = accountPickerCallback
        accountPickerCallback = null
        if (res.resultCode == Activity.RESULT_OK && res.data != null) {
            val name = res.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
            val type = res.data?.getStringExtra(AccountManager.KEY_ACCOUNT_TYPE)
            if (!name.isNullOrBlank() && !type.isNullOrBlank()) {
                cb?.invoke(Account(name, type))
                return@registerForActivityResult
            }
        }
        cb?.invoke(null)
    }

    private val hideDockRunnable = Runnable {
        if (AppConfig.isDockAutoHide(this)) animateDock(false)
    }

    private val autoThemeTick = object : Runnable {
        override fun run() {
            if (AppConfig.getThemeMode(this@MainActivity) == ThemeMode.AUTO) applyGlobalAppearance()
            handler.postDelayed(this, 60_000L)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        enableImmersiveMode()
        requestLocationPermissions()

        rootFrame = findViewById(R.id.rootFrame)
        splitRoot = findViewById(R.id.splitRoot)
        panelA = findViewById(R.id.panelA)
        panelB = findViewById(R.id.panelB)
        divider = findViewById(R.id.splitDivider)
        leftDock = findViewById(R.id.leftDock)
        dockContent = findViewById(R.id.dockContent)
        dockClock = findViewById(R.id.dockClock)
        edgePill = findViewById(R.id.edgePill)

        miniPlayerPill = findViewById(R.id.miniPlayerPill)
        miniPlayerTitle = findViewById(R.id.miniPlayerTitle)
        btnMiniPrev = findViewById(R.id.btnMiniPrev)
        btnMiniPlayPause = findViewById(R.id.btnMiniPlayPause)
        btnMiniNext = findViewById(R.id.btnMiniNext)

        leftWeight = AppConfig.getSplitWeight(this)

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.panelA, OsmMapFragment(), "MAP")
                .replace(R.id.panelB, MediaHubFragment(), "MEDIA")
                .commitNow()
        }

        applySplitState()
        applyGlobalAppearance()

        edgePill.setOnClickListener { showDock() }

        fun openSplitView() {
            panelA.isVisible = true
            panelB.isVisible = true
            divider.isVisible = true
            applySplitState()
            refreshMiniPlayerVisibility()
            resetDockTimer()
        }

        findViewById<View>(R.id.btnSplit).setOnClickListener { openSplitView() }

        findViewById<View>(R.id.btnMapOnly).setOnClickListener {
            panelA.isVisible = true
            panelB.isVisible = false
            divider.isVisible = false
            (panelA.layoutParams as LinearLayout.LayoutParams).weight = 100f
            splitRoot.requestLayout()
            refreshMiniPlayerVisibility()
            resetDockTimer()
        }

        findViewById<View>(R.id.btnMediaOnly).setOnClickListener {
            panelA.isVisible = false
            panelB.isVisible = true
            divider.isVisible = false
            (panelB.layoutParams as LinearLayout.LayoutParams).weight = 100f
            splitRoot.requestLayout()
            refreshMiniPlayerVisibility()
            resetDockTimer()
        }

        findViewById<View>(R.id.btnSettings).setOnClickListener {
            showSettingsDialog()
            resetDockTimer()
        }

        findViewById<View>(R.id.btnHideDock).setOnClickListener {
            handler.removeCallbacks(hideDockRunnable)
            animateDock(false)
        }

        miniPlayerTitle.setOnClickListener { openSplitView() }
        btnMiniPrev.setOnClickListener { (supportFragmentManager.findFragmentByTag("MEDIA") as? MediaHubFragment)?.swcPrev() }
        btnMiniPlayPause.setOnClickListener { (supportFragmentManager.findFragmentByTag("MEDIA") as? MediaHubFragment)?.swcPlayPause() }
        btnMiniNext.setOnClickListener { (supportFragmentManager.findFragmentByTag("MEDIA") as? MediaHubFragment)?.swcNext() }

        divider.setOnTouchListener { _, ev ->
            if (ev.action == MotionEvent.ACTION_MOVE && splitRoot.width > 0) {
                val loc = IntArray(2)
                splitRoot.getLocationOnScreen(loc)
                val relX = (ev.rawX - loc[0]).coerceIn(0f, splitRoot.width.toFloat())
                leftWeight = ((relX / splitRoot.width.toFloat()) * 100f).coerceIn(25f, 75f)
                applySplitState()
            } else if (ev.action == MotionEvent.ACTION_UP) {
                AppConfig.setSplitWeight(this, leftWeight)
            }
            true
        }

        dockOpen = true
        edgePill.isVisible = false
        resetDockTimer()
        handler.postDelayed(autoThemeTick, 60_000L)
    }

    fun updateMiniPlayer(title: String, isPlaying: Boolean, hasMedia: Boolean) {
        lastMiniTitle = title
        lastMiniPlaying = isPlaying
        lastMiniHasMedia = hasMedia
        miniPlayerTitle.text = title.ifBlank { "Now Playing" }
        btnMiniPlayPause.setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_media)
        refreshMiniPlayerVisibility()
    }

    private fun refreshMiniPlayerVisibility() {
        val mapOnlyMode = panelA.isVisible && !panelB.isVisible
        miniPlayerPill.isVisible = mapOnlyMode && lastMiniHasMedia
    }

    fun launchMicroGAccountPicker(onPicked: (Account?) -> Unit) {
        accountPickerCallback = onPicked
        try {
            accountPickerLauncher.launch(GoogleAuthManager.buildMicroGAccountPickerIntent())
        } catch (_: Exception) {
            accountPickerCallback = null
            onPicked(null)
        }
    }

    fun requestNativeMicroGLogin(onDone: (Boolean) -> Unit = {}) {
        GoogleAuthManager.showNativeMicroGDialog(this) { loggedIn ->
            if (loggedIn) {
                (supportFragmentManager.findFragmentByTag("MEDIA") as? MediaHubFragment)?.onGoogleLoginUpdated()
            }
            onDone(loggedIn)
        }
    }

    private fun animateDock(open: Boolean) {
        dockOpen = open
        dockAnimator?.cancel()

        val targetWidth = if (open) AppConfig.dp(this, 76) else 0
        val targetMargin = if (open) AppConfig.dp(this, 8, false) else 0
        val lp = leftDock.layoutParams as LinearLayout.LayoutParams
        val startWidth = lp.width.coerceAtLeast(0)

        if (open) edgePill.isVisible = false

        if (!AppConfig.isSmoothAnimations(this)) {
            lp.width = targetWidth
            lp.marginEnd = targetMargin
            leftDock.layoutParams = lp
            edgePill.isVisible = !open
            return
        }

        dockAnimator = ValueAnimator.ofInt(startWidth, targetWidth).apply {
            duration = 250L
            interpolator = FastOutSlowInInterpolator()
            addUpdateListener { anim ->
                val w = anim.animatedValue as Int
                lp.width = w
                lp.marginEnd = if (w > 0) targetMargin else 0
                leftDock.layoutParams = lp
                if (w == 0 && !open) edgePill.isVisible = true
            }
            start()
        }
    }

    private fun applySplitState() {
        splitRoot.layoutDirection = View.LAYOUT_DIRECTION_LTR
        (panelA.layoutParams as LinearLayout.LayoutParams).weight = leftWeight
        (panelB.layoutParams as LinearLayout.LayoutParams).weight = 100f - leftWeight
        splitRoot.requestLayout()
        (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)?.refreshMap()
    }

    fun startVoiceInput(onResult: (String) -> Unit) {
        voiceCallback = onResult
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak destination or song...")
        }
        try {
            voiceLauncher.launch(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "Voice search not available on this device", Toast.LENGTH_SHORT).show()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val media = supportFragmentManager.findFragmentByTag("MEDIA") as? MediaHubFragment
            when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_MEDIA_PLAY,
                KeyEvent.KEYCODE_MEDIA_PAUSE -> { media?.swcPlayPause(); return true }
                KeyEvent.KEYCODE_MEDIA_NEXT -> { media?.swcNext(); return true }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { media?.swcPrev(); return true }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun applyGlobalAppearance() {
        val p = AppConfig.getPalette(this)
        rootFrame.setBackgroundColor(p.bgRoot)
        leftDock.background = AppConfig.surfaceBg(this, p, 22)
        edgePill.background = AppConfig.surfaceBg(this, p, 18)
        edgePill.setColorFilter(p.textPrimary)

        miniPlayerPill.background = AppConfig.surfaceBg(this, p, 24)
        miniPlayerTitle.setTextColor(p.textPrimary)
        btnMiniPrev.background = AppConfig.roundedBg(this, p.surfaceContainer, 17)
        btnMiniPrev.setColorFilter(p.textPrimary)
        btnMiniPlayPause.background = AppConfig.roundedBg(this, p.primary, 19)
        btnMiniPlayPause.setColorFilter(p.onPrimary)
        btnMiniNext.background = AppConfig.roundedBg(this, p.surfaceContainer, 17)
        btnMiniNext.setColorFilter(p.textPrimary)

        val divLp = divider.layoutParams as LinearLayout.LayoutParams
        divLp.width = AppConfig.dp(this, AppConfig.getDividerWidthDp(this), applyUiScale = false)
        divider.layoutParams = divLp

        if (dockOpen) {
            val dockLp = leftDock.layoutParams as LinearLayout.LayoutParams
            dockLp.width = AppConfig.dp(this, 76)
            leftDock.layoutParams = dockLp
        }

        dockClock.setTextColor(p.textPrimary)
        dockClock.textSize = AppConfig.sp(this, 16.5f)
        dockClock.typeface = AppConfig.getTypeface(this, extraBold = true)

        val btnSize = AppConfig.dp(this, 50)
        val btnH = AppConfig.dp(this, 44)
        for (i in 1 until dockContent.childCount) {
            val btn = dockContent.getChildAt(i) as? ImageButton ?: continue
            val isPrimary = btn.id == R.id.btnSplit
            btn.background = AppConfig.roundedBg(this, if (isPrimary) p.primary else p.surfaceContainer, 16)
            btn.setColorFilter(if (isPrimary) p.onPrimary else p.textPrimary)
            val blp = btn.layoutParams as LinearLayout.LayoutParams
            blp.width = btnSize
            blp.height = btnH
            btn.layoutParams = blp
        }

        (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)?.applyAppearance()
        (supportFragmentManager.findFragmentByTag("MEDIA") as? MediaHubFragment)?.applyAppearance()
    }

    private fun showSettingsDialog() {
        val ctx = this
        val p = AppConfig.getPalette(ctx)
        val dialog = Dialog(ctx)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = AppConfig.surfaceBg(ctx, p, 24)
            val pad = AppConfig.dp(ctx, 18, false)
            setPadding(pad, pad, pad, pad)
        }

        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, AppConfig.dp(ctx, 10, false))
        }
        val titleTv = TextView(ctx).apply {
            text = "Vektor Settings"
            textSize = AppConfig.sp(ctx, 18f)
            setTextColor(p.textPrimary)
            typeface = AppConfig.getTypeface(ctx, extraBold = true)
        }
        val btnClose = ImageButton(ctx).apply {
            setImageResource(R.drawable.ic_close)
            background = AppConfig.roundedBg(ctx, p.surfaceContainer, 18)
            setColorFilter(p.textPrimary)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setOnClickListener { dialog.dismiss() }
        }
        header.addView(titleTv, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(btnClose, LinearLayout.LayoutParams(AppConfig.dp(ctx, 38, false), AppConfig.dp(ctx, 38, false)))
        container.addView(header)

        val scroll = ScrollView(ctx)
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(box)
        container.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        fun addLabel(txt: String): TextView {
            val tv = TextView(ctx).apply {
                text = txt
                textSize = AppConfig.sp(ctx, 13.5f)
                setTextColor(p.textPrimary)
                typeface = AppConfig.getTypeface(ctx, extraBold = true)
                setPadding(0, 14, 0, 4)
            }
            box.addView(tv)
            return tv
        }

        // 1. Visual Style
        addLabel("Visual Style")
        val styleRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        VisualStyle.entries.forEach { st ->
            val b = Button(ctx).apply {
                text = st.label
                isAllCaps = false
                background = AppConfig.roundedBg(ctx, if (AppConfig.getVisualStyle(ctx) == st) p.primary else p.surfaceContainer, 16)
                setTextColor(if (AppConfig.getVisualStyle(ctx) == st) p.onPrimary else p.textPrimary)
                setOnClickListener {
                    AppConfig.setVisualStyle(ctx, st)
                    applyGlobalAppearance()
                    dialog.dismiss()
                    showSettingsDialog()
                }
            }
            styleRow.addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = 8 })
        }
        box.addView(styleRow)

        // 2. Day / Night Mode
        addLabel("Day / Night Mode")
        val themeRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        ThemeMode.entries.forEach { mode ->
            val b = Button(ctx).apply {
                text = mode.label
                isAllCaps = false
                background = AppConfig.roundedBg(ctx, if (AppConfig.getThemeMode(ctx) == mode) p.primary else p.surfaceContainer, 16)
                setTextColor(if (AppConfig.getThemeMode(ctx) == mode) p.onPrimary else p.textPrimary)
                setOnClickListener {
                    AppConfig.setThemeMode(ctx, mode)
                    applyGlobalAppearance()
                    dialog.dismiss()
                    showSettingsDialog()
                }
            }
            themeRow.addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = 6 })
        }
        box.addView(themeRow)

        // 3. Toggles
        box.addView(Switch(ctx).apply {
            text = "Auto-Hide Left Dock"
            setTextColor(p.textPrimary)
            isChecked = AppConfig.isDockAutoHide(ctx)
            setPadding(0, 14, 0, 6)
            setOnCheckedChangeListener { _, checked ->
                AppConfig.setDockAutoHide(ctx, checked)
                if (!checked) showDock() else resetDockTimer()
            }
        })
        box.addView(Switch(ctx).apply {
            text = "Smooth Animations"
            setTextColor(p.textPrimary)
            isChecked = AppConfig.isSmoothAnimations(ctx)
            setPadding(0, 6, 0, 6)
            setOnCheckedChangeListener { _, checked -> AppConfig.setSmoothAnimations(ctx, checked) }
        })
        box.addView(Switch(ctx).apply {
            text = "Turn-by-Turn Voice Guidance (TTS)"
            setTextColor(p.textPrimary)
            isChecked = AppConfig.isVoiceNavEnabled(ctx)
            setPadding(0, 6, 0, 6)
            setOnCheckedChangeListener { _, checked -> AppConfig.setVoiceNavEnabled(ctx, checked) }
        })
        box.addView(Switch(ctx).apply {
            text = "Show Map Zoom (+/-) Buttons"
            setTextColor(p.textPrimary)
            isChecked = AppConfig.isMapZoomButtonsEnabled(ctx)
            setPadding(0, 6, 0, 10)
            setOnCheckedChangeListener { _, checked ->
                AppConfig.setMapZoomButtonsEnabled(ctx, checked)
                applyGlobalAppearance()
            }
        })

        // 4. Live Sliders
        val uiLabel = addLabel("UI Scale: ${(AppConfig.getUiScale(ctx) * 100).toInt()}%")
        box.addView(SeekBar(ctx).apply {
            max = 65
            progress = ((AppConfig.getUiScale(ctx) - 0.75f) * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, prog: Int, f: Boolean) {
                    val v = 0.75f + (prog / 100f)
                    AppConfig.setUiScale(ctx, v)
                    uiLabel.text = "UI Scale: ${(v * 100).toInt()}%"
                    applyGlobalAppearance()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })

        val fontLabel = addLabel("Font Scale: ${(AppConfig.getFontScale(ctx) * 100).toInt()}%")
        box.addView(SeekBar(ctx).apply {
            max = 70
            progress = ((AppConfig.getFontScale(ctx) - 0.80f) * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, prog: Int, f: Boolean) {
                    val v = 0.80f + (prog / 100f)
                    AppConfig.setFontScale(ctx, v)
                    fontLabel.text = "Font Scale: ${(v * 100).toInt()}%"
                    applyGlobalAppearance()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })

        val weightNames = arrayOf("Regular", "Medium", "Bold")
        val weightLabel = addLabel("Font Thickness: ${weightNames[AppConfig.getFontWeightLevel(ctx)]}")
        box.addView(SeekBar(ctx).apply {
            max = 2
            progress = AppConfig.getFontWeightLevel(ctx)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, prog: Int, f: Boolean) {
                    AppConfig.setFontWeightLevel(ctx, prog)
                    weightLabel.text = "Font Thickness: ${weightNames[prog]}"
                    applyGlobalAppearance()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })

        val divLabel = addLabel("Divider Gap Width: ${AppConfig.getDividerWidthDp(ctx)}dp")
        box.addView(SeekBar(ctx).apply {
            max = 32
            progress = AppConfig.getDividerWidthDp(ctx) - 8
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, prog: Int, f: Boolean) {
                    val dpVal = 8 + prog
                    AppConfig.setDividerWidthDp(ctx, dpVal)
                    divLabel.text = "Divider Gap Width: ${dpVal}dp"
                    applyGlobalAppearance()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })

        // Speed Warning Slider: 0 = Auto (Live Road Limit), 1 = OFF, 2..11 = 40..130 km/h manual
        fun formatSpeedLimitSetting(v: Int): String = when {
            v < 0 -> "Auto (Live Road Limit)"
            v == 0 -> "OFF"
            else -> "$v km/h (Manual)"
        }
        val curLimit = AppConfig.getSpeedLimitKmh(ctx)
        val speedLimitLabel = addLabel("Speed Warning: ${formatSpeedLimitSetting(curLimit)}")
        box.addView(SeekBar(ctx).apply {
            max = 11
            progress = when {
                curLimit < 0 -> 0
                curLimit == 0 -> 1
                else -> ((curLimit - 40) / 10 + 2).coerceIn(2, 11)
            }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, prog: Int, f: Boolean) {
                    val modeVal = when (prog) {
                        0 -> -1
                        1 -> 0
                        else -> 40 + (prog - 2) * 10
                    }
                    AppConfig.setSpeedLimitKmh(ctx, modeVal)
                    speedLimitLabel.text = "Speed Warning: ${formatSpeedLimitSetting(modeVal)}"
                    applyGlobalAppearance()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })

        // 4b. 3D Low-Poly Vehicle Avatar Preset
        addLabel("Navigation Vehicle Avatar (3D Low-Poly)")
        val avatarButtons = mutableListOf<Pair<CarAvatarStyle, Button>>()
        val avatarRow1 = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val avatarRow2 = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        fun refreshAvatarButtons() {
            val cur = AppConfig.getCarAvatarStyle(ctx)
            avatarButtons.forEach { (st, btn) ->
                val sel = (st == cur)
                btn.background = AppConfig.roundedBg(ctx, if (sel) p.primary else p.surfaceContainer, 14)
                btn.setTextColor(if (sel) p.onPrimary else p.textPrimary)
            }
        }
        CarAvatarStyle.entries.forEachIndexed { idx, st ->
            val btn = Button(ctx).apply {
                text = st.label
                isAllCaps = false
                minWidth = 0
                minimumWidth = 0
                textSize = 12f
                setPadding(12, 10, 12, 10)
                setOnClickListener {
                    AppConfig.setCarAvatarStyle(ctx, st)
                    refreshAvatarButtons()
                    (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)?.reloadCarAvatar()
                    Toast.makeText(ctx, "Avatar: ${st.label}", Toast.LENGTH_SHORT).show()
                }
            }
            avatarButtons.add(st to btn)
            val targetRow = if (idx < 3) avatarRow1 else avatarRow2
            targetRow.addView(btn, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(3, 3, 3, 3) })
        }
        refreshAvatarButtons()
        box.addView(avatarRow1, LinearLayout.LayoutParams(-1, -2))
        box.addView(avatarRow2, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 8 })

        // 5. Map Engine Selector
        addLabel("Map Engine (Lightweight Native)")
        box.addView(Switch(ctx).apply {
            text = "Auto-Unload Previous Map Cache"
            setTextColor(p.textPrimary)
            isChecked = AppConfig.isAutoUnloadPreviousMap(ctx)
            setPadding(0, 4, 0, 8)
            setOnCheckedChangeListener { _, checked -> AppConfig.setAutoUnloadPreviousMap(ctx, checked) }
        })
        MapProvider.entries.forEach { mp ->
            val b = Button(ctx).apply {
                text = mp.label
                isAllCaps = false
                background = AppConfig.roundedBg(ctx, if (AppConfig.getMapProvider(ctx) == mp) p.primary else p.surfaceContainer, 14)
                setTextColor(if (AppConfig.getMapProvider(ctx) == mp) p.onPrimary else p.textPrimary)
                setOnClickListener {
                    AppConfig.setMapProvider(ctx, mp)
                    (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)?.applyMapProvider(mp, forceReload = true)
                    Toast.makeText(ctx, "Loaded: ${mp.label}", Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                    showSettingsDialog()
                }
            }
            box.addView(b, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 6 })
        }

        // 6. Auto Wi-Fi / Phone Hotspot GPS Capture
        box.addView(Switch(ctx).apply {
            text = "Auto Wi-Fi & Phone Hotspot GPS Capture"
            setTextColor(p.textPrimary)
            isChecked = AppConfig.isHotspotGpsEnabled(ctx)
            setPadding(0, 12, 0, 6)
            setOnCheckedChangeListener { _, checked ->
                AppConfig.setHotspotGpsEnabled(ctx, checked)
                (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)?.restartAutoLocationEngine()
            }
        })

        // 7. Native microG Login
        addLabel("microG Login (YouTube + Music)")
        val microG = GoogleAuthManager.detectMicroG(ctx)
        val loggedIn = AppConfig.isGoogleLoggedIn(ctx)
        val accName = AppConfig.getGoogleAccountName(ctx)
        val hasOAuth = AppConfig.getMicroGOAuthToken(ctx).isNotBlank()
        val loginStatus = TextView(ctx).apply {
            text = buildString {
                append(if (microG.installed) "microG: ${microG.label}\n" else "microG: Not installed\n")
                append(
                    when {
                        hasOAuth && accName.isNotBlank() -> "Signed In (OAuth2): $accName"
                        loggedIn && accName.isNotBlank() -> "Account Linked: $accName"
                        else -> "Not Signed In (Native microG OAuth2 — zero WebView)"
                    }
                )
            }
            setTextColor(p.textSecondary)
            setPadding(0, 2, 0, 8)
        }
        val authBtnRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val btnGoogleLogin = Button(ctx).apply {
            text = if (loggedIn) "Switch / Refresh microG" else "Sign in via microG"
            isAllCaps = false
            background = AppConfig.roundedBg(ctx, p.primary, 16)
            setTextColor(p.onPrimary)
            setOnClickListener {
                dialog.dismiss()
                requestNativeMicroGLogin()
            }
        }
        authBtnRow.addView(btnGoogleLogin, LinearLayout.LayoutParams(0, -2, 1f))
        if (loggedIn) {
            val btnSignOut = Button(ctx).apply {
                text = "Sign Out"
                isAllCaps = false
                background = AppConfig.roundedBg(ctx, p.surfaceContainer, 16)
                setTextColor(p.textPrimary)
                setOnClickListener {
                    GoogleAuthManager.signOutAll(ctx)
                    Toast.makeText(ctx, "Signed out from microG session", Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                    showSettingsDialog()
                }
            }
            authBtnRow.addView(btnSignOut, LinearLayout.LayoutParams(-2, -2).apply { marginStart = 8 })
        }
        box.addView(loginStatus)
        box.addView(authBtnRow)

        // 8. Kino Album URL
        addLabel("Kino Google Photos Album URL")
        val kinoInput = EditText(ctx).apply {
            setText(AppConfig.getKinoAlbumUrl(ctx))
            setTextColor(p.textPrimary)
            background = AppConfig.roundedBg(ctx, p.surfaceContainer, 14)
            setPadding(16, 10, 16, 10)
            isSingleLine = true
        }
        box.addView(kinoInput)

        // 9. OTA Updates
        addLabel("App Updates (v${AppConfig.APP_VERSION})")
        val updateStatus = TextView(ctx).apply {
            text = "Repo: ${AppConfig.GITHUB_REPO}"
            setTextColor(p.textSecondary)
        }
        val updateProgress = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }
        val btnCheckUpdate = Button(ctx).apply {
            text = "Check & Install Update"
            isAllCaps = false
            background = AppConfig.roundedBg(ctx, p.surfaceContainer, 16)
            setTextColor(p.textPrimary)
            setOnClickListener {
                updateStatus.text = "Checking GitHub Releases..."
                lifecycleScope.launch {
                    try {
                        val rel = OtaUpdater.checkLatest()
                        if (rel == null) {
                            updateStatus.text = "No release found yet."
                            return@launch
                        }
                        if (!OtaUpdater.isNewer(rel.version)) {
                            updateStatus.text = "Up to date (v${AppConfig.APP_VERSION})"
                            return@launch
                        }
                        updateStatus.text = "Downloading v${rel.version}..."
                        updateProgress.visibility = View.VISIBLE
                        val apk = OtaUpdater.downloadApk(ctx, rel.apkUrl) { pct ->
                            runOnUiThread { updateProgress.progress = pct }
                        }
                        updateStatus.text = "Downloaded v${rel.version}. Opening installer..."
                        OtaUpdater.installApk(ctx, apk)
                    } catch (e: Exception) {
                        updateStatus.text = "Update error: ${e.localizedMessage}"
                    }
                }
            }
        }
        box.addView(updateStatus)
        box.addView(updateProgress)
        box.addView(btnCheckUpdate)

        dialog.setOnDismissListener {
            AppConfig.setKinoAlbumUrl(ctx, kinoInput.text.toString())
            (supportFragmentManager.findFragmentByTag("MEDIA") as? MediaHubFragment)?.reloadKinoFromConfig()
        }

        dialog.setContentView(container)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.20f)
            setGravity(Gravity.END or Gravity.CENTER_VERTICAL)
            setLayout((resources.displayMetrics.widthPixels * 0.48).toInt(), (resources.displayMetrics.heightPixels * 0.90).toInt())
        }
        dialog.show()
    }

    private fun showDock() {
        animateDock(true)
        resetDockTimer()
    }

    private fun resetDockTimer() {
        handler.removeCallbacks(hideDockRunnable)
        if (AppConfig.isDockAutoHide(this)) handler.postDelayed(hideDockRunnable, 5000)
    }

    private fun requestLocationPermissions() {
        val needed = arrayOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ).filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isNotEmpty()) ActivityCompat.requestPermissions(this, needed.toTypedArray(), 1001)
    }

    @Suppress("DEPRECATION")
    private fun enableImmersiveMode() {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        )
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enableImmersiveMode()
    }

    override fun onDestroy() {
        super.onDestroy()
        dockAnimator?.cancel()
        handler.removeCallbacksAndMessages(null)
    }
}
