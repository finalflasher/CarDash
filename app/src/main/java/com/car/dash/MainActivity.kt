package com.car.dash

import android.Manifest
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
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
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
    private var swapped = false
    private var dimmerOn = false
    private var dockOpen = true
    private var dockAnimator: ValueAnimator? = null
    private var voiceCallback: ((String) -> Unit)? = null

    private lateinit var rootFrame: View
    private lateinit var splitRoot: LinearLayout
    private lateinit var panelA: View
    private lateinit var panelB: View
    private lateinit var divider: View
    private lateinit var leftDock: View
    private lateinit var dockContent: LinearLayout
    private lateinit var dockClock: TextClock
    private lateinit var edgePill: ImageButton
    private lateinit var nightDimmerOverlay: View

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

    private val hideDockRunnable = Runnable {
        if (AppConfig.isDockAutoHide(this)) {
            animateDock(false)
        }
    }

    private val autoThemeTick = object : Runnable {
        override fun run() {
            if (AppConfig.getThemeMode(this@MainActivity) == ThemeMode.AUTO) {
                applyGlobalAppearance()
            }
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
        nightDimmerOverlay = findViewById(R.id.nightDimmerOverlay)

        leftWeight = AppConfig.getSplitWeight(this)
        swapped = AppConfig.isSwapped(this)

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.panelA, OsmMapFragment(), "MAP")
                .replace(R.id.panelB, MediaHubFragment(), "MEDIA")
                .commitNow()
        }

        applySplitState()
        applyGlobalAppearance()

        // Easy tap button to re-open dock (never fights system back gesture!)
        edgePill.setOnClickListener { showDock() }

        findViewById<View>(R.id.btnSplit).setOnClickListener {
            panelA.isVisible = true
            panelB.isVisible = true
            divider.isVisible = true
            applySplitState()
            resetDockTimer()
        }

        findViewById<View>(R.id.btnMapOnly).setOnClickListener {
            panelA.isVisible = true
            panelB.isVisible = false
            divider.isVisible = false
            (panelA.layoutParams as LinearLayout.LayoutParams).weight = 100f
            splitRoot.requestLayout()
            resetDockTimer()
        }

        findViewById<View>(R.id.btnMediaOnly).setOnClickListener {
            panelA.isVisible = false
            panelB.isVisible = true
            divider.isVisible = false
            (panelB.layoutParams as LinearLayout.LayoutParams).weight = 100f
            splitRoot.requestLayout()
            resetDockTimer()
        }

        findViewById<View>(R.id.btnSwap).setOnClickListener {
            swapPanels()
            resetDockTimer()
        }

        findViewById<View>(R.id.btnDimmer).setOnClickListener {
            dimmerOn = !dimmerOn
            nightDimmerOverlay.isVisible = dimmerOn
            Toast.makeText(this, if (dimmerOn) "Night Dimmer ON" else "Night Dimmer OFF", Toast.LENGTH_SHORT).show()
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

        val dividerGesture = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                swapPanels()
                return true
            }
        })

        divider.setOnTouchListener { _, ev ->
            dividerGesture.onTouchEvent(ev)
            if (ev.action == MotionEvent.ACTION_MOVE && splitRoot.width > 0) {
                val loc = IntArray(2)
                splitRoot.getLocationOnScreen(loc)
                val relX = (ev.rawX - loc[0]).coerceIn(0f, splitRoot.width.toFloat())
                val rawPct = ((relX / splitRoot.width.toFloat()) * 100f).coerceIn(25f, 75f)
                leftWeight = if (swapped) 100f - rawPct else rawPct
                applySplitState()
            } else if (ev.action == MotionEvent.ACTION_UP) {
                AppConfig.setSplitWeight(this, leftWeight)
            }
            true
        }

        // Dock stays open by default unless Auto-Hide is enabled
        dockOpen = true
        edgePill.isVisible = false
        resetDockTimer()
        handler.postDelayed(autoThemeTick, 60_000L)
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
                if (w == 0 && !open) {
                    edgePill.isVisible = true
                }
            }
            start()
        }
    }

    private fun applySplitState() {
        splitRoot.layoutDirection = if (swapped) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        (panelA.layoutParams as LinearLayout.LayoutParams).weight = leftWeight
        (panelB.layoutParams as LinearLayout.LayoutParams).weight = 100f - leftWeight
        splitRoot.requestLayout()
        (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)?.refreshMap()
    }

    private fun swapPanels() {
        swapped = !swapped
        AppConfig.setSwapped(this, swapped)
        panelA.isVisible = true
        panelB.isVisible = true
        divider.isVisible = true
        applySplitState()
        Toast.makeText(this, "Panels Swapped", Toast.LENGTH_SHORT).show()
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
                KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    media?.swcPlayPause()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_NEXT -> {
                    media?.swcNext()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                    media?.swcPrev()
                    return true
                }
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

    @SuppressLint("SetJavaScriptEnabled")
    private fun showGoogleLoginDialog(onLoggedIn: () -> Unit) {
        val d = Dialog(this)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xFF181D26.toInt())
            setPadding(24, 16, 24, 16)
        }
        val title = TextView(this).apply {
            text = "Google Login (YouTube / YT Music)"
            setTextColor(Color.WHITE)
            textSize = 16f
        }
        val btnDone = Button(this).apply {
            text = "Save & Close"
            isAllCaps = false
            setOnClickListener {
                val cookies = CookieManager.getInstance().getCookie("https://www.youtube.com").orEmpty()
                AppConfig.setGoogleCookies(this@MainActivity, cookies)
                Toast.makeText(this@MainActivity, if (cookies.isNotBlank()) "Google account saved!" else "No cookies captured", Toast.LENGTH_SHORT).show()
                onLoggedIn()
                d.dismiss()
            }
        }
        topBar.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        topBar.addView(btnDone)

        val webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = WebViewClient()
            loadUrl("https://accounts.google.com/ServiceLogin?service=youtube&continue=https://music.youtube.com/")
        }
        root.addView(topBar)
        root.addView(webView, LinearLayout.LayoutParams(-1, -1))
        d.setContentView(root)
        d.window?.setLayout((resources.displayMetrics.widthPixels * 0.85).toInt(), (resources.displayMetrics.heightPixels * 0.88).toInt())
        d.show()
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

        // Top Header with Clear Close (X) Button
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, AppConfig.dp(ctx, 10, false))
        }
        val titleTv = TextView(ctx).apply {
            text = "CarDash Settings"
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

        // 1. Visual Style (Material You vs Liquid Glass)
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

        // 2. Theme Mode (Auto / Dark / Light)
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

        // 3. Switches: Auto-Hide Dock & Smooth Animations
        val swAutoHide = Switch(ctx).apply {
            text = "Auto-Hide Left Dock"
            setTextColor(p.textPrimary)
            isChecked = AppConfig.isDockAutoHide(ctx)
            setPadding(0, 14, 0, 6)
            setOnCheckedChangeListener { _, checked ->
                AppConfig.setDockAutoHide(ctx, checked)
                if (!checked) showDock() else resetDockTimer()
            }
        }
        val swAnim = Switch(ctx).apply {
            text = "Smooth Animations"
            setTextColor(p.textPrimary)
            isChecked = AppConfig.isSmoothAnimations(ctx)
            setPadding(0, 6, 0, 10)
            setOnCheckedChangeListener { _, checked -> AppConfig.setSmoothAnimations(ctx, checked) }
        }
        box.addView(swAutoHide)
        box.addView(swAnim)

        // 4. Live Sliders (UI Scale, Font Scale, Font Thickness, Divider Gap)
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

        // 5. Map Engine Switcher (Offloads old map cleanly)
        addLabel("Map Engine (Offloads Previous Map)")
        val mapRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        MapProvider.entries.forEach { mp ->
            val b = Button(ctx).apply {
                text = mp.label
                isAllCaps = false
                textSize = 11.5f
                background = AppConfig.roundedBg(ctx, if (AppConfig.getMapProvider(ctx) == mp) p.primary else p.surfaceContainer, 14)
                setTextColor(if (AppConfig.getMapProvider(ctx) == mp) p.onPrimary else p.textPrimary)
                setOnClickListener {
                    AppConfig.setMapProvider(ctx, mp)
                    (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)?.applyMapProvider(mp)
                    Toast.makeText(ctx, "Switched Map: ${mp.label}", Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                    showSettingsDialog()
                }
            }
            mapRow.addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = 4 })
        }
        box.addView(mapRow)

        // 6. Phone Hotspot GPS Bridge
        val swGps = Switch(ctx).apply {
            text = "Phone Hotspot GPS Bridge (NMEA)"
            setTextColor(p.textPrimary)
            isChecked = AppConfig.isHotspotGpsEnabled(ctx)
            setPadding(0, 14, 0, 4)
            setOnCheckedChangeListener { _, checked ->
                AppConfig.setHotspotGpsEnabled(ctx, checked)
                (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)?.restartHotspotGpsIfEnabled()
            }
        }
        val gpsInput = EditText(ctx).apply {
            setText(AppConfig.getHotspotGpsEndpoint(ctx))
            hint = "Phone IP:Port (e.g. 192.168.43.1:11123)"
            setTextColor(p.textPrimary)
            setHintTextColor(p.textSecondary)
            background = AppConfig.roundedBg(ctx, p.surfaceContainer, 14)
            setPadding(16, 10, 16, 10)
            isSingleLine = true
        }
        box.addView(swGps)
        box.addView(gpsInput)

        // 7. Google Account Login (YouTube / YT Music)
        addLabel("YouTube / YT Music Account")
        val loginStatus = TextView(ctx).apply {
            text = if (AppConfig.getGoogleCookies(ctx).isNotBlank()) "Status: Logged In" else "Status: Not Logged In"
            setTextColor(p.textSecondary)
        }
        val btnGoogleLogin = Button(ctx).apply {
            text = "Sign in with Google"
            isAllCaps = false
            background = AppConfig.roundedBg(ctx, p.primary, 16)
            setTextColor(p.onPrimary)
            setOnClickListener {
                showGoogleLoginDialog {
                    loginStatus.text = if (AppConfig.getGoogleCookies(ctx).isNotBlank()) "Status: Logged In" else "Status: Not Logged In"
                }
            }
        }
        box.addView(loginStatus)
        box.addView(btnGoogleLogin)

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
            AppConfig.setHotspotGpsEndpoint(ctx, gpsInput.text.toString())
            AppConfig.setKinoAlbumUrl(ctx, kinoInput.text.toString())
            (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)?.restartHotspotGpsIfEnabled()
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
        if (AppConfig.isDockAutoHide(this)) {
            handler.postDelayed(hideDockRunnable, 5000)
        }
    }

    private fun requestLocationPermissions() {
        val needed = arrayOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ).filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toTypedArray(), 1001)
        }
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
