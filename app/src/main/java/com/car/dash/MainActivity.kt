package com.car.dash

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognizerIntent
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private var leftWeight = 55f
    private var swapped = false
    private var dimmerOn = false
    private var voiceCallback: ((String) -> Unit)? = null

    private lateinit var rootFrame: View
    private lateinit var splitRoot: LinearLayout
    private lateinit var panelA: View
    private lateinit var panelB: View
    private lateinit var divider: View
    private lateinit var leftDock: View
    private lateinit var dockClock: TextClock
    private lateinit var edgePill: View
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
        leftDock.isVisible = false
        edgePill.isVisible = true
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

        // Edge pill: tap or swipe right to open dock
        var pillDownX = 0f
        edgePill.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> pillDownX = ev.rawX
                MotionEvent.ACTION_MOVE -> if (ev.rawX - pillDownX > 30f) showDock()
                MotionEvent.ACTION_UP -> showDock()
            }
            true
        }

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
            hideDockRunnable.run()
        }

        // Divider: drag to resize, double-tap to swap (ZERO detach -> MapView never blanks!)
        val dividerGesture = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                swapPanels()
                return true
            }
        })

        divider.setOnTouchListener { _, ev ->
            dividerGesture.onTouchEvent(ev)
            if (ev.action == MotionEvent.ACTION_MOVE && splitRoot.width > 0) {
                val rawPct = ((ev.rawX / splitRoot.width.toFloat()) * 100f).coerceIn(25f, 75f)
                leftWeight = if (swapped) 100f - rawPct else rawPct
                applySplitState()
            } else if (ev.action == MotionEvent.ACTION_UP) {
                AppConfig.setSplitWeight(this, leftWeight)
            }
            true
        }

        showDock()
        handler.postDelayed(autoThemeTick, 60_000L)
    }

    private fun applySplitState() {
        // Flipping layoutDirection swaps panelA & panelB visually WITHOUT removing/detaching MapView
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

    // Steering Wheel Controls (SWC) hardware media keys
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
        leftDock.setBackgroundColor(if (p.isDark) 0xF2141822.toInt() else 0xF2F8FAFC.toInt())
        dockClock.setTextColor(p.textPrimary)
        dockClock.textSize = AppConfig.sp(this, 19f)
        dockClock.typeface = AppConfig.getTypeface(this, extraBold = true)

        (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)?.applyAppearance()
        (supportFragmentManager.findFragmentByTag("MEDIA") as? MediaHubFragment)?.applyAppearance()
    }

    private fun showSettingsDialog() {
        val ctx = this
        val scroll = ScrollView(ctx)
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val pad = AppConfig.dp(ctx, 18, false)
            setPadding(pad, pad, pad, pad)
        }
        scroll.addView(box)

        fun addLabel(txt: String): TextView {
            val tv = TextView(ctx).apply {
                text = txt
                textSize = 15f
                setTextColor(Color.WHITE)
                setPadding(0, 14, 0, 4)
            }
            box.addView(tv)
            return tv
        }

        // 1. UI Scale Slider (75% - 140%)
        val uiLabel = addLabel("UI Scale: ${(AppConfig.getUiScale(ctx) * 100).toInt()}%")
        val uiSeek = SeekBar(ctx).apply {
            max = 65
            progress = ((AppConfig.getUiScale(ctx) - 0.75f) * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) {
                    val v = 0.75f + (p / 100f)
                    AppConfig.setUiScale(ctx, v)
                    uiLabel.text = "UI Scale: ${(v * 100).toInt()}%"
                    applyGlobalAppearance()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        box.addView(uiSeek)

        // 2. Font Scale Slider (80% - 150%)
        val fontLabel = addLabel("Font Scale: ${(AppConfig.getFontScale(ctx) * 100).toInt()}%")
        val fontSeek = SeekBar(ctx).apply {
            max = 70
            progress = ((AppConfig.getFontScale(ctx) - 0.80f) * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) {
                    val v = 0.80f + (p / 100f)
                    AppConfig.setFontScale(ctx, v)
                    fontLabel.text = "Font Scale: ${(v * 100).toInt()}%"
                    applyGlobalAppearance()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        box.addView(fontSeek)

        // 3. Font Thickness Slider (Regular / Medium / Bold)
        val weightNames = arrayOf("Regular", "Medium", "Bold")
        val weightLabel = addLabel("Font Thickness: ${weightNames[AppConfig.getFontWeightLevel(ctx)]}")
        val weightSeek = SeekBar(ctx).apply {
            max = 2
            progress = AppConfig.getFontWeightLevel(ctx)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) {
                    AppConfig.setFontWeightLevel(ctx, p)
                    weightLabel.text = "Font Thickness: ${weightNames[p]}"
                    applyGlobalAppearance()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        box.addView(weightSeek)

        // 4. Theme Mode (Auto / Dark / Light)
        addLabel("App & Map Theme")
        val themeRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        ThemeMode.entries.forEach { mode ->
            val b = Button(ctx).apply {
                text = mode.label
                isAllCaps = false
                setOnClickListener {
                    AppConfig.setThemeMode(ctx, mode)
                    applyGlobalAppearance()
                    Toast.makeText(ctx, "Theme: ${mode.label}", Toast.LENGTH_SHORT).show()
                }
            }
            themeRow.addView(b, LinearLayout.LayoutParams(0, -2, 1f))
        }
        box.addView(themeRow)

        // 5. Kino Album Link
        addLabel("Kino Google Photos Album URL")
        val kinoInput = EditText(ctx).apply {
            setText(AppConfig.getKinoAlbumUrl(ctx))
            setTextColor(Color.WHITE)
            isSingleLine = true
        }
        box.addView(kinoInput)

        // 6. OTA App Updates (GitHub Releases)
        addLabel("App Updates (Current: v${AppConfig.APP_VERSION})")
        val updateStatus = TextView(ctx).apply {
            text = "Repo: ${AppConfig.GITHUB_REPO}"
            setTextColor(0xFF94A3B8.toInt())
        }
        val updateProgress = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }
        val btnCheckUpdate = Button(ctx).apply {
            text = "Check & Install Update"
            isAllCaps = false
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

        AlertDialog.Builder(ctx)
            .setTitle("CarDash Settings")
            .setView(scroll)
            .setPositiveButton("Save & Close") { _, _ ->
                AppConfig.setKinoAlbumUrl(ctx, kinoInput.text.toString())
                (supportFragmentManager.findFragmentByTag("MEDIA") as? MediaHubFragment)?.reloadKinoFromConfig()
                applyGlobalAppearance()
            }
            .show()
    }

    private fun showDock() {
        leftDock.isVisible = true
        edgePill.isVisible = false
        resetDockTimer()
    }

    private fun resetDockTimer() {
        handler.removeCallbacks(hideDockRunnable)
        handler.postDelayed(hideDockRunnable, 5000)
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
        handler.removeCallbacksAndMessages(null)
    }
}
