package com.car.dash

import android.app.AlertDialog
import android.net.Uri
import android.view.WindowManager

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.Window
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.HorizontalScrollView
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

    companion object {
        @Volatile private var coldBootPlayed = false
    }

    private val handler = Handler(Looper.getMainLooper())
    private var leftWeight = 55f
    private var panelsSwapped = false
    private var dockOpen = true
    private var activeDockModeId: Int = R.id.btnSplit
    private var dockAnimator: ValueAnimator? = null
    private var voiceCallback: ((String) -> Unit)? = null
    private var lastSettingsCategory = 0
    private var latestAvailableRelease: ReleaseInfo? = null

    private lateinit var rootFrame: View
    private lateinit var splitRoot: LinearLayout
    private lateinit var panelA: View
    private lateinit var panelB: View
    private lateinit var settingsPanelHost: FrameLayout
    private var settingsOpenedFromMapOnly: Boolean = false
    private var activeSettingsKinoInput: EditText? = null
    private var isRefreshingSettingsUi: Boolean = false
    private var activeSettingsScrollView: ScrollView? = null
    private lateinit var divider: View
    private lateinit var leftDock: View
    private lateinit var dockContent: LinearLayout
    private lateinit var dockClock: TextClock
    private lateinit var edgePill: ImageButton
    private lateinit var btnDockUpdate: ImageButton

    private lateinit var miniPlayerPill: LinearLayout
    private lateinit var miniPlayerTitle: TextView
    private lateinit var btnMiniPrev: ImageButton
    private lateinit var btnMiniPlayPause: ImageButton
    private lateinit var btnMiniNext: ImageButton
    private var lastMiniTitle = ""
    private var lastMiniPlaying = false
    private var lastMiniHasMedia = false
    private var headunitSensors: HeadunitSensors? = null
    private var obdManager: ObdTelemetryManager? = null
    private var clusterOverlay: SpeedometerClusterOverlay? = null
    private val clusterTicker = object : Runnable {
        override fun run() {
            val ov = clusterOverlay ?: return
            val mf = supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment
            ov.updateTelemetry(
                gpsSpeedKmh = mf?.getCurrentSpeedKmh()?.toFloat() ?: 0f,
                tripDistanceKm = (mf?.getCurrentTripKm() ?: 0.0).toFloat(),
                speedLimit = mf?.getCurrentSpeedLimitKmh() ?: 60,
                cngRangeKm = (AppConfig.getCngFullRangeKm(this@MainActivity) - AppConfig.getCngTankDrivenMeters(this@MainActivity) / 1000f).coerceAtLeast(0f).toInt(),
                gForce = lastGForce,
                batteryVolts = lastVoltVal ?: 0f,
                cpuTempC = lastCpuTemp.toFloat(),
                obd = obdManager?.latest ?: ClusterObdData()
            )
            handler.postDelayed(this, 250L)
        }
    }
    private var bootSplash: BootSplashOverlay? = null
    private var activeSettingsDialogView: View? = null
    private var lastVoltVal: Float? = null
    private var lastVoltLbl: String = ""
    private var lastCpuTemp: Int = 0
    private var lastCpuHot: Boolean = false
    private var lastGForce: Float = 0f
    private var lastHardBrake: Boolean = false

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

    private var activeSpeechRecognizer: SpeechRecognizer? = null
    private var voiceListenDialog: android.app.Dialog? = null

    private val micPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val cb = voiceCallback
        if (granted && cb != null) {
            launchNativeSpeechOrIntent(cb)
        } else if (cb != null) {
            launchVoiceIntentFallback(cb)
        }
    }

    private val btPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants.values.any { it }) {
            (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)?.openObdDevicePicker()
        } else {
            Toast.makeText(this, "Bluetooth permission required for OBD-II", Toast.LENGTH_SHORT).show()
        }
    }

    fun requestBluetoothPermissionForObd() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            btPermLauncher.launch(
                arrayOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_SCAN
                )
            )
        } else {
            (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)?.openObdDevicePicker()
        }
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
        setTheme(R.style.Theme_CarDash)
        super.onCreate(savedInstanceState)
        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY) } catch (_: Exception) {}
        setContentView(R.layout.activity_main)
        window.setBackgroundDrawable(null)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableImmersiveMode()
        enableHighRefreshRate()
        requestLocationPermissions()

        rootFrame = findViewById(R.id.rootFrame)
        splitRoot = findViewById(R.id.splitRoot)
        panelA = findViewById(R.id.panelA)
        panelB = findViewById(R.id.panelB)
        settingsPanelHost = findViewById(R.id.settingsPanelHost)
        divider = findViewById(R.id.splitDivider)
        leftDock = findViewById(R.id.leftDock)
        dockContent = findViewById(R.id.dockContent)
        dockClock = findViewById(R.id.dockClock)
        edgePill = findViewById(R.id.edgePill)
        btnDockUpdate = findViewById(R.id.btnDockUpdate)

        miniPlayerPill = findViewById(R.id.miniPlayerPill)
        miniPlayerTitle = findViewById(R.id.miniPlayerTitle)
        btnMiniPrev = findViewById(R.id.btnMiniPrev)
        btnMiniPlayPause = findViewById(R.id.btnMiniPlayPause)
        btnMiniNext = findViewById(R.id.btnMiniNext)

        leftWeight = AppConfig.getSplitWeight(this)
        panelsSwapped = AppConfig.isPanelsSwapped(this)

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.panelA, OsmMapFragment(), "MAP")
                .replace(R.id.panelBFragment, MediaHubFragment(), "MEDIA")
                .commitNow()
        }

        applySplitState()
        applyGlobalAppearance()

        // Zero-delay instant cold boot (car silhouette splash removed for fastest startup)
        coldBootPlayed = true

        // Native No-OBD Topway TS9 Headunit Sensors (12V Voltage, ILL Headlights, ACC, Reverse Duck, Thermal, G-Force)
        headunitSensors = HeadunitSensors(
            context = this,
            onVoltageChanged = { volts, lbl ->
                lastVoltVal = volts
                lastVoltLbl = lbl
                (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)
                    ?.updateHeadunitTelemetry(lastVoltVal, lastVoltLbl, lastCpuTemp, lastCpuHot, lastGForce, lastHardBrake)
            },
            onHeadlightChanged = { on ->
                AppConfig.setIllHeadlightsActive(on, explicit = true)
                applyGlobalAppearance()
                val mf = supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment
                mf?.syncCarDynamicStateToMap()
                handler.postDelayed({ mf?.syncCarDynamicStateToMap() }, 250)
            },
            onReverseChanged = { inRev ->
                (supportFragmentManager.findFragmentByTag("MEDIA") as? MediaHubFragment)?.setReverseAudioDuck(inRev)
            },
            onAccPowerChanged = { accOn ->
                (supportFragmentManager.findFragmentByTag("MEDIA") as? MediaHubFragment)?.onAccPowerChanged(accOn)
            },
            onThermalChanged = { tempC, hot ->
                lastCpuTemp = tempC
                lastCpuHot = hot
                (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)
                    ?.updateHeadunitTelemetry(lastVoltVal, lastVoltLbl, lastCpuTemp, lastCpuHot, lastGForce, lastHardBrake)
            },
            onGForceChanged = { g, hardBrake ->
                lastGForce = g
                lastHardBrake = hardBrake
                (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)
                    ?.updateHeadunitTelemetry(lastVoltVal, lastVoltLbl, lastCpuTemp, lastCpuHot, lastGForce, lastHardBrake)
            }
        ).also { hs -> handler.postDelayed({ hs.start() }, 800L) }

        edgePill.setOnClickListener { showDock() }

        fun openSplitView() {
            if (::settingsPanelHost.isInitialized && settingsPanelHost.isVisible) closeSettingsPanel(restoreLayout = false)
            if (clusterOverlay != null) closeSpeedometerCluster()
            activeDockModeId = R.id.btnSplit
            panelA.isVisible = true
            panelB.isVisible = true
            divider.isVisible = true
            (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)?.setMapRenderActive(true)
            applySplitState()
            refreshDockButtonStyles()
            refreshMiniPlayerVisibility()
            resetDockTimer()
        }

        findViewById<View>(R.id.btnSplit).apply {
            setOnClickListener { openSplitView() }
            setOnLongClickListener {
                swapPanels()
                resetDockTimer()
                true
            }
        }

        findViewById<View>(R.id.btnMapOnly).setOnClickListener {
            if (::settingsPanelHost.isInitialized && settingsPanelHost.isVisible) closeSettingsPanel(restoreLayout = false)
            if (clusterOverlay != null) closeSpeedometerCluster()
            activeDockModeId = R.id.btnMapOnly
            panelA.isVisible = true
            panelB.isVisible = false
            divider.isVisible = false
            (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)?.setMapRenderActive(true)
            (panelA.layoutParams as LinearLayout.LayoutParams).weight = 100f
            splitRoot.requestLayout()
            notifyMediaPanelSplitState()
            refreshDockButtonStyles()
            refreshMiniPlayerVisibility()
            resetDockTimer()
        }

        findViewById<View>(R.id.btnMediaOnly).setOnClickListener {
            if (::settingsPanelHost.isInitialized && settingsPanelHost.isVisible) closeSettingsPanel(restoreLayout = false)
            if (clusterOverlay != null) closeSpeedometerCluster()
            activeDockModeId = R.id.btnMediaOnly
            panelA.isVisible = false
            panelB.isVisible = true
            divider.isVisible = false
            (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)?.setMapRenderActive(false)
            (panelB.layoutParams as LinearLayout.LayoutParams).weight = 100f
            splitRoot.requestLayout()
            notifyMediaPanelSplitState()
            refreshDockButtonStyles()
            refreshMiniPlayerVisibility()
            resetDockTimer()
        }

        findViewById<View>(R.id.btnAllApps).setOnClickListener {
            showAppDrawerDialog()
            resetDockTimer()
        }

        findViewById<View>(R.id.btnSpeedometer).setOnClickListener {
            openSpeedometerCluster()
            resetDockTimer()
        }

        btnDockUpdate.setOnClickListener {
            latestAvailableRelease?.let { showUpdateAvailableDialog(it) }
            resetDockTimer()
        }

        findViewById<View>(R.id.btnSettings).setOnClickListener {
            if (::settingsPanelHost.isInitialized && settingsPanelHost.isVisible) {
                closeSettingsPanel()
            } else {
                showSettingsDialog(lastSettingsCategory)
            }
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

        val dividerTouchSlop = ViewConfiguration.get(this).scaledTouchSlop.toFloat()
        var dividerDownX = 0f
        var dividerMoved = false
        var dividerDoubleTapped = false
        var lastDragLayoutMs = 0L
        var lastAppliedDragWeight = leftWeight
        val splitLocBuf = IntArray(2)
        val dividerGesture = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true
            override fun onDoubleTap(e: MotionEvent): Boolean {
                dividerDoubleTapped = true
                swapPanels()
                return true
            }
        })
        divider.setOnTouchListener { _, ev ->
            dividerGesture.onTouchEvent(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dividerDownX = ev.rawX
                    dividerMoved = false
                    dividerDoubleTapped = false
                    splitRoot.getLocationOnScreen(splitLocBuf)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dividerDoubleTapped && splitRoot.width > 0) {
                        if (!dividerMoved && kotlin.math.abs(ev.rawX - dividerDownX) > dividerTouchSlop) {
                            dividerMoved = true
                            lastAppliedDragWeight = leftWeight
                            (supportFragmentManager.findFragmentByTag("MEDIA") as? MediaHubFragment)?.setPanelResizing(true)
                        }
                        if (dividerMoved) {
                            val sw = splitRoot.width.toFloat()
                            val relX = (ev.rawX - splitLocBuf[0]).coerceIn(sw * 0.25f, sw * 0.75f)
                            val rawPct = (relX / sw) * 100f
                            leftWeight = (if (panelsSwapped) 100f - rawPct else rawPct).coerceIn(25f, 75f)
                            if (AppConfig.isRealtimePanelResize(this)) {
                                val now = android.os.SystemClock.uptimeMillis()
                                if (kotlin.math.abs(leftWeight - lastAppliedDragWeight) >= 0.8f && (now - lastDragLayoutMs) >= 32L) {
                                    lastDragLayoutMs = now
                                    lastAppliedDragWeight = leftWeight
                                    applySplitState(deferHeavyRefresh = true)
                                }
                            } else {
                                // Lightweight placeholder guide: move only divider bar during drag, zero panel re-layout until finger lifts!
                                val curCenterX = divider.left + divider.width * 0.5f
                                divider.translationX = relX - curCenterX
                                divider.alpha = 0.95f
                            }
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    divider.translationX = 0f
                    divider.alpha = 1f
                    if (dividerMoved) {
                        applySplitState(deferHeavyRefresh = false)
                        (supportFragmentManager.findFragmentByTag("MEDIA") as? MediaHubFragment)?.setPanelResizing(false)
                        AppConfig.setSplitWeight(this, leftWeight)
                    }
                    dividerMoved = false
                }
            }
            true
        }

        listOf(
            R.id.btnSplit to R.drawable.ic_split,
            R.id.btnMapOnly to R.drawable.ic_map,
            R.id.btnMediaOnly to R.drawable.ic_media,
            R.id.btnAllApps to R.drawable.ic_apps,
            R.id.btnSpeedometer to R.drawable.ic_speedometer,
            R.id.btnDockUpdate to R.drawable.ic_download,
            R.id.btnSettings to R.drawable.ic_settings,
            R.id.btnHideDock to R.drawable.ic_chevron_left,
            R.id.edgePill to R.drawable.ic_chevron_right,
            R.id.btnMiniPrev to R.drawable.ic_prev,
            R.id.btnMiniPlayPause to R.drawable.ic_pause,
            R.id.btnMiniNext to R.drawable.ic_next
        ).forEach { (viewId, iconRes) ->
            findViewById<ImageView>(viewId)?.let { VektorIcons.set(it, iconRes) }
        }
        dockOpen = true
        edgePill.isVisible = false
        resetDockTimer()
        handler.postDelayed(autoThemeTick, 60_000L)
        handler.postDelayed({ checkOtaOnStartupOnce() }, 4_500L)
    }

    fun updateMiniPlayer(title: String, isPlaying: Boolean, hasMedia: Boolean) {
        if (title == lastMiniTitle && isPlaying == lastMiniPlaying && hasMedia == lastMiniHasMedia) return
        val titleChanged = title != lastMiniTitle
        val playChanged = isPlaying != lastMiniPlaying
        lastMiniTitle = title
        lastMiniPlaying = isPlaying
        lastMiniHasMedia = hasMedia
        if (titleChanged) miniPlayerTitle.text = title.ifBlank { "Now Playing" }
        if (playChanged) VektorIcons.set(btnMiniPlayPause, if (isPlaying) R.drawable.ic_pause else R.drawable.ic_media)
        refreshMiniPlayerVisibility()
    }

    private fun refreshMiniPlayerVisibility() {
        if (clusterOverlay != null) {
            miniPlayerPill.isVisible = false
            return
        }
        val mapOnlyMode = panelA.isVisible && !panelB.isVisible
        miniPlayerPill.isVisible = mapOnlyMode && lastMiniHasMedia
    }

    var activeNavEtaMinutes: Int = 0
        private set
    var activeNavDestName: String = ""
        private set

    fun setNavVoiceDuck(ducked: Boolean) {
        (supportFragmentManager.findFragmentByTag("MEDIA") as? MediaHubFragment)?.setNavVoiceDuck(ducked)
    }

    fun updateNavigationEta(remainingMinutes: Int, destName: String) {
        val cleanMin = remainingMinutes.coerceAtLeast(0)
        if (cleanMin == activeNavEtaMinutes && destName == activeNavDestName) return
        activeNavEtaMinutes = cleanMin
        activeNavDestName = destName
        (supportFragmentManager.findFragmentByTag("MEDIA") as? MediaHubFragment)
            ?.onNavigationEtaUpdated(cleanMin, destName)
    }

    fun requestGoogleAccountLogin(forceSwitch: Boolean = false, onDone: (Boolean) -> Unit = {}) {
        GoogleAuthManager.showGoogleSignInDialog(this, forceSwitchAccount = forceSwitch) { loggedIn ->
            (supportFragmentManager.findFragmentByTag("MEDIA") as? MediaHubFragment)?.onGoogleLoginUpdated()
            onDone(loggedIn)
        }
    }

    private fun animateDock(open: Boolean) {
        dockOpen = open
        (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)?.setLeftDockHidden(!open)
        dockAnimator?.cancel()

        val targetWidth = if (open) AppConfig.dp(this, AppConfig.getDockWidthDp(this), false) else 0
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

        (supportFragmentManager.findFragmentByTag("MEDIA") as? MediaHubFragment)?.setPanelResizing(true)
        dockAnimator = ValueAnimator.ofInt(startWidth, targetWidth).apply {
            duration = 220L
            interpolator = FastOutSlowInInterpolator()
            addUpdateListener { anim ->
                val w = anim.animatedValue as Int
                lp.width = w
                lp.marginEnd = if (w > 0) targetMargin else 0
                leftDock.layoutParams = lp
                if (w == 0 && !open) edgePill.isVisible = true
            }
            addListener(object : AnimatorListenerAdapter() {
                private fun finish() {
                    (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)?.refreshMap()
                    (supportFragmentManager.findFragmentByTag("MEDIA") as? MediaHubFragment)?.setPanelResizing(false)
                }
                override fun onAnimationEnd(animation: Animator) = finish()
                override fun onAnimationCancel(animation: Animator) = finish()
            })
            start()
        }
    }

    private fun swapPanels() {
        panelsSwapped = !panelsSwapped
        AppConfig.setPanelsSwapped(this, panelsSwapped)
        if (!panelA.isVisible || !panelB.isVisible) {
            activeDockModeId = R.id.btnSplit
            panelA.isVisible = true
            panelB.isVisible = true
            divider.isVisible = true
        }
        applySplitState()
        refreshDockButtonStyles()
        refreshMiniPlayerVisibility()
        Toast.makeText(
            this,
            if (panelsSwapped) "Swapped: Media Left • Maps Right" else "Swapped: Maps Left • Media Right",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun applySplitState(deferHeavyRefresh: Boolean = false) {
        val wantDir = if (panelsSwapped) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        if (splitRoot.layoutDirection != wantDir) {
            splitRoot.layoutDirection = wantDir
        }
        (panelA.layoutParams as LinearLayout.LayoutParams).weight = leftWeight
        (panelB.layoutParams as LinearLayout.LayoutParams).weight = 100f - leftWeight
        splitRoot.requestLayout()
        if (!deferHeavyRefresh) {
            (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)?.refreshMap()
        }
        notifyMediaPanelSplitState()
    }

    private fun notifyMediaPanelSplitState() {
        val isSplit = panelA.isVisible && panelB.isVisible
        val mediaPct = when {
            isSplit -> 100f - leftWeight
            panelB.isVisible -> 100f
            else -> 0f
        }
        (supportFragmentManager.findFragmentByTag("MEDIA") as? MediaHubFragment)
            ?.onMediaSplitWidthChanged(mediaPct, isSplit)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_DOWN) {
            (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)?.dismissSearchOverlaysIfOutside(ev.rawX, ev.rawY)
            (supportFragmentManager.findFragmentByTag("MEDIA") as? MediaHubFragment)?.dismissSearchOverlaysIfOutside(ev.rawX, ev.rawY)
        }
        if (ev.action == MotionEvent.ACTION_DOWN) {
            val focused = currentFocus
            if (focused is EditText) {
                val outRect = Rect()
                focused.getGlobalVisibleRect(outRect)
                if (!outRect.contains(ev.rawX.toInt(), ev.rawY.toInt())) {
                    focused.clearFocus()
                    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.hideSoftInputFromWindow(focused.windowToken, 0)
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        val media = supportFragmentManager.findFragmentByTag("MEDIA") as? MediaHubFragment
        if (clusterOverlay != null) { closeSpeedometerCluster(); return }
        if (media?.handleBackPress() == true) return
        // Keep Home launcher alive in RAM instead of finish()
    }

    fun startVoiceInput(onResult: (String) -> Unit) {
        voiceCallback = onResult
        val hasAudioPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!hasAudioPerm) {
            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        launchNativeSpeechOrIntent(onResult)
    }

    private fun stopActiveVoiceRecognizer() {
        try { activeSpeechRecognizer?.cancel() } catch (_: Exception) {}
        try { activeSpeechRecognizer?.destroy() } catch (_: Exception) {}
        activeSpeechRecognizer = null
        try { voiceListenDialog?.dismiss() } catch (_: Exception) {}
        voiceListenDialog = null
    }

    private fun launchNativeSpeechOrIntent(onResult: (String) -> Unit) {
        stopActiveVoiceRecognizer()
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            launchVoiceIntentFallback(onResult)
            return
        }
        try {
            val sr = SpeechRecognizer.createSpeechRecognizer(this)
            activeSpeechRecognizer = sr
            val p = AppConfig.getPalette(this)
            val statusTv = TextView(this).apply {
                text = "Listening... Speak destination or song"
                textSize = AppConfig.sp(this@MainActivity, 14f)
                typeface = AppConfig.getTypeface(this@MainActivity, extraBold = true)
                setTextColor(p.textPrimary)
                gravity = Gravity.CENTER
            }
            val partialTv = TextView(this).apply {
                text = "Tap Cancel or speak clearly"
                textSize = AppConfig.sp(this@MainActivity, 12f)
                setTextColor(p.textSecondary)
                gravity = Gravity.CENTER
            }
            val dlg = AppConfig.showMinimalDialog(this, "Voice Search", null, widthFrac = 0.44f) { d, body ->
                body.addView(statusTv, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(this@MainActivity, 8, false) })
                body.addView(partialTv, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(this@MainActivity, 14, false) })
                val cancelBtn = Button(this).apply {
                    text = "Cancel"
                    isAllCaps = false
                    typeface = AppConfig.getTypeface(this@MainActivity, extraBold = true)
                    background = AppConfig.roundedBg(this@MainActivity, p.surfaceContainer, 12, p.outline)
                    setTextColor(p.textPrimary)
                    setOnClickListener { stopActiveVoiceRecognizer() }
                }
                body.addView(cancelBtn, LinearLayout.LayoutParams(-1, AppConfig.dp(this@MainActivity, 40, false)))
                d.setOnDismissListener {
                    try { activeSpeechRecognizer?.destroy() } catch (_: Exception) {}
                    activeSpeechRecognizer = null
                }
            }
            voiceListenDialog = dlg

            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    statusTv.text = "Listening now..."
                }
                override fun onBeginningOfSpeech() {
                    statusTv.text = "Hearing you..."
                }
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    statusTv.text = "Processing..."
                }
                override fun onError(error: Int) {
                    stopActiveVoiceRecognizer()
                    // On recognizer service error, try standard intent fallback automatically
                    if (error == SpeechRecognizer.ERROR_CLIENT || error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS || error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
                        launchVoiceIntentFallback(onResult)
                    } else if (error != SpeechRecognizer.ERROR_NO_MATCH) {
                        Toast.makeText(this@MainActivity, "Voice error ($error) — trying system voice", Toast.LENGTH_SHORT).show()
                        launchVoiceIntentFallback(onResult)
                    } else {
                        Toast.makeText(this@MainActivity, "Didn't catch that — tap mic to try again", Toast.LENGTH_SHORT).show()
                    }
                }
                override fun onResults(results: Bundle?) {
                    val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
                    stopActiveVoiceRecognizer()
                    if (!spoken.isNullOrBlank()) {
                        voiceCallback = null
                        onResult(spoken)
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    val part = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
                    if (!part.isNullOrBlank()) partialTv.text = part
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val recIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            }
            sr.startListening(recIntent)
        } catch (_: Exception) {
            stopActiveVoiceRecognizer()
            launchVoiceIntentFallback(onResult)
        }
    }

    private fun launchVoiceIntentFallback(onResult: (String) -> Unit) {
        voiceCallback = onResult
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak destination or song...")
        }
        try {
            voiceLauncher.launch(intent)
        } catch (_: Exception) {
            voiceCallback = null
            Toast.makeText(this, "Install Google App / Speech Services on headunit for Voice Search", Toast.LENGTH_LONG).show()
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

    private fun refreshDockButtonStyles() {
        val p = AppConfig.getPalette(this)
        val dockPx = AppConfig.dp(this, AppConfig.getDockWidthDp(this), false)
        val maxBtnPx = (dockPx - AppConfig.dp(this, 14, false)).coerceAtLeast(AppConfig.dp(this, 32, false))
        val btnSize = AppConfig.iconDp(this, 48).coerceAtMost(maxBtnPx)
        val btnH = (btnSize * 0.88f).toInt().coerceAtLeast(AppConfig.dp(this, 30, false))
        val targetGlyph = (AppConfig.dp(this, 20, false) * AppConfig.getIconScale(this)).toInt()
        val iconPad = ((minOf(btnSize, btnH) - targetGlyph) / 2).coerceIn(AppConfig.dp(this, 4, false), (minOf(btnSize, btnH) * 0.34f).toInt())
        for (i in 1 until dockContent.childCount) {
            val btn = dockContent.getChildAt(i) as? ImageButton ?: continue
            val settingsOpen = ::settingsPanelHost.isInitialized && settingsPanelHost.isVisible
            val isActive = if (settingsOpen) btn.id == R.id.btnSettings else btn.id == activeDockModeId
            val isUpdate = btn.id == R.id.btnDockUpdate
            btn.background = when {
                isUpdate -> AppConfig.roundedBg(this, 0xFF10B981.toInt(), 12)
                isActive -> AppConfig.roundedBg(this, p.primary, 12)
                else -> ColorDrawable(Color.TRANSPARENT)
            }
            val fgColor = when {
                isUpdate -> Color.WHITE
                isActive -> p.onPrimary
                else -> p.textSecondary
            }
            btn.setColorFilter(fgColor)
            btn.setPadding(iconPad, iconPad, iconPad, iconPad)
            val blp = btn.layoutParams as LinearLayout.LayoutParams
            blp.width = btnSize
            blp.height = btnH
            btn.layoutParams = blp
        }
    }

    fun isMapFullscreen(): Boolean = (activeDockModeId == R.id.btnMapOnly)

    fun toggleMapFullscreen(): Boolean {
        val targetId = if (activeDockModeId == R.id.btnMapOnly) R.id.btnSplit else R.id.btnMapOnly
        findViewById<View>(targetId)?.performClick()
        return activeDockModeId == R.id.btnMapOnly
    }

    fun applyGlobalAppearance(rebuildSettings: Boolean = false) {
        val p = AppConfig.getPalette(this)
        rootFrame.background = AppConfig.hudBackdropDrawable(this, p)
        AppConfig.stripHeavyElevations(rootFrame)
        leftDock.background = AppConfig.surfaceBg(this, p, 16)
        panelA.background = AppConfig.surfaceBg(this, p, 18)
        panelB.background = AppConfig.surfaceBg(this, p, 18)
        edgePill.background = AppConfig.surfaceBg(this, p, 12)
        edgePill.setColorFilter(p.textPrimary)

        miniPlayerPill.background = AppConfig.surfaceBg(this, p, 16)
        miniPlayerTitle.setTextColor(p.textPrimary)
        btnMiniPrev.background = AppConfig.roundedBg(this, p.surfaceContainer, 12)
        btnMiniPrev.setColorFilter(p.textPrimary)
        btnMiniPlayPause.background = AppConfig.roundedBg(this, p.primary, 12)
        btnMiniPlayPause.setColorFilter(p.onPrimary)
        btnMiniNext.background = AppConfig.roundedBg(this, p.surfaceContainer, 12)
        btnMiniNext.setColorFilter(p.textPrimary)

        val divLp = divider.layoutParams as LinearLayout.LayoutParams
        divLp.width = AppConfig.dp(this, AppConfig.getDividerWidthDp(this), applyUiScale = false)
        divider.layoutParams = divLp

        if (dockOpen) {
            val dockLp = leftDock.layoutParams as LinearLayout.LayoutParams
            dockLp.width = AppConfig.dp(this, AppConfig.getDockWidthDp(this), false)
            leftDock.layoutParams = dockLp
        }

        dockClock.setTextColor(p.textPrimary)
        dockClock.textSize = AppConfig.sp(this, 16f)
        dockClock.typeface = AppConfig.getTypeface(this, extraBold = true)

        refreshDockButtonStyles()

        (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)?.apply {
            applyAppearance()
            syncCarDynamicStateToMap()
        }
        (supportFragmentManager.findFragmentByTag("MEDIA") as? MediaHubFragment)?.applyAppearance()
        if (rebuildSettings && ::settingsPanelHost.isInitialized && settingsPanelHost.isVisible && !isRefreshingSettingsUi) {
            val savedY = activeSettingsScrollView?.scrollY ?: 0
            isRefreshingSettingsUi = true
            try {
                showSettingsDialog(lastSettingsCategory, preserveScrollY = savedY)
            } finally {
                isRefreshingSettingsUi = false
            }
        }
        VektorIcons.refreshTree(rootFrame, this)
        AppConfig.applyLiveTextScale(rootFrame, this)
        AppConfig.applyLiveTextScale(activeSettingsDialogView, this)
    }

    // ==================== CLEAN 2-PANE CATEGORIZED SETTINGS DASHBOARD ====================

    private fun closeSettingsPanel(restoreLayout: Boolean = true) {
        activeSettingsKinoInput?.let { inp ->
            val newUrl = inp.text.toString().trim()
            if (newUrl.isNotBlank() && newUrl != AppConfig.getKinoAlbumUrl(this)) {
                AppConfig.setKinoAlbumUrl(this, newUrl)
                (supportFragmentManager.findFragmentByTag("MEDIA") as? MediaHubFragment)?.reloadKinoFromConfig()
            }
        }
        activeSettingsKinoInput = null
        activeSettingsDialogView = null
        activeSettingsScrollView = null
        if (::settingsPanelHost.isInitialized) {
            settingsPanelHost.removeAllViews()
            settingsPanelHost.isVisible = false
        }
        if (restoreLayout && settingsOpenedFromMapOnly) {
            settingsOpenedFromMapOnly = false
            activeDockModeId = R.id.btnMapOnly
            panelA.isVisible = true
            panelB.isVisible = false
            divider.isVisible = false
            (panelA.layoutParams as LinearLayout.LayoutParams).weight = 100f
            splitRoot.requestLayout()
            notifyMediaPanelSplitState()
            refreshMiniPlayerVisibility()
        } else {
            settingsOpenedFromMapOnly = false
        }
        refreshDockButtonStyles()
    }

    private fun showSettingsDialog(initialTab: Int = 0, preserveScrollY: Int = 0) {
        val ctx = this
        if (clusterOverlay != null) closeSpeedometerCluster()
        // If user is in Map-Only mode, temporarily open the right panel slot for docked Settings
        if (!panelB.isVisible) {
            settingsOpenedFromMapOnly = true
            panelA.isVisible = true
            panelB.isVisible = true
            divider.isVisible = true
            (panelA.layoutParams as LinearLayout.LayoutParams).weight = leftWeight.coerceIn(45f, 58f)
            (panelB.layoutParams as LinearLayout.LayoutParams).weight = 100f - leftWeight.coerceIn(45f, 58f)
            splitRoot.requestLayout()
            notifyMediaPanelSplitState()
            refreshMiniPlayerVisibility()
        }

        val p = AppConfig.getPalette(ctx)
        val tf = AppConfig.getTypeface(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)

        var selectedTab = initialTab.coerceIn(0, 3)
        var kinoInputRef: EditText? = null

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = AppConfig.surfaceBg(ctx, p, 18)
            val pad = AppConfig.dp(ctx, 12, false)
            setPadding(pad, pad, pad, pad)
        }

        // Top Header Bar
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(4, 0, 4, AppConfig.dp(ctx, 8, false))
        }
        val titleTv = TextView(ctx).apply {
            text = "Settings"
            textSize = AppConfig.sp(ctx, 17f)
            setTextColor(p.textPrimary)
            typeface = tfBold
        }
        val verPill = TextView(ctx).apply {
            text = "v${AppConfig.APP_VERSION}"
            textSize = 11f
            setTextColor(p.primary)
            typeface = tfBold
            background = AppConfig.floatingSurfaceBg(ctx, p, 999)
            setPadding(12, 4, 12, 4)
        }
        val btnClose = ImageButton(ctx).apply {
            VektorIcons.set(this, R.drawable.ic_close)
            background = AppConfig.floatingSurfaceBg(ctx, p, 999)
            setColorFilter(p.textPrimary)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setOnClickListener { closeSettingsPanel() }
        }
        header.addView(titleTv, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(verPill, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 8, false) })
        header.addView(btnClose, LinearLayout.LayoutParams(AppConfig.dp(ctx, 34, false), AppConfig.dp(ctx, 34, false)))
        root.addView(header)

        // Compact Horizontal Category Tabs (fits cleanly inside Media panel slot)
        val tabBarScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
        }
        val leftRail = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tabBarScroll.addView(leftRail)
        root.addView(tabBarScroll, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 10, false) })

        val rightScroll = ScrollView(ctx)
        activeSettingsScrollView = rightScroll
        val rightPane = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(AppConfig.dp(ctx, 2, false), 0, AppConfig.dp(ctx, 2, false), AppConfig.dp(ctx, 12, false))
        }
        rightScroll.addView(rightPane)
        root.addView(rightScroll, LinearLayout.LayoutParams(-1, 0, 1f))

        fun addCard(parent: LinearLayout, title: String? = null): LinearLayout {
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = AppConfig.surfaceBg(ctx, p, 16)
                val cp = AppConfig.dp(ctx, 12, false)
                setPadding(cp, cp, cp, cp)
            }
            if (!title.isNullOrBlank()) {
                card.addView(TextView(ctx).apply {
                    text = title
                    textSize = AppConfig.sp(ctx, 13.5f)
                    setTextColor(p.textPrimary)
                    typeface = tfBold
                    setPadding(0, 0, 0, AppConfig.dp(ctx, 8, false))
                })
            }
            parent.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = AppConfig.dp(ctx, 10, false) })
            return card
        }

        fun addToggle(parent: LinearLayout, label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
            parent.addView(Switch(ctx).apply {
                text = label
                textSize = AppConfig.sp(ctx, 13f)
                typeface = tf
                setTextColor(p.textPrimary)
                isChecked = checked
                setPadding(2, AppConfig.dp(ctx, 6, false), 2, AppConfig.dp(ctx, 6, false))
                setOnCheckedChangeListener { _, c -> onChange(c) }
            }, LinearLayout.LayoutParams(-1, -2))
        }

        fun mapFragment() = supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment
        fun mediaFragment() = supportFragmentManager.findFragmentByTag("MEDIA") as? MediaHubFragment

        // ---- TAB 0: VEHICLE & 3D ----
        fun renderVehicleTab() {
            val previewCard = addCard(rightPane, "3D Vehicle Preview (Drag to Rotate)")
            val preview3D = Car3DPreviewView(ctx).apply {
                background = AppConfig.roundedBg(ctx, 0xFF0B1220.toInt(), 14)
            }
            previewCard.addView(preview3D, LinearLayout.LayoutParams(-1, AppConfig.dp(ctx, 132, false)))

            // 3D Garage Model Selector (18 Sketchfab 3D Models + 3D Arrow in clean 3-column grid)
            val effectsCard = addCard(rightPane, "3D Car Effects & Motion")
            addToggle(
                effectsCard,
                "Auto-Rotate 3D Car (Cockpit)",
                AppConfig.isCockpitCarAutoRotate(ctx)
            ) { on ->
                AppConfig.setCockpitCarAutoRotate(ctx, on)
                Toast.makeText(ctx, if (on) "Cockpit Auto-Rotate ON" else "Cockpit Auto-Rotate OFF", Toast.LENGTH_SHORT).show()
            }
            addToggle(
                effectsCard,
                "Exhaust Smoke Particles (When Moving)",
                AppConfig.isExhaustSmokeEnabled(ctx)
            ) { on ->
                AppConfig.setExhaustSmokeEnabled(ctx, on)
                mapFragment()?.syncExhaustSmokeSetting(on)
                Toast.makeText(ctx, if (on) "Exhaust Smoke ON" else "Exhaust Smoke OFF", Toast.LENGTH_SHORT).show()
            }

            val modelCard = addCard(rightPane, "3D Car Garage (${CarAvatarStyle.entries.size} Models)")
            val modelButtons = mutableListOf<Pair<CarAvatarStyle, Button>>()
            fun refreshModelBtns() {
                val cur = AppConfig.getCarAvatarStyle(ctx)
                modelButtons.forEach { (st, btn) ->
                    val sel = st == cur
                    btn.background = AppConfig.roundedBg(ctx, if (sel) p.primary else p.surface, 12)
                    btn.setTextColor(if (sel) p.onPrimary else p.textPrimary)
                }
            }
            val btnH = AppConfig.dp(ctx, 36, false)
            CarAvatarStyle.entries.chunked(3).forEach { rowItems ->
                val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                rowItems.forEach { st ->
                    val btn = Button(ctx).apply {
                        text = st.label
                        isAllCaps = false
                        minWidth = 0
                        minimumWidth = 0
                        minHeight = 0
                        minimumHeight = 0
                        textSize = 11.5f
                        maxLines = 1
                        typeface = tfBold
                        setPadding(6, 4, 6, 4)
                        setOnClickListener {
                            AppConfig.setCarAvatarStyle(ctx, st)
                            refreshModelBtns()
                            preview3D.updateVehicle(st, AppConfig.getCarPaintColor(ctx))
                            mapFragment()?.reloadCarAvatar()
                        }
                    }
                    modelButtons.add(st to btn)
                    row.addView(btn, LinearLayout.LayoutParams(0, btnH, 1f).apply { setMargins(3, 3, 3, 3) })
                }
                repeat(3 - rowItems.size) {
                    row.addView(View(ctx), LinearLayout.LayoutParams(0, btnH, 1f).apply { setMargins(3, 3, 3, 3) })
                }
                modelCard.addView(row)
            }
            refreshModelBtns()

            // Preset Paint Color Swatches (Original Livery + 8 Custom Paint Colors)
            val colorCard = addCard(rightPane)
            val colorTitle = TextView(ctx).apply {
                text = "Paint Color: ${AppConfig.getCarPaintColor(ctx).label}"
                textSize = AppConfig.sp(ctx, 13.5f)
                setTextColor(p.textPrimary)
                typeface = tfBold
                setPadding(0, 0, 0, AppConfig.dp(ctx, 8, false))
            }
            colorCard.addView(colorTitle)

            val swatchViews = mutableListOf<Pair<CarPaintColor, TextView>>()
            val swatchScroll = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
            val swatchRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(4, 4, 4, 4)
            }
            fun refreshSwatches() {
                val cur = AppConfig.getCarPaintColor(ctx)
                colorTitle.text = "Paint Color: ${cur.label}"
                swatchViews.forEach { (c, v) ->
                    val sel = c == cur
                    v.background = GradientDrawable().apply {
                        shape = if (c.isStock) GradientDrawable.RECTANGLE else GradientDrawable.OVAL
                        if (c.isStock) cornerRadius = AppConfig.dp(ctx, 17, false).toFloat()
                        setColor(if (c.isStock) (if (sel) p.primary else p.surface) else c.hex)
                        setStroke(
                            AppConfig.dp(ctx, if (sel) 3 else 1, false),
                            if (sel) Color.WHITE else p.outline
                        )
                    }
                    if (c.isStock) {
                        v.setTextColor(if (sel) p.onPrimary else p.textPrimary)
                    }
                    v.scaleX = if (sel) 1.12f else 1.0f
                    v.scaleY = if (sel) 1.12f else 1.0f
                }
            }
            val swSz = AppConfig.dp(ctx, 34, false)
            CarPaintColor.entries.forEach { paint ->
                val sw = TextView(ctx).apply {
                    contentDescription = paint.label
                    gravity = Gravity.CENTER
                    if (paint.isStock) {
                        text = "Stock"
                        textSize = 11f
                        typeface = tfBold
                        setPadding(AppConfig.dp(ctx, 11, false), 0, AppConfig.dp(ctx, 11, false), 0)
                    }
                    setOnClickListener {
                        AppConfig.setCarPaintColor(ctx, paint)
                        refreshSwatches()
                        preview3D.updateVehicle(AppConfig.getCarAvatarStyle(ctx), paint)
                        mapFragment()?.reloadCarAvatar()
                    }
                }
                swatchViews.add(paint to sw)
                swatchRow.addView(
                    sw,
                    LinearLayout.LayoutParams(if (paint.isStock) -2 else swSz, swSz).apply {
                        marginEnd = AppConfig.dp(ctx, 8, false)
                    }
                )
            }
            refreshSwatches()
            swatchScroll.addView(swatchRow)
            colorCard.addView(swatchScroll)

            val hlCard = addCard(rightPane, "Car Headlights (Low / High Beam)")
            val hlRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val hlBtns = mutableListOf<Pair<HeadlightBeamMode, Button>>()
            fun refreshHlBtns() {
                val cur = AppConfig.getHeadlightBeamMode(ctx)
                hlBtns.forEach { (m, btn) ->
                    val sel = m == cur
                    btn.background = if (sel) AppConfig.roundedBg(ctx, p.primary, 12) else AppConfig.floatingSurfaceBg(ctx, p, 12)
                    btn.setTextColor(if (sel) p.onPrimary else p.textPrimary)
                }
            }
            HeadlightBeamMode.entries.forEach { mode ->
                val b = Button(ctx).apply {
                    text = mode.label
                    isAllCaps = false
                    textSize = AppConfig.sp(ctx, 11.5f)
                    typeface = tfBold
                    setOnClickListener {
                        AppConfig.setHeadlightBeamMode(ctx, mode)
                        refreshHlBtns()
                        preview3D.invalidate()
                        mapFragment()?.syncCarDynamicStateToMap()
                    }
                }
                hlBtns.add(mode to b)
                hlRow.addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = 6 })
            }
            refreshHlBtns()
            hlCard.addView(hlRow)
        }

        // ---- TAB 1: NAVIGATION & GPS ----
        fun renderNavigationTab() {
            val offlineMapCard = addCard(rightPane, "Offline Maps (Select Area & Download)")
            val regs = OfflineMapManager.listRegions(ctx)
            val usedBytes = OfflineMapManager.getTotalTilesBytes(ctx)
            val freeBytes = OfflineMapManager.getFreeBytes(ctx)
            offlineMapCard.addView(TextView(ctx).apply {
                text = "Saved Regions: ${regs.size} • Offline Map Size: ${OfflineMapManager.formatBytes(usedBytes)} • Free Storage: ${OfflineMapManager.formatBytes(freeBytes)}"
                textSize = AppConfig.sp(ctx, 12f)
                setTextColor(p.textSecondary)
                setPadding(0, 0, 0, AppConfig.dp(ctx, 8, false))
            })
            val omRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val btnSelArea = Button(ctx).apply {
                text = "Select & Download Map Area"
                isAllCaps = false
                typeface = tfBold
                background = AppConfig.roundedBg(ctx, p.primary, 12)
                setTextColor(p.onPrimary)
                setOnClickListener {
                    closeSettingsPanel()
                    (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)?.openOfflineMapDownloaderOverlay()
                }
            }
            val btnClearMaps = Button(ctx).apply {
                text = "Clear"
                isAllCaps = false
                typeface = tfBold
                background = AppConfig.floatingSurfaceBg(ctx, p, 12)
                setTextColor(p.textPrimary)
                setOnClickListener {
                    OfflineMapManager.clearAllOfflineMaps(ctx)
                    Toast.makeText(ctx, "Offline map tiles cleared", Toast.LENGTH_SHORT).show()
                    closeSettingsPanel()
                    showSettingsDialog(1)
                }
            }
            omRow.addView(btnSelArea, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = 8 })
            omRow.addView(btnClearMaps, LinearLayout.LayoutParams(-2, -2))
            offlineMapCard.addView(omRow)

            val perfCard = addCard(rightPane, "Map View & Performance")
            addToggle(
                perfCard,
                "Performance Mode (2D Top-Down • OFF = 3D)",
                AppConfig.isMapPerformanceMode(ctx)
            ) { on ->
                AppConfig.setMapPerformanceMode(ctx, on)
                mapFragment()?.applyPerformanceMode(on)
                Toast.makeText(
                    ctx,
                    if (on) "Performance Mode: 2D Top-Down" else "3D Map Mode Enabled",
                    Toast.LENGTH_SHORT
                ).show()
            }
            perfCard.addView(TextView(ctx).apply {
                text = "Default ON: flat top-down 2D map with zero tilt & lower GPU load. Turn OFF for 3D buildings & chase camera."
                textSize = 11.5f
                setTextColor(p.textSecondary)
                setPadding(0, 2, 0, 2)
            })

            val radarCard = addCard(rightPane, "Road Radar & Driving Alerts")
            addToggle(radarCard, "Speed Camera Alerts (Ghaziabad/NCR + OSM)", AppConfig.isSpeedCamAlertsEnabled(ctx)) {
                AppConfig.setSpeedCamAlertsEnabled(ctx, it)
                mapFragment()?.applyAppearance()
            }
            addToggle(radarCard, "Red-Light Cameras (RLVD) & Checkposts", AppConfig.isRlvdAlertsEnabled(ctx)) {
                AppConfig.setRlvdAlertsEnabled(ctx, it)
                mapFragment()?.applyAppearance()
            }
            addToggle(radarCard, "Speed Breakers & Railway Crossings", AppConfig.isSpeedBreakerAlertsEnabled(ctx)) {
                AppConfig.setSpeedBreakerAlertsEnabled(ctx, it)
                mapFragment()?.applyAppearance()
            }
            addToggle(radarCard, "Toll Plazas & Early Expressway Exits", AppConfig.isTollExitAlertsEnabled(ctx)) {
                AppConfig.setTollExitAlertsEnabled(ctx, it)
                mapFragment()?.applyAppearance()
            }
            addToggle(radarCard, "Average Speed Zone Tracker (DME / Yamuna / EPE)", AppConfig.isAvgSpeedZoneEnabled(ctx)) {
                AppConfig.setAvgSpeedZoneEnabled(ctx, it)
                mapFragment()?.applyAppearance()
            }
            addToggle(radarCard, "Radar Voice Warnings (TTS)", AppConfig.isSpeedCamVoiceEnabled(ctx)) {
                AppConfig.setSpeedCamVoiceEnabled(ctx, it)
            }

            val cngAudioCard = addCard(rightPane, "CNG Range, Trip & Speed Volume")
            addToggle(cngAudioCard, "Smart CNG Range Bar & Low-CNG Alert", AppConfig.isCngRangeBarEnabled(ctx)) {
                AppConfig.setCngRangeBarEnabled(ctx, it)
                mapFragment()?.applyAppearance()
            }
            cngAudioCard.addView(Button(ctx).apply {
                text = "Configure CNG Tank / Log Refill"
                isAllCaps = false
                typeface = tfBold
                background = AppConfig.roundedBg(ctx, p.surface, 12, p.outline)
                setTextColor(p.textPrimary)
                setOnClickListener {
                    closeSettingsPanel()
                    mapFragment()?.showCngRangeDialog()
                }
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 4; bottomMargin = 6 })

            addToggle(cngAudioCard, "Show Mini Trip Meter (Distance / Avg Speed)", AppConfig.isTripMeterEnabled(ctx)) {
                AppConfig.setTripMeterEnabled(ctx, it)
                mapFragment()?.applyAppearance()
            }
            addToggle(cngAudioCard, "Speed-Sensitive Volume (Auto GALA)", AppConfig.isAutoGalaEnabled(ctx)) {
                AppConfig.setAutoGalaEnabled(ctx, it)
                if (!it) mapFragment()?.restoreAutoGalaBaseVolume()
            }
            val galaRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val galaLabels = arrayOf("Gentle +2", "Medium +3", "Strong +4")
            val curGala = AppConfig.getAutoGalaStrength(ctx)
            galaLabels.forEachIndexed { idx, lbl ->
                val sel = idx == curGala
                galaRow.addView(Button(ctx).apply {
                    text = lbl
                    isAllCaps = false
                    typeface = tfBold
                    background = if (sel) AppConfig.roundedBg(ctx, p.primary, 12) else AppConfig.floatingSurfaceBg(ctx, p, 12)
                    setTextColor(if (sel) p.onPrimary else p.textPrimary)
                    setOnClickListener {
                        AppConfig.setAutoGalaStrength(ctx, idx)
                        showSettingsDialog(1)
                    }
                }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = 6 })
            }
            cngAudioCard.addView(galaRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 4 })

            val obdCard = addCard(rightPane, "OBD-II Live Engine Health (ELM327)")
            addToggle(obdCard, "OBD-II Auto-Connect & Live HUD Pill", AppConfig.isObdEnabled(ctx)) { on ->
                AppConfig.setObdEnabled(ctx, on)
                mapFragment()?.refreshObdConnection()
                if (on && AppConfig.getObdDeviceAddress(ctx).isBlank()) {
                    closeSettingsPanel()
                    mapFragment()?.openObdDevicePicker()
                }
            }
            val savedObdName = AppConfig.getObdDeviceName(ctx).ifBlank { "No ELM327 paired/selected" }
            obdCard.addView(TextView(ctx).apply {
                text = "Adapter: $savedObdName • Status: ${Obd2Manager.latest.status}"
                textSize = 11.5f
                setTextColor(p.textSecondary)
                setPadding(0, 2, 0, 6)
            })
            val obdBtnRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            obdBtnRow.addView(Button(ctx).apply {
                text = "Select ELM327"
                isAllCaps = false
                typeface = tfBold
                background = AppConfig.roundedBg(ctx, p.surface, 12, p.outline)
                setTextColor(p.textPrimary)
                setOnClickListener {
                    closeSettingsPanel()
                    mapFragment()?.openObdDevicePicker()
                }
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = 6 })
            obdBtnRow.addView(Button(ctx).apply {
                text = "Live Health & DTCs"
                isAllCaps = false
                typeface = tfBold
                background = AppConfig.roundedBg(ctx, p.primary, 12)
                setTextColor(p.onPrimary)
                setOnClickListener {
                    closeSettingsPanel()
                    mapFragment()?.openObdDiagnostics()
                }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            obdCard.addView(obdBtnRow)
            val initTempC = AppConfig.getObdOverheatTempC(ctx)
            val overheatTv = TextView(ctx).apply {
                text = "Coolant Overheat Alarm: ${initTempC}°C"
                textSize = AppConfig.sp(ctx, 12f)
                setTextColor(p.textPrimary)
                typeface = tfBold
                setPadding(0, 8, 0, 2)
            }
            obdCard.addView(overheatTv)
            obdCard.addView(SeekBar(ctx).apply {
                max = 20 // 95..115 C
                progress = (initTempC - 95).coerceIn(0, 20)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, prog: Int, f: Boolean) {
                        val c = 95 + prog
                        AppConfig.setObdOverheatTempC(ctx, c)
                        overheatTv.text = "Coolant Overheat Alarm: ${c}°C"
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            })

            val guidanceCard = addCard(rightPane, "Guidance & Speed Warning")
            addToggle(guidanceCard, "Turn-by-Turn Voice Guidance (TTS)", AppConfig.isVoiceNavEnabled(ctx)) {
                AppConfig.setVoiceNavEnabled(ctx, it)
            }
            addToggle(guidanceCard, "Green Nav Banner at Bottom (OFF = Top)", AppConfig.isNavBannerAtBottom(ctx)) {
                AppConfig.setNavBannerAtBottom(ctx, it)
                applyGlobalAppearance()
            }


            fun formatLimit(v: Int): String = when {
                v < 0 -> "Auto (Live Road Limit)"
                v == 0 -> "OFF"
                else -> "$v km/h (Manual)"
            }
            val curLimit = AppConfig.getSpeedLimitKmh(ctx)
            val limitTv = TextView(ctx).apply {
                text = "Speed Limit Alert: ${formatLimit(curLimit)}"
                textSize = AppConfig.sp(ctx, 12.5f)
                setTextColor(p.textPrimary)
                typeface = tfBold
                setPadding(0, 8, 0, 2)
            }
            guidanceCard.addView(limitTv)
            guidanceCard.addView(SeekBar(ctx).apply {
                max = 11
                progress = when {
                    curLimit < 0 -> 0
                    curLimit == 0 -> 1
                    else -> ((curLimit - 40) / 10 + 2).coerceIn(2, 11)
                }
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, prog: Int, f: Boolean) {
                        val v = when (prog) {
                            0 -> -1
                            1 -> 0
                            else -> 40 + (prog - 2) * 10
                        }
                        AppConfig.setSpeedLimitKmh(ctx, v)
                        limitTv.text = "Speed Limit Alert: ${formatLimit(v)}"
                        applyGlobalAppearance()
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            })

            val trafficZoomCard = addCard(rightPane, "Live Traffic & Speed Auto Zoom-Out")

            val initRefSec = AppConfig.getTrafficRefreshSec(ctx)
            val trafficRefTv = TextView(ctx).apply {
                text = "Traffic Refresh Interval: ${initRefSec}s"
                textSize = AppConfig.sp(ctx, 12.5f)
                setTextColor(p.textPrimary)
                typeface = tfBold
                setPadding(0, 4, 0, 2)
            }
            trafficZoomCard.addView(trafficRefTv)
            trafficZoomCard.addView(SeekBar(ctx).apply {
                max = 22 // 10s .. 120s in 5s steps
                progress = ((initRefSec - 10) / 5).coerceIn(0, 22)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, prog: Int, fromUser: Boolean) {
                        val sec = (10 + prog * 5).coerceIn(10, 120)
                        AppConfig.setTrafficRefreshSec(ctx, sec)
                        trafficRefTv.text = "Traffic Refresh Interval: ${sec}s"
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            })

            val initZoomInt = AppConfig.getSpeedZoomIntensity(ctx)
            val zoomIntTv = TextView(ctx).apply {
                text = if (initZoomInt <= 0.05f) "Speed Auto Zoom-Out: OFF" else "Speed Auto Zoom-Out: ${String.format(java.util.Locale.US, "%.1f", initZoomInt)}x max"
                textSize = AppConfig.sp(ctx, 12.5f)
                setTextColor(p.textPrimary)
                typeface = tfBold
                setPadding(0, AppConfig.dp(ctx, 8, false), 0, 2)
            }
            trafficZoomCard.addView(zoomIntTv)
            trafficZoomCard.addView(SeekBar(ctx).apply {
                max = 30 // 0.0 .. 3.0 in 0.1 steps
                progress = (initZoomInt * 10f).toInt().coerceIn(0, 30)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, prog: Int, fromUser: Boolean) {
                        val v = (prog / 10f).coerceIn(0f, 3.0f)
                        AppConfig.setSpeedZoomIntensity(ctx, v)
                        zoomIntTv.text = if (v <= 0.05f) "Speed Auto Zoom-Out: OFF" else "Speed Auto Zoom-Out: ${String.format(java.util.Locale.US, "%.1f", v)}x max"
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            })

            val initMaxKmh = AppConfig.getSpeedZoomMaxKmh(ctx)
            val zoomRangeTv = TextView(ctx).apply {
                text = "Max Zoom-Out Speed Range: 15 – ${initMaxKmh} km/h"
                textSize = AppConfig.sp(ctx, 12.5f)
                setTextColor(p.textPrimary)
                typeface = tfBold
                setPadding(0, AppConfig.dp(ctx, 8, false), 0, 2)
            }
            trafficZoomCard.addView(zoomRangeTv)
            trafficZoomCard.addView(SeekBar(ctx).apply {
                max = 9 // 50 .. 140 km/h in 10 km/h steps
                progress = ((initMaxKmh - 50) / 10).coerceIn(0, 9)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, prog: Int, fromUser: Boolean) {
                        val kmh = (50 + prog * 10).coerceIn(50, 140)
                        AppConfig.setSpeedZoomMaxKmh(ctx, kmh)
                        zoomRangeTv.text = "Max Zoom-Out Speed Range: 15 – ${kmh} km/h"
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            })

            val navEngineCard = addCard(rightPane, "Map & Navigation Engine")
            navEngineCard.addView(TextView(ctx).apply {
                text = "Google Maps Vault: AES-256-GCM Encrypted ✓ (Switch between Google, Ola, or Free OSM anytime)"
                textSize = 11.5f
                setTextColor(p.textSecondary)
                setPadding(0, 0, 0, 8)
            })
            val provRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val providers = listOf("Google API" to "google", "Ola Maps" to "ola", "Free OSM" to "osm")
            val curProv = AppConfig.getNavApiProvider(ctx)
            providers.forEachIndexed { idx, (label, id) ->
                val sel = curProv == id
                val b = Button(ctx).apply {
                    text = label
                    isAllCaps = false
                    typeface = tfBold
                    background = AppConfig.roundedBg(ctx, if (sel) p.primary else p.surface, 12, if (sel) 0 else p.outline)
                    setTextColor(if (sel) p.onPrimary else p.textPrimary)
                    setOnClickListener {
                        AppConfig.setNavApiProvider(ctx, id)
                        applyGlobalAppearance(rebuildSettings = true)
                    }
                }
                provRow.addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = if (idx < 2) 6 else 0 })
            }
            navEngineCard.addView(provRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 8 })
            addToggle(navEngineCard, "⚡ Lite 60 FPS Native Map (Zero WebView Lag)", AppConfig.isLiteNavMapEnabled(ctx)) { on ->
                AppConfig.setLiteNavMapEnabled(ctx, on)
                mapFragment()?.applyMapRenderMode()
            }

            val gpsCard = addCard(rightPane, "iPhone NMEA GPS Bridge")
            gpsCard.addView(TextView(ctx).apply {
                text = "iPhone GPS2IP NMEA bridge (port 11123) overrides headunit GPS when enabled."
                textSize = 11.5f
                setTextColor(p.textSecondary)
                setPadding(0, 0, 0, 6)
            })
            addToggle(gpsCard, "iPhone / Phone NMEA GPS Bridge", AppConfig.isHotspotGpsEnabled(ctx)) { on ->
                AppConfig.setHotspotGpsEnabled(ctx, on)
                mapFragment()?.restartAutoLocationEngine()
            }

        }

        // ---- TAB 2: APPEARANCE ----
        fun renderAppearanceTab() {
            val themeCard = addCard(rightPane, "Theme Mode")
            val modeRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            ThemeMode.entries.forEach { mode ->
                val sel = AppConfig.getThemeMode(ctx) == mode
                val b = Button(ctx).apply {
                    text = mode.label
                    isAllCaps = false
                    typeface = tfBold
                    background = AppConfig.roundedBg(ctx, if (sel) p.primary else p.surface, 12, if (sel) 0 else p.outline)
                    setTextColor(if (sel) p.onPrimary else p.textPrimary)
                    setOnClickListener {
                        AppConfig.setThemeMode(ctx, mode)
                        applyGlobalAppearance(rebuildSettings = true)
                    }
                }
                modeRow.addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = 6 })
            }
            themeCard.addView(modeRow)
            addToggle(
                themeCard,
                "Auto Night Mode & Car Headlights on ILL Wire",
                AppConfig.isHeadlightAutoNightEnabled(ctx)
            ) { on ->
                AppConfig.setHeadlightAutoNightEnabled(ctx, on)
                applyGlobalAppearance()
            }

            // UI Design Theme Styles (Vektor Minimal, Android Material, Windows 8 Metro, iOS Liquid Glass, OEM Sport)
            val styleCard = addCard(rightPane, "UI Theme Style")
            val curStyle = AppConfig.getUiStyle(ctx)
            UiStyle.entries.chunked(2).forEach { rowStyles ->
                val sRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                rowStyles.forEach { st ->
                    val sel = st == curStyle
                    val tile = LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                        background = if (sel) AppConfig.roundedBg(ctx, p.primary, 12) else AppConfig.floatingSurfaceBg(ctx, p, 12)
                        val padH = AppConfig.dp(ctx, 10, false)
                        val padV = AppConfig.dp(ctx, 8, false)
                        setPadding(padH, padV, padH, padV)
                        setOnClickListener {
                            AppConfig.setUiStyle(ctx, st)
                            applyGlobalAppearance(rebuildSettings = true)
                        }
                    }
                    tile.addView(TextView(ctx).apply {
                        text = st.label
                        textSize = AppConfig.sp(ctx, 12f)
                        typeface = tfBold
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(if (sel) p.onPrimary else p.textPrimary)
                    })
                    tile.addView(TextView(ctx).apply {
                        text = st.tagline
                        textSize = AppConfig.sp(ctx, 10f)
                        typeface = tf
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(if (sel) p.onPrimary else p.textSecondary)
                        alpha = if (sel) 0.88f else 1f
                    })
                    sRow.addView(tile, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(3, 3, 3, 3) })
                }
                if (rowStyles.size == 1) {
                    sRow.addView(View(ctx), LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(3, 3, 3, 3) })
                }
                styleCard.addView(sRow)
            }

            // Icon Family Presets (unified icon language across entire app)
            val iconFamCard = addCard(rightPane, "Icon Family")
            val curFam = AppConfig.getIconFamily(ctx)
            IconFamily.entries.chunked(2).forEach { rowFams ->
                val fRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                rowFams.forEach { fam ->
                    val sel = fam == curFam
                    val tile = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        background = if (sel) AppConfig.roundedBg(ctx, p.primary, 12) else AppConfig.floatingSurfaceBg(ctx, p, 12)
                        val padH = AppConfig.dp(ctx, 9, false)
                        val padV = AppConfig.dp(ctx, 8, false)
                        setPadding(padH, padV, padH, padV)
                        setOnClickListener {
                            AppConfig.setIconFamily(ctx, fam)
                            applyGlobalAppearance(rebuildSettings = true)
                        }
                    }
                    val prevIcon = ImageView(ctx).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        setImageDrawable(VektorIcons.drawableForFamily(R.drawable.ic_gps, fam))
                        setColorFilter(if (sel) p.onPrimary else p.textPrimary)
                    }
                    val txtCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                    txtCol.addView(TextView(ctx).apply {
                        text = fam.label
                        textSize = AppConfig.sp(ctx, 11.5f)
                        typeface = tfBold
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(if (sel) p.onPrimary else p.textPrimary)
                    })
                    txtCol.addView(TextView(ctx).apply {
                        text = fam.tagline
                        textSize = AppConfig.sp(ctx, 9.5f)
                        typeface = tf
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(if (sel) p.onPrimary else p.textSecondary)
                        alpha = if (sel) 0.88f else 1f
                    })
                    val icoSz = AppConfig.dp(ctx, 20, false)
                    tile.addView(prevIcon, LinearLayout.LayoutParams(icoSz, icoSz).apply { marginEnd = AppConfig.dp(ctx, 8, false) })
                    tile.addView(txtCol, LinearLayout.LayoutParams(0, -2, 1f))
                    fRow.addView(tile, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(3, 3, 3, 3) })
                }
                if (rowFams.size == 1) {
                    fRow.addView(View(ctx), LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(3, 3, 3, 3) })
                }
                iconFamCard.addView(fRow)
            }

            // UI Accent Colors (8 curated automotive accent swatches)
            val paletteCard = addCard(rightPane, "UI Accent Color")
            val curPal = AppConfig.getColorPalette(ctx)
            ColorPalette.entries.chunked(2).forEach { rowItems ->
                val pRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                rowItems.forEach { pal ->
                    val sel = pal == curPal
                    val chip = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        background = AppConfig.roundedBg(
                            ctx,
                            if (sel) p.primary else p.surface,
                            12,
                            if (sel) 0 else p.outline
                        )
                        val cp = AppConfig.dp(ctx, 8, false)
                        setPadding(cp, cp, cp, cp)
                        setOnClickListener {
                            AppConfig.setColorPalette(ctx, pal)
                            applyGlobalAppearance(rebuildSettings = true)
                        }
                    }
                    val dotSz = AppConfig.dp(ctx, 14, false)
                    val dot = View(ctx).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(pal.swatchHex)
                            setStroke(AppConfig.dp(ctx, 1, false), if (sel) p.onPrimary else p.outline)
                        }
                    }
                    val lbl = TextView(ctx).apply {
                        text = pal.label
                        textSize = 11.5f
                        typeface = tfBold
                        maxLines = 1
                        setTextColor(if (sel) p.onPrimary else p.textPrimary)
                    }
                    chip.addView(dot, LinearLayout.LayoutParams(dotSz, dotSz).apply { marginEnd = AppConfig.dp(ctx, 7, false) })
                    chip.addView(lbl, LinearLayout.LayoutParams(0, -2, 1f))
                    pRow.addView(chip, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(3, 3, 3, 3) })
                }
                paletteCard.addView(pRow)
            }

            val dockCard = addCard(rightPane, "Layout & Animations")
            addToggle(dockCard, "Auto-Hide Left Dock", AppConfig.isDockAutoHide(ctx)) { checked ->
                AppConfig.setDockAutoHide(ctx, checked)
                if (!checked) showDock() else resetDockTimer()
            }
            addToggle(dockCard, "Smooth Animations", AppConfig.isSmoothAnimations(ctx)) {
                AppConfig.setSmoothAnimations(ctx, it)
            }
            addToggle(dockCard, "Real-Time Panel Resize (Live Scaling)", AppConfig.isRealtimePanelResize(ctx)) {
                AppConfig.setRealtimePanelResize(ctx, it)
                Toast.makeText(ctx, if (it) "Live Panel Scaling: ON" else "Fast Placeholder Resize: ON", Toast.LENGTH_SHORT).show()
            }
            val initSwipeMs = AppConfig.getSwipeAnimDurationMs(ctx).toInt()
            fun swipeSpeedTag(ms: Int): String = when {
                ms <= 280 -> "Fast"
                ms <= 520 -> "Smooth"
                else -> "Slow"
            }
            val swipeAnimTv = TextView(ctx).apply {
                text = "Swipe Collapse Speed: ${initSwipeMs} ms (${swipeSpeedTag(initSwipeMs)})"
                textSize = AppConfig.sp(ctx, 12.5f)
                setTextColor(p.textPrimary)
                typeface = tfBold
                setPadding(0, AppConfig.dp(ctx, 8, false), 0, 2)
            }
            dockCard.addView(swipeAnimTv)
            dockCard.addView(SeekBar(ctx).apply {
                max = 67 // 180ms .. 850ms in 10ms steps
                progress = ((initSwipeMs - 180) / 10).coerceIn(0, 67)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, prog: Int, fromUser: Boolean) {
                        val ms = (180 + prog * 10).coerceIn(180, 850)
                        AppConfig.setSwipeAnimDurationMs(ctx, ms)
                        swipeAnimTv.text = "Swipe Collapse Speed: ${ms} ms (${swipeSpeedTag(ms)})"
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            })

            val simpleCard = addCard(rightPane, "Apple CarPlay Clean Mode")
            fun addSimpleToggle(title: String, hint: String, initVal: Boolean, onChange: (Boolean) -> Unit) {
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, AppConfig.dp(ctx, 4, false), 0, AppConfig.dp(ctx, 4, false))
                }
                val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                col.addView(TextView(ctx).apply {
                    text = title
                    textSize = AppConfig.sp(ctx, 13f)
                    typeface = tfBold
                    setTextColor(p.textPrimary)
                })
                col.addView(TextView(ctx).apply {
                    text = hint
                    textSize = AppConfig.sp(ctx, 11f)
                    typeface = tf
                    setTextColor(p.textSecondary)
                })
                row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(Switch(ctx).apply {
                    isChecked = initVal
                    setOnCheckedChangeListener { _, checked -> onChange(checked) }
                })
                simpleCard.addView(row)
            }
            addSimpleToggle(
                "Simplified Map Panel",
                "CarPlay-clean map: hides telemetry bar & collapses side tools behind •••",
                AppConfig.isCarPlaySimpleMap(ctx)
            ) { on ->
                AppConfig.setCarPlaySimpleMap(ctx, on)
                (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)?.applyAppearance()
            }
            addSimpleToggle(
                "Simplified Media Panel",
                "CarPlay-clean music & video: hides extra shelf pills for spacious layout",
                AppConfig.isCarPlaySimpleMedia(ctx)
            ) { on ->
                AppConfig.setCarPlaySimpleMedia(ctx, on)
                (supportFragmentManager.findFragmentByTag("MEDIA") as? MediaHubFragment)?.applyAppearance()
            }
            addSimpleToggle(
                "Traffic Delay Pill",
                "Show yellow traffic delay banner above turn-by-turn card (OFF by default)",
                AppConfig.isTrafficDelayPillEnabled(ctx)
            ) { on ->
                AppConfig.setTrafficDelayPillEnabled(ctx, on)
                (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)?.applyAppearance()
            }

            val scaleCard = addCard(rightPane, "Display Sizing")
            fun addSlider(labelInit: String, maxVal: Int, initProg: Int, onProg: (Int, TextView) -> Unit) {
                val tv = TextView(ctx).apply {
                    text = labelInit
                    textSize = AppConfig.sp(ctx, 12.5f)
                    setTextColor(p.textPrimary)
                    typeface = tfBold
                    setPadding(0, 6, 0, 0)
                }
                scaleCard.addView(tv)
                scaleCard.addView(SeekBar(ctx).apply {
                    max = maxVal
                    progress = initProg
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(s: SeekBar?, prog: Int, f: Boolean) {
                            onProg(prog, tv)
                        }
                        override fun onStartTrackingTouch(s: SeekBar?) {}
                        override fun onStopTrackingTouch(s: SeekBar?) {}
                    })
                })
            }

            addSlider("UI Scale: ${(AppConfig.getUiScale(ctx) * 100).toInt()}%", 80, ((AppConfig.getUiScale(ctx) - 0.75f) * 100).toInt().coerceIn(0, 80)) { prog, tv ->
                val v = 0.75f + (prog / 100f)
                AppConfig.setUiScale(ctx, v)
                tv.text = "UI Scale: ${(v * 100).toInt()}%"
                applyGlobalAppearance()
            }
            addSlider("Icon Size: ${(AppConfig.getIconScale(ctx) * 100).toInt()}%", 80, ((AppConfig.getIconScale(ctx) - 0.75f) * 100).toInt().coerceIn(0, 80)) { prog, tv ->
                val v = 0.75f + (prog / 100f)
                AppConfig.setIconScale(ctx, v)
                tv.text = "Icon Size: ${(v * 100).toInt()}%"
                applyGlobalAppearance()
            }
            addSlider("Text Size: ${(AppConfig.getFontScale(ctx) * 100).toInt()}%", 85, ((AppConfig.getFontScale(ctx) - 0.75f) * 100).toInt().coerceIn(0, 85)) { prog, tv ->
                val v = 0.75f + (prog / 100f)
                AppConfig.setFontScale(ctx, v)
                tv.text = "Text Size: ${(v * 100).toInt()}%"
                applyGlobalAppearance()
            }
            val weightNames = arrayOf("Regular", "Medium", "Bold")
            addSlider("Font Thickness: ${weightNames[AppConfig.getFontWeightLevel(ctx)]}", 2, AppConfig.getFontWeightLevel(ctx)) { prog, tv ->
                AppConfig.setFontWeightLevel(ctx, prog)
                tv.text = "Font Thickness: ${weightNames[prog]}"
                applyGlobalAppearance()
            }
            addSlider("Split Divider Gap: ${AppConfig.getDividerWidthDp(ctx)}dp", 32, AppConfig.getDividerWidthDp(ctx) - 8) { prog, tv ->
                val dpVal = 8 + prog
                AppConfig.setDividerWidthDp(ctx, dpVal)
                tv.text = "Split Divider Gap: ${dpVal}dp"
                applyGlobalAppearance()
            }
            addSlider("Left Dock Width: ${AppConfig.getDockWidthDp(ctx)}dp", 48, AppConfig.getDockWidthDp(ctx) - 48) { prog, tv ->
                val dpVal = (48 + prog).coerceIn(48, 96)
                AppConfig.setDockWidthDp(ctx, dpVal)
                tv.text = "Left Dock Width: ${dpVal}dp"
                applyGlobalAppearance()
            }
        }

        // ---- TAB 3: MEDIA & SYSTEM ----
        fun renderMediaSystemTab() {
            val musicFilterCard = addCard(rightPane, "Music & Audio Filters")
            addToggle(
                musicFilterCard,
                "Block AI-Generated Songs (Suno / Udio / AI Covers)",
                AppConfig.isBlockAiMusicEnabled(ctx)
            ) { on ->
                AppConfig.setBlockAiMusicEnabled(ctx, on)
                mediaFragment()?.onAiMusicFilterChanged()
                Toast.makeText(
                    ctx,
                    if (on) "AI Music Blocker ON" else "AI Music Blocker OFF",
                    Toast.LENGTH_SHORT
                ).show()
            }
            musicFilterCard.addView(TextView(ctx).apply {
                text = "Filters Suno, Udio, AI voice clones & synthetic tracks across Music feed, search, radio & playlists."
                textSize = 11.5f
                setTextColor(p.textSecondary)
                setPadding(0, 2, 0, 6)
            })
            addToggle(
                musicFilterCard,
                "Auto-Play Music / Media on Launch",
                AppConfig.isAutoResumeEnabled(ctx)
            ) { on ->
                AppConfig.setAutoResumeEnabled(ctx, on)
                Toast.makeText(
                    ctx,
                    if (on) "Auto-Resume on Launch: ON" else "Auto-Resume on Launch: OFF",
                    Toast.LENGTH_SHORT
                ).show()
            }
            addToggle(
                musicFilterCard,
                "Auto Video Quality by Network (Wi-Fi / Hotspot)",
                AppConfig.isAutoVideoQualityByNetwork(ctx)
            ) { on ->
                AppConfig.setAutoVideoQualityByNetwork(ctx, on)
                Toast.makeText(
                    ctx,
                    if (on) "Adaptive Network Video Quality: ON" else "Adaptive Network Video Quality: OFF",
                    Toast.LENGTH_SHORT
                ).show()
            }

            val zlinkCard = addCard(rightPane, "Headunit Apps & Zlink")
            val zlinkPkgs = AppConfig.findInstalledZlinkPackages(ctx)
            val zlinkStatusTv = TextView(ctx).apply {
                text = if (zlinkPkgs.isEmpty()) {
                    "Zlink package not detected on this device (hiding rule still active if installed)."
                } else {
                    "Detected: ${zlinkPkgs.joinToString(", ")}"
                }
                textSize = 11.5f
                setTextColor(p.textSecondary)
                setPadding(0, 0, 0, 6)
            }
            zlinkCard.addView(zlinkStatusTv)
            addToggle(
                zlinkCard,
                "Disable & Hide Zlink (CarPlay / Android Auto)",
                AppConfig.isZlinkDisabled(ctx)
            ) { on ->
                AppConfig.setZlinkDisabled(ctx, on)
                val (pkgs, sysOk) = AppConfig.applyZlinkDisableState(ctx, on)
                val msg = when {
                    pkgs.isEmpty() -> if (on) "Zlink hidden from Apps drawer" else "Zlink enabled in Apps drawer"
                    sysOk -> if (on) "Zlink disabled & stopped!" else "Zlink re-enabled!"
                    on -> "Zlink hidden in Vektor. Tap 'Zlink App Info' below to disable system auto-launch."
                    else -> "Zlink unhidden in Vektor."
                }
                Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
            }
            val headunitBtnRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 4, 0, 0)
            }
            val btnOpenDrawer = Button(ctx).apply {
                text = "All Apps"
                isAllCaps = false
                typeface = tfBold
                background = AppConfig.roundedBg(ctx, p.primary, 12)
                setTextColor(p.onPrimary)
                setOnClickListener {
                    closeSettingsPanel()
                    showAppDrawerDialog()
                }
            }
            val btnAndroidSettings = Button(ctx).apply {
                text = "Android Settings"
                isAllCaps = false
                typeface = tfBold
                background = AppConfig.roundedBg(ctx, p.surface, 12, p.outline)
                setTextColor(p.textPrimary)
                setOnClickListener {
                    try {
                        startActivity(Intent(android.provider.Settings.ACTION_SETTINGS))
                    } catch (_: Exception) {}
                }
            }
            headunitBtnRow.addView(btnOpenDrawer, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = 6 })
            headunitBtnRow.addView(btnAndroidSettings, LinearLayout.LayoutParams(0, -2, 1f))
            if (zlinkPkgs.isNotEmpty()) {
                val btnZlinkInfo = Button(ctx).apply {
                    text = "Zlink App Info"
                    isAllCaps = false
                    typeface = tfBold
                    background = AppConfig.roundedBg(ctx, p.surface, 12, p.outline)
                    setTextColor(p.textPrimary)
                    setOnClickListener {
                        try {
                            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = Uri.parse("package:${zlinkPkgs.first()}")
                            })
                        } catch (_: Exception) {}
                    }
                }
                headunitBtnRow.addView(btnZlinkInfo, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = 6 })
            }
            zlinkCard.addView(headunitBtnRow)

            val kinoCard = addCard(rightPane, "Kino Movie Library")
            val kinoInput = EditText(ctx).apply {
                setText(AppConfig.getKinoAlbumUrl(ctx))
                setTextColor(p.textPrimary)
                background = AppConfig.roundedBg(ctx, p.surface, 12, p.outline)
                setPadding(14, 10, 14, 10)
                isSingleLine = true
                textSize = 12.5f
            }
            kinoInputRef = kinoInput
            activeSettingsKinoInput = kinoInput
            kinoCard.addView(kinoInput, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 8 })

            val kinoBtnRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val btnSaveKino = Button(ctx).apply {
                text = "Save & Reload"
                isAllCaps = false
                typeface = tfBold
                background = AppConfig.roundedBg(ctx, p.primary, 12)
                setTextColor(p.onPrimary)
                setOnClickListener {
                    AppConfig.setKinoAlbumUrl(ctx, kinoInput.text.toString())
                    mediaFragment()?.reloadKinoFromConfig()
                    Toast.makeText(ctx, "Kino library reloading...", Toast.LENGTH_SHORT).show()
                }
            }
            val btnClearKino = Button(ctx).apply {
                text = "Clear Cache"
                isAllCaps = false
                typeface = tfBold
                background = AppConfig.roundedBg(ctx, p.surface, 12, p.outline)
                setTextColor(p.textPrimary)
                setOnClickListener {
                    mediaFragment()?.clearKinoCacheAndReload()
                    Toast.makeText(ctx, "Kino cache cleared!", Toast.LENGTH_SHORT).show()
                }
            }
            kinoBtnRow.addView(btnSaveKino, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = 8 })
            kinoBtnRow.addView(btnClearKino, LinearLayout.LayoutParams(-2, -2))
            kinoCard.addView(kinoBtnRow)

            // Google Account + microG Status (Live-Verified YouTube & Music Session)
            val authCard = addCard(rightPane, "Google Account & microG (YouTube & Music)")
            val hasCookieAuth = AppConfig.hasYouTubeCookieAuth(ctx)
            val isVerified = AppConfig.isGoogleAuthVerified(ctx)
            val loggedIn = AppConfig.isGoogleLoggedIn(ctx)
            val accName = AppConfig.getGoogleAccountName(ctx)
            val microG = GoogleAuthManager.detectMicroG(ctx)
            authCard.addView(TextView(ctx).apply {
                val mgSuffix = if (microG.installed && microG.isMicroG) " • ${microG.label}" else ""
                text = when {
                    isVerified -> "Linked & Verified: ${accName.ifBlank { "Google Account" }}$mgSuffix"
                    hasCookieAuth -> "Not linked (YouTube session expired/incomplete) • Tap Sign in Again"
                    else -> "Not signed in (Guest mode)$mgSuffix • Sign in for your Videos, Watch Later & Playlists"
                }
                textSize = 12f
                setTextColor(
                    when {
                        isVerified -> 0xFF22C55E.toInt()
                        hasCookieAuth -> 0xFFF59E0B.toInt()
                        else -> p.textSecondary
                    }
                )
                setPadding(0, 0, 0, 8)
            })
            val authBtnRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val btnLogin = Button(ctx).apply {
                text = when {
                    isVerified -> "Switch Account"
                    hasCookieAuth -> "Sign in Again"
                    else -> "Sign in with Google"
                }
                isAllCaps = false
                typeface = tfBold
                background = AppConfig.roundedBg(ctx, p.primary, 12)
                setTextColor(p.onPrimary)
                setOnClickListener {
                    closeSettingsPanel()
                    requestGoogleAccountLogin(forceSwitch = true)
                }
            }
            authBtnRow.addView(btnLogin, LinearLayout.LayoutParams(0, -2, 1f))
            if (microG.installed && microG.isMicroG) {
                val btnMicroG = Button(ctx).apply {
                    text = "microG"
                    isAllCaps = false
                    typeface = tfBold
                    background = AppConfig.roundedBg(ctx, p.surface, 12, p.outline)
                    setTextColor(p.textPrimary)
                    setOnClickListener {
                        if (!GoogleAuthManager.openMicroGSettings(ctx)) {
                            Toast.makeText(ctx, "Could not open ${microG.label}", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                authBtnRow.addView(btnMicroG, LinearLayout.LayoutParams(-2, -2).apply { marginStart = 6 })
            }
            if (loggedIn) {
                val btnSignOut = Button(ctx).apply {
                    text = "Sign Out"
                    isAllCaps = false
                    typeface = tfBold
                    background = AppConfig.roundedBg(ctx, p.surface, 12, p.outline)
                    setTextColor(p.textPrimary)
                    setOnClickListener {
                        GoogleAuthManager.signOutAll(ctx)
                        mediaFragment()?.onGoogleLoginUpdated()
                        Toast.makeText(ctx, "Signed out", Toast.LENGTH_SHORT).show()
                        showSettingsDialog(3)
                    }
                }
                authBtnRow.addView(btnSignOut, LinearLayout.LayoutParams(-2, -2).apply { marginStart = 6 })
            }
            authCard.addView(authBtnRow)

            // OTA Updates Card with What's New Changelog (Before & During Update)
            val otaCard = addCard(rightPane, "Vektor OTA Updates (v${AppConfig.APP_VERSION})")
            val updateStatus = TextView(ctx).apply {
                text = "GitHub: ${AppConfig.GITHUB_REPO}"
                textSize = AppConfig.sp(ctx, 11.5f)
                setTextColor(p.textSecondary)
                setPadding(0, 0, 0, AppConfig.dp(ctx, 6, false))
            }
            val changelogHeader = TextView(ctx).apply {
                text = "What's New in v${AppConfig.APP_VERSION}"
                textSize = AppConfig.sp(ctx, 12f)
                typeface = tfBold
                setTextColor(p.primary)
                setPadding(0, 0, 0, AppConfig.dp(ctx, 4, false))
            }
            val changelogTv = TextView(ctx).apply {
                text = AppConfig.CURRENT_CHANGELOG
                textSize = AppConfig.sp(ctx, 11.5f)
                setTextColor(p.textPrimary)
                setLineSpacing(2f, 1.12f)
            }
            val changelogScroll = ScrollView(ctx).apply {
                background = AppConfig.roundedBg(ctx, p.surface, 12, p.outline)
                val pad = AppConfig.dp(ctx, 10, false)
                setPadding(pad, pad, pad, pad)
                addView(changelogTv, ViewGroup.LayoutParams(-1, -2))
            }
            val updateProgress = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                visibility = View.GONE
            }
            var pendingRelease: ReleaseInfo? = latestAvailableRelease
            var downloadingUpdate = false
            val initRel = pendingRelease
            if (initRel != null) {
                updateStatus.text = "Update ready: v${initRel.version} — review changelog below before installing."
                changelogHeader.text = "What's New in v${initRel.version} (New Update)"
                changelogTv.text = OtaUpdater.formatReleaseNotes(initRel.notes, initRel.version)
            }
            val btnCheckUpdate = Button(ctx).apply {
                text = if (initRel != null) "Download & Install v${initRel.version}" else "Check for Updates"
                isAllCaps = false
                typeface = tfBold
                background = AppConfig.roundedBg(
                    ctx,
                    if (initRel != null) p.primary else p.surface,
                    12,
                    if (initRel != null) 0 else p.outline
                )
                setTextColor(if (initRel != null) p.onPrimary else p.textPrimary)
            }
            btnCheckUpdate.setOnClickListener {
                if (downloadingUpdate) return@setOnClickListener
                val readyRel = pendingRelease
                if (readyRel != null) {
                    downloadingUpdate = true
                    btnCheckUpdate.isEnabled = false
                    btnCheckUpdate.text = "Downloading v${readyRel.version}..."
                    updateStatus.text = "Downloading v${readyRel.version} (0%)..."
                    updateProgress.progress = 0
                    updateProgress.visibility = View.VISIBLE
                    lifecycleScope.launch {
                        try {
                            val apk = OtaUpdater.downloadApk(ctx, readyRel.apkUrl) { pct ->
                                runOnUiThread {
                                    updateProgress.progress = pct
                                    updateStatus.text = "Downloading v${readyRel.version} ($pct%)..."
                                }
                            }
                            updateStatus.text = "Downloaded v${readyRel.version}. Opening installer..."
                            btnCheckUpdate.text = "Install v${readyRel.version}"
                            btnCheckUpdate.isEnabled = true
                            downloadingUpdate = false
                            OtaUpdater.installApk(ctx, apk)
                        } catch (e: Exception) {
                            downloadingUpdate = false
                            btnCheckUpdate.isEnabled = true
                            btnCheckUpdate.text = "Retry Download v${readyRel.version}"
                            updateStatus.text = "Download error: ${e.localizedMessage}"
                        }
                    }
                    return@setOnClickListener
                }

                updateStatus.text = "Checking GitHub Releases..."
                btnCheckUpdate.isEnabled = false
                lifecycleScope.launch {
                    try {
                        val rel = OtaUpdater.checkLatest()
                        btnCheckUpdate.isEnabled = true
                        if (rel == null) {
                            updateStatus.text = "No release found yet."
                            return@launch
                        }
                        if (!OtaUpdater.isNewer(rel.version)) {
                            updateStatus.text = "Up to date (v${AppConfig.APP_VERSION})"
                            changelogHeader.text = "What's New in v${AppConfig.APP_VERSION}"
                            changelogTv.text = if (rel.notes.isNotBlank()) {
                                OtaUpdater.formatReleaseNotes(rel.notes, rel.version)
                            } else {
                                AppConfig.CURRENT_CHANGELOG
                            }
                            return@launch
                        }
                        pendingRelease = rel
                        latestAvailableRelease = rel
                        btnDockUpdate.isVisible = true
                        updateStatus.text = "Update ready: v${rel.version} — review changelog below before installing."
                        changelogHeader.text = "What's New in v${rel.version} (New Update)"
                        changelogTv.text = OtaUpdater.formatReleaseNotes(rel.notes, rel.version)
                        changelogScroll.scrollTo(0, 0)
                        btnCheckUpdate.text = "Download & Install v${rel.version}"
                        btnCheckUpdate.background = AppConfig.roundedBg(ctx, p.primary, 12)
                        btnCheckUpdate.setTextColor(p.onPrimary)
                    } catch (e: Exception) {
                        btnCheckUpdate.isEnabled = true
                        updateStatus.text = "Update error: ${e.localizedMessage}"
                    }
                }
            }
            otaCard.addView(updateStatus)
            otaCard.addView(changelogHeader)
            otaCard.addView(changelogScroll, LinearLayout.LayoutParams(-1, AppConfig.dp(ctx, 130, false)).apply {
                bottomMargin = AppConfig.dp(ctx, 8, false)
            })
            otaCard.addView(updateProgress, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = AppConfig.dp(ctx, 6, false)
            })
            otaCard.addView(btnCheckUpdate, LinearLayout.LayoutParams(-1, -2))
        }

        val tabLabels = listOf("Appearance", "Navigation", "Vehicle", "Media & App")
        val tabBtns = mutableListOf<Button>()

        fun selectTab(idx: Int) {
            selectedTab = idx
            lastSettingsCategory = idx
            tabBtns.forEachIndexed { i, b ->
                val sel = i == idx
                b.background = AppConfig.roundedBg(ctx, if (sel) p.primary else p.surfaceContainer, 12, if (sel) 0 else p.outline)
                b.setTextColor(if (sel) p.onPrimary else p.textPrimary)
            }
            rightPane.removeAllViews()
            rightScroll.scrollTo(0, 0)
            when (idx) {
                0 -> renderAppearanceTab()
                1 -> renderNavigationTab()
                2 -> renderVehicleTab()
                else -> renderMediaSystemTab()
            }
        }

        tabLabels.forEachIndexed { idx, label ->
            val b = Button(ctx).apply {
                text = label
                isAllCaps = false
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                gravity = Gravity.CENTER
                textSize = AppConfig.sp(ctx, 12f)
                typeface = tfBold
                setPadding(AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 8, false), AppConfig.dp(ctx, 12, false), AppConfig.dp(ctx, 8, false))
                setOnClickListener { selectTab(idx) }
            }
            tabBtns.add(b)
            leftRail.addView(b, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 6, false) })
        }

        selectTab(selectedTab)
        if (preserveScrollY > 0) {
            rightScroll.post { rightScroll.scrollTo(0, preserveScrollY) }
        }

        settingsPanelHost.removeAllViews()
        settingsPanelHost.addView(root, FrameLayout.LayoutParams(-1, -1))
        settingsPanelHost.isVisible = true
        activeSettingsDialogView = root
        refreshDockButtonStyles()
    }

    private var startupOtaChecked = false

    private fun checkOtaOnStartupOnce() {
        if (startupOtaChecked || isFinishing || isDestroyed) return
        startupOtaChecked = true
        lifecycleScope.launch {
            try {
                val rel = OtaUpdater.checkLatest() ?: return@launch
                if (OtaUpdater.isNewer(rel.version) && !isFinishing && !isDestroyed) {
                    latestAvailableRelease = rel
                    btnDockUpdate.isVisible = true
                    Toast.makeText(
                        this@MainActivity,
                        "Vektor v${rel.version} ready — tap Update in left dock",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } catch (_: Exception) {
            }
        }
    }

    fun showQuickCarPicker() {
        if (isFinishing || isDestroyed) return
        val ctx = this
        val p = AppConfig.getPalette(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)
        val dialog = Dialog(ctx)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = AppConfig.surfaceBg(ctx, p, 18)
            val pad = AppConfig.dp(ctx, 14, false)
            setPadding(pad, pad, pad, pad)
        }

        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(4, 0, 4, AppConfig.dp(ctx, 8, false))
        }
        val titleTv = TextView(ctx).apply {
            text = "Choose 3D Car Model"
            textSize = AppConfig.sp(ctx, 17f)
            setTextColor(p.textPrimary)
            typeface = tfBold
        }
        val btnClose = ImageButton(ctx).apply {
            VektorIcons.set(this, R.drawable.ic_close)
            background = AppConfig.roundedBg(ctx, p.surfaceContainer, 18)
            setColorFilter(p.textPrimary)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setOnClickListener { dialog.dismiss() }
        }
        header.addView(titleTv, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(btnClose, LinearLayout.LayoutParams(AppConfig.dp(ctx, 34, false), AppConfig.dp(ctx, 34, false)))
        root.addView(header)

        val preview3D = Car3DPreviewView(ctx).apply {
            background = AppConfig.roundedBg(ctx, 0xFF0B1220.toInt(), 16)
        }
        root.addView(preview3D, LinearLayout.LayoutParams(-1, AppConfig.dp(ctx, 120, false)).apply {
            bottomMargin = AppConfig.dp(ctx, 10, false)
        })

        // Paint color swatches row
        val swatchViews = mutableListOf<Pair<CarPaintColor, TextView>>()
        val swatchScroll = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
        val swatchRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(2, 2, 2, 4)
        }
        fun refreshSwatches() {
            val cur = AppConfig.getCarPaintColor(ctx)
            swatchViews.forEach { (c, v) ->
                val sel = c == cur
                v.background = GradientDrawable().apply {
                    shape = if (c.isStock) GradientDrawable.RECTANGLE else GradientDrawable.OVAL
                    if (c.isStock) cornerRadius = AppConfig.dp(ctx, 16, false).toFloat()
                    setColor(if (c.isStock) (if (sel) p.primary else p.surfaceContainer) else c.hex)
                    setStroke(AppConfig.dp(ctx, if (sel) 3 else 1, false), if (sel) Color.WHITE else p.outline)
                }
                if (c.isStock) v.setTextColor(if (sel) p.onPrimary else p.textPrimary)
                v.scaleX = if (sel) 1.10f else 1.0f
                v.scaleY = if (sel) 1.10f else 1.0f
            }
        }
        val swSz = AppConfig.dp(ctx, 32, false)
        CarPaintColor.entries.forEach { paint ->
            val sw = TextView(ctx).apply {
                contentDescription = paint.label
                gravity = Gravity.CENTER
                if (paint.isStock) {
                    text = "Stock"
                    textSize = 11f
                    typeface = tfBold
                    setPadding(AppConfig.dp(ctx, 10, false), 0, AppConfig.dp(ctx, 10, false), 0)
                }
                setOnClickListener {
                    AppConfig.setCarPaintColor(ctx, paint)
                    refreshSwatches()
                    preview3D.updateVehicle(AppConfig.getCarAvatarStyle(ctx), paint)
                    (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)?.reloadCarAvatar()
                }
            }
            swatchViews.add(paint to sw)
            swatchRow.addView(sw, LinearLayout.LayoutParams(if (paint.isStock) -2 else swSz, swSz).apply {
                marginEnd = AppConfig.dp(ctx, 8, false)
            })
        }
        refreshSwatches()
        swatchScroll.addView(swatchRow)
        root.addView(swatchScroll, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = AppConfig.dp(ctx, 8, false)
        })

        // Scrollable 3-column 3D car grid
        val gridScroll = ScrollView(ctx)
        val gridBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val modelButtons = mutableListOf<Pair<CarAvatarStyle, Button>>()
        fun refreshModelBtns() {
            val cur = AppConfig.getCarAvatarStyle(ctx)
            modelButtons.forEach { (st, btn) ->
                val sel = st == cur
                btn.background = AppConfig.roundedBg(ctx, if (sel) p.primary else p.surfaceContainer, 12)
                btn.setTextColor(if (sel) p.onPrimary else p.textPrimary)
            }
        }
        val btnH = AppConfig.dp(ctx, 38, false)
        CarAvatarStyle.entries.chunked(3).forEach { rowItems ->
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            rowItems.forEach { st ->
                val btn = Button(ctx).apply {
                    text = st.label
                    isAllCaps = false
                    minWidth = 0
                    minimumWidth = 0
                    minHeight = 0
                    minimumHeight = 0
                    textSize = 12f
                    maxLines = 1
                    typeface = tfBold
                    setPadding(6, 4, 6, 4)
                    setOnClickListener {
                        AppConfig.setCarAvatarStyle(ctx, st)
                        refreshModelBtns()
                        preview3D.updateVehicle(st, AppConfig.getCarPaintColor(ctx))
                        (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)?.reloadCarAvatar()
                    }
                }
                modelButtons.add(st to btn)
                row.addView(btn, LinearLayout.LayoutParams(0, btnH, 1f).apply { setMargins(3, 3, 3, 3) })
            }
            repeat(3 - rowItems.size) {
                row.addView(View(ctx), LinearLayout.LayoutParams(0, btnH, 1f).apply { setMargins(3, 3, 3, 3) })
            }
            gridBox.addView(row)
        }
        refreshModelBtns()
        gridScroll.addView(gridBox)
        root.addView(gridScroll, LinearLayout.LayoutParams(-1, 0, 1f))

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.36f)
            setGravity(Gravity.CENTER)
            setLayout((resources.displayMetrics.widthPixels * 0.62).toInt(), (resources.displayMetrics.heightPixels * 0.84).toInt())
        }
        AppConfig.styleDialogWindow(dialog.window)
        dialog.show()
    }

    private fun showUpdateAvailableDialog(rel: ReleaseInfo) {
        val ctx = this
        val p = AppConfig.getPalette(ctx)
        val tf = AppConfig.getTypeface(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)

        val d = Dialog(ctx)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val pad = AppConfig.dp(ctx, 16, false)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = AppConfig.surfaceBg(ctx, p, 22)
            setPadding(pad, pad, pad, pad)
        }
        val titleTv = TextView(ctx).apply {
            text = "Update Available: Vektor v${rel.version}"
            textSize = AppConfig.sp(ctx, 16.5f)
            typeface = tfBold
            setTextColor(p.textPrimary)
        }
        val subTv = TextView(ctx).apply {
            text = "Installed: v${AppConfig.APP_VERSION}  →  New: v${rel.version}"
            textSize = AppConfig.sp(ctx, 12f)
            typeface = tf
            setTextColor(p.textSecondary)
            setPadding(0, AppConfig.dp(ctx, 2, false), 0, AppConfig.dp(ctx, 10, false))
        }
        val notesLabel = TextView(ctx).apply {
            text = "What's New"
            textSize = AppConfig.sp(ctx, 12.5f)
            typeface = tfBold
            setTextColor(p.primary)
            setPadding(0, 0, 0, AppConfig.dp(ctx, 4, false))
        }
        val notesTv = TextView(ctx).apply {
            text = OtaUpdater.formatReleaseNotes(rel.notes, rel.version)
            textSize = AppConfig.sp(ctx, 12.5f)
            typeface = tf
            setTextColor(p.textPrimary)
            setLineSpacing(2f, 1.15f)
        }
        val notesScroll = ScrollView(ctx).apply {
            background = AppConfig.roundedBg(ctx, p.surfaceContainer, 14, p.outline)
            val np = AppConfig.dp(ctx, 12, false)
            setPadding(np, np, np, np)
            addView(notesTv, ViewGroup.LayoutParams(-1, -2))
        }
        val statusTv = TextView(ctx).apply {
            text = ""
            textSize = AppConfig.sp(ctx, 12f)
            typeface = tfBold
            setTextColor(p.primary)
            visibility = View.GONE
            setPadding(0, AppConfig.dp(ctx, 8, false), 0, AppConfig.dp(ctx, 4, false))
        }
        val progress = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }
        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, AppConfig.dp(ctx, 12, false), 0, 0)
        }
        var activeRel = rel
        val btnRefreshUpd = Button(ctx).apply {
            text = "Refresh"
            isAllCaps = false
            typeface = tfBold
            background = AppConfig.roundedBg(ctx, p.surfaceContainer, 12, p.outline)
            setTextColor(p.textPrimary)
            setOnClickListener {
                text = "Checking..."
                isEnabled = false
                lifecycleScope.launch {
                    val fresh = OtaUpdater.checkLatest()
                    isEnabled = true
                    text = "Refresh"
                    if (fresh != null) {
                        activeRel = fresh
                        latestAvailableRelease = fresh
                        titleTv.text = "Update Available: Vektor v${fresh.version}"
                        subTv.text = "Installed: v${AppConfig.APP_VERSION}  →  New: v${fresh.version}"
                        notesTv.text = OtaUpdater.formatReleaseNotes(fresh.notes, fresh.version)
                        Toast.makeText(ctx, "Latest release: v${fresh.version}", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(ctx, "Already on latest build (v${AppConfig.APP_VERSION})", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        val btnLater = Button(ctx).apply {
            text = "Later"
            isAllCaps = false
            typeface = tfBold
            background = AppConfig.roundedBg(ctx, p.surfaceContainer, 12, p.outline)
            setTextColor(p.textPrimary)
            setOnClickListener { d.dismiss() }
        }
        var busy = false
        var downloadedApk: java.io.File? = OtaUpdater.getCachedApkIfValid(ctx, rel.version)
        val btnInstall = Button(ctx).apply {
            text = if (downloadedApk != null) "Install v${rel.version} Now" else "Download & Install"
            isAllCaps = false
            typeface = tfBold
            background = AppConfig.roundedBg(ctx, p.primary, 12)
            setTextColor(p.onPrimary)
        }
        btnInstall.setOnClickListener {
            if (busy) return@setOnClickListener
            val existing = downloadedApk ?: OtaUpdater.getCachedApkIfValid(ctx, rel.version)
            if (existing != null) {
                downloadedApk = existing
                statusTv.visibility = View.VISIBLE
                statusTv.text = "Opening Android installer for v${rel.version}..."
                OtaUpdater.installApk(ctx, existing)
                return@setOnClickListener
            }
            busy = true
            btnInstall.isEnabled = false
            btnLater.text = "Hide"
            statusTv.visibility = View.VISIBLE
            statusTv.text = "Downloading v${rel.version} (0%)..."
            progress.visibility = View.VISIBLE
            progress.progress = 0
            lifecycleScope.launch {
                try {
                    val apk = OtaUpdater.downloadApk(ctx, rel.apkUrl, rel.version) { pct ->
                        runOnUiThread {
                            progress.progress = pct
                            statusTv.text = "Downloading v${rel.version} ($pct%)..."
                        }
                    }
                    downloadedApk = apk
                    statusTv.text = "Download complete! Opening Android installer..."
                    btnInstall.isEnabled = true
                    btnInstall.text = "Install v${rel.version} Now"
                    busy = false
                    OtaUpdater.installApk(ctx, apk)
                } catch (e: Exception) {
                    busy = false
                    btnInstall.isEnabled = true
                    btnInstall.text = "Retry Download"
                    statusTv.text = "Error: ${e.localizedMessage}"
                }
            }
        }
        btnRow.addView(btnLater, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 8, false) })
        btnRow.addView(btnInstall, LinearLayout.LayoutParams(-2, -2))

        root.addView(titleTv)
        root.addView(subTv)
        root.addView(notesLabel)
        root.addView(notesScroll, LinearLayout.LayoutParams(-1, AppConfig.dp(ctx, 180, false)))
        root.addView(statusTv)
        root.addView(progress, LinearLayout.LayoutParams(-1, -2))
        root.addView(btnRow)

        d.setContentView(root)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.40f)
            setGravity(Gravity.CENTER)
            setLayout((resources.displayMetrics.widthPixels * 0.56).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        AppConfig.styleDialogWindow(d.window)
        d.show()
    }

    private fun showAppDrawerDialog() {
        val ctx = this
        val p = AppConfig.getPalette(ctx)
        val tfBold = AppConfig.getTypeface(ctx, extraBold = true)
        val tfNorm = AppConfig.getTypeface(ctx, extraBold = false)
        val hideZlink = AppConfig.isZlinkDisabled(ctx)

        val pm = ctx.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        data class AppEntry(val label: String, val pkg: String, val icon: android.graphics.drawable.Drawable)

        @Suppress("DEPRECATION")
        val resolved = pm.queryIntentActivities(mainIntent, 0)
        val apps = resolved.mapNotNull { ri ->
            val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
            if (pkg == ctx.packageName) return@mapNotNull null
            val label = ri.loadLabel(pm)?.toString()?.trim().orEmpty().ifBlank { pkg }
            if (hideZlink && AppConfig.isZlinkPackage(pkg, label)) return@mapNotNull null
            val icon = try { ri.loadIcon(pm) } catch (_: Exception) { null } ?: return@mapNotNull null
            AppEntry(label, pkg, icon)
        }.distinctBy { it.pkg }.sortedBy { it.label.lowercase(java.util.Locale.US) }

        val dialog = AlertDialog.Builder(ctx).create()
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = AppConfig.floatingSurfaceBg(ctx, p, 20)
            setPadding(AppConfig.dp(ctx, 18), AppConfig.dp(ctx, 14), AppConfig.dp(ctx, 18), AppConfig.dp(ctx, 14))
        }

        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, AppConfig.dp(ctx, 10))
        }
        val titleTv = TextView(ctx).apply {
            text = "All Apps (${apps.size})"
            textSize = AppConfig.sp(ctx, 17f)
            typeface = tfBold
            setTextColor(p.textPrimary)
        }
        val searchEt = EditText(ctx).apply {
            hint = "Filter apps..."
            setHintTextColor(p.textSecondary)
            setTextColor(p.textPrimary)
            textSize = AppConfig.sp(ctx, 13f)
            isSingleLine = true
            background = AppConfig.roundedBg(ctx, p.surfaceContainer, 12, p.outline)
            setPadding(AppConfig.dp(ctx, 12), AppConfig.dp(ctx, 7), AppConfig.dp(ctx, 12), AppConfig.dp(ctx, 7))
        }
        val btnSysSettings = Button(ctx).apply {
            text = "System"
            isAllCaps = false
            typeface = tfBold
            textSize = AppConfig.sp(ctx, 12f)
            background = AppConfig.roundedBg(ctx, p.surfaceContainer, 12, p.outline)
            setTextColor(p.textPrimary)
            setPadding(AppConfig.dp(ctx, 12), AppConfig.dp(ctx, 6), AppConfig.dp(ctx, 12), AppConfig.dp(ctx, 6))
            setOnClickListener {
                dialog.dismiss()
                try { startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)) } catch (_: Exception) {}
            }
        }
        val btnClose = Button(ctx).apply {
            text = "✕"
            isAllCaps = false
            typeface = tfBold
            textSize = AppConfig.sp(ctx, 13f)
            background = AppConfig.roundedBg(ctx, p.surfaceContainer, 12, p.outline)
            setTextColor(p.textPrimary)
            setPadding(AppConfig.dp(ctx, 12), AppConfig.dp(ctx, 6), AppConfig.dp(ctx, 12), AppConfig.dp(ctx, 6))
            setOnClickListener { dialog.dismiss() }
        }
        header.addView(titleTv, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 12) })
        header.addView(searchEt, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = AppConfig.dp(ctx, 8) })
        header.addView(btnSysSettings, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AppConfig.dp(ctx, 6) })
        header.addView(btnClose, LinearLayout.LayoutParams(-2, -2))
        root.addView(header)

        val scroll = ScrollView(ctx).apply { isVerticalScrollBarEnabled = true }
        val gridContainer = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(gridContainer)
        root.addView(scroll, LinearLayout.LayoutParams(-1, AppConfig.dp(ctx, 420)))

        val cols = 5
        fun renderGrid(filter: String) {
            gridContainer.removeAllViews()
            val q = filter.trim().lowercase(java.util.Locale.US)
            val filtered = if (q.isEmpty()) apps else apps.filter {
                it.label.lowercase(java.util.Locale.US).contains(q) || it.pkg.lowercase(java.util.Locale.US).contains(q)
            }
            if (filtered.isEmpty()) {
                gridContainer.addView(TextView(ctx).apply {
                    text = "No matching apps found"
                    setTextColor(p.textSecondary)
                    textSize = AppConfig.sp(ctx, 14f)
                    gravity = Gravity.CENTER
                    setPadding(0, AppConfig.dp(ctx, 40), 0, AppConfig.dp(ctx, 40))
                })
                return
            }
            val iconSz = AppConfig.dp(ctx, 46)
            filtered.chunked(cols).forEach { rowItems ->
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, AppConfig.dp(ctx, 4), 0, AppConfig.dp(ctx, 4))
                }
                for (cIdx in 0 until cols) {
                    if (cIdx >= rowItems.size) {
                        row.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
                        continue
                    }
                    val app = rowItems[cIdx]
                    val tile = LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER
                        background = AppConfig.roundedBg(ctx, p.surfaceContainer, 14, p.outline)
                        setPadding(AppConfig.dp(ctx, 8), AppConfig.dp(ctx, 10), AppConfig.dp(ctx, 8), AppConfig.dp(ctx, 10))
                        setOnClickListener {
                            dialog.dismiss()
                            try {
                                val launch = pm.getLaunchIntentForPackage(app.pkg)
                                if (launch != null) {
                                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    startActivity(launch)
                                } else {
                                    Toast.makeText(ctx, "Cannot launch ${app.label}", Toast.LENGTH_SHORT).show()
                                }
                            } catch (_: Exception) {
                                Toast.makeText(ctx, "Failed to open ${app.label}", Toast.LENGTH_SHORT).show()
                            }
                        }
                        setOnLongClickListener {
                            dialog.dismiss()
                            try {
                                startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                    data = Uri.parse("package:${app.pkg}")
                                })
                            } catch (_: Exception) {}
                            true
                        }
                    }
                    tile.addView(ImageView(ctx).apply {
                        setImageDrawable(app.icon)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                    }, LinearLayout.LayoutParams(iconSz, iconSz).apply { bottomMargin = AppConfig.dp(ctx, 6) })
                    tile.addView(TextView(ctx).apply {
                        text = app.label
                        setTextColor(p.textPrimary)
                        textSize = AppConfig.sp(ctx, 11.5f)
                        typeface = tfNorm
                        gravity = Gravity.CENTER
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                    row.addView(tile, LinearLayout.LayoutParams(0, -2, 1f).apply {
                        marginEnd = if (cIdx < cols - 1) AppConfig.dp(ctx, 8) else 0
                    })
                }
                gridContainer.addView(row)
            }
        }

        searchEt.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                renderGrid(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        renderGrid("")

        dialog.setView(root)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(
                (resources.displayMetrics.widthPixels * 0.86f).toInt(),
                WindowManager.LayoutParams.WRAP_CONTENT
            )
        }
    }

    private var prevDockModeBeforeCockpit: Int = R.id.btnSplit

    private fun openSpeedometerCluster() {
        if (clusterOverlay != null) return
        if (activeDockModeId != R.id.btnSpeedometer) {
            prevDockModeBeforeCockpit = activeDockModeId
        }
        if (obdManager == null) {
            obdManager = ObdTelemetryManager { _ -> }
        }
        val ov = SpeedometerClusterOverlay(
            ctx = this,
            onConnectObdClick = { showObdDevicePicker() },
            onCloseClick = { closeSpeedometerCluster() },
            onCockpitInteract = { if (AppConfig.isDockAutoHide(this)) animateDock(false) }
        )
        clusterOverlay = ov
        activeDockModeId = R.id.btnSpeedometer
        val mainRow = findViewById<LinearLayout>(R.id.mainRow)
        val splitRootV = findViewById<View>(R.id.splitRoot)
        splitRootV.visibility = View.GONE
        mainRow.addView(ov, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        refreshDockButtonStyles()
        refreshMiniPlayerVisibility()
        if (AppConfig.isDockAutoHide(this)) {
            handler.removeCallbacks(hideDockRunnable)
            animateDock(false)
        }
        handler.removeCallbacks(clusterTicker)
        handler.post(clusterTicker)
    }

    private fun closeSpeedometerCluster() {
        handler.removeCallbacks(clusterTicker)
        val mainRow = findViewById<LinearLayout>(R.id.mainRow)
        clusterOverlay?.let { mainRow.removeView(it) }
        clusterOverlay = null
        findViewById<View>(R.id.splitRoot)?.visibility = View.VISIBLE
        if (activeDockModeId == R.id.btnSpeedometer) {
            activeDockModeId = prevDockModeBeforeCockpit
        }
        refreshDockButtonStyles()
        refreshMiniPlayerVisibility()
    }

    @SuppressLint("MissingPermission")
    private fun showObdDevicePicker() {
        val mgr = obdManager ?: ObdTelemetryManager { _ -> }.also { obdManager = it }
        val devices = mgr.listPairedDevices()
        if (devices.isEmpty()) {
            Toast.makeText(this, "No paired Bluetooth OBD-II devices found. Pair ELM327 in Android Bluetooth Settings first.", Toast.LENGTH_LONG).show()
            try { startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)) } catch (_: Exception) {}
            return
        }
        val names = devices.map { "${it.name ?: "Unknown"} (${it.address})" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Select OBD-II Bluetooth Adapter")
            .setItems(names) { _, which ->
                mgr.connect(devices[which])
            }
            .setNeutralButton("Disconnect") { _, _ -> mgr.disconnect() }
            .setNegativeButton("Cancel", null)
            .show()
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

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1001 && grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
            (supportFragmentManager.findFragmentByTag("MAP") as? OsmMapFragment)?.onLocationPermissionGranted()
        }
    }

    @Suppress("DEPRECATION")
    private fun enableImmersiveMode() {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            )
    }

    @Suppress("DEPRECATION")
    private fun enableHighRefreshRate() {
        try {
            val activeDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display
            } else {
                windowManager.defaultDisplay
            } ?: return
            val curMode = activeDisplay.mode
            val modes = activeDisplay.supportedModes ?: return
            // Pick highest refresh rate matching current physical resolution (120Hz/144Hz on Pad 6, 60Hz on headunit)
            val bestMode = modes
                .filter { it.physicalWidth == curMode.physicalWidth && it.physicalHeight == curMode.physicalHeight }
                .maxByOrNull { it.refreshRate }
                ?: modes.maxByOrNull { it.refreshRate }
                ?: return
            val lp = window.attributes
            if (lp.preferredDisplayModeId != bestMode.modeId || lp.preferredRefreshRate != bestMode.refreshRate) {
                lp.preferredDisplayModeId = bestMode.modeId
                lp.preferredRefreshRate = bestMode.refreshRate
                window.attributes = lp
            }
        } catch (_: Exception) {
        }
    }

    override fun onResume() {
        super.onResume()
        enableHighRefreshRate()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            enableImmersiveMode()
            enableHighRefreshRate()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        enableImmersiveMode()
    }

    override fun onDestroy() {
        stopActiveVoiceRecognizer()
        headunitSensors?.stop()
        headunitSensors = null
        obdManager?.disconnect()
        obdManager = null
        closeSpeedometerCluster()
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
    }
}
