package com.car.dash

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible

class MainActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private var leftWeight = 55f
    private var swapped = false

    private lateinit var splitRoot: LinearLayout
    private lateinit var panelA: View
    private lateinit var panelB: View
    private lateinit var divider: View
    private lateinit var leftDock: View
    private lateinit var edgePill: View

    private val hideDockRunnable = Runnable {
        leftDock.isVisible = false
        edgePill.isVisible = true
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        enableImmersiveMode()
        requestLocationPermissions()

        splitRoot = findViewById(R.id.splitRoot)
        panelA = findViewById(R.id.panelA)
        panelB = findViewById(R.id.panelB)
        divider = findViewById(R.id.splitDivider)
        leftDock = findViewById(R.id.leftDock)
        edgePill = findViewById(R.id.edgePill)

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.panelA, OsmMapFragment())
                .replace(R.id.panelB, MediaHubFragment())
                .commit()
        }

        // Edge pill: tap or swipe right to open dock
        var pillDownX = 0f
        edgePill.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> pillDownX = ev.rawX
                MotionEvent.ACTION_MOVE -> {
                    if (ev.rawX - pillDownX > 35f) showDock()
                }
                MotionEvent.ACTION_UP -> showDock()
            }
            true
        }

        findViewById<View>(R.id.btnSplit).setOnClickListener {
            setSplitWeights(55f, 45f)
            panelA.isVisible = true
            panelB.isVisible = true
            divider.isVisible = true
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

        findViewById<View>(R.id.btnHideDock).setOnClickListener {
            handler.removeCallbacks(hideDockRunnable)
            hideDockRunnable.run()
        }

        // Divider: drag to resize, double-tap to swap panels
        val dividerGesture = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                swapPanels()
                return true
            }
        })

        divider.setOnTouchListener { _, ev ->
            dividerGesture.onTouchEvent(ev)
            if (ev.action == MotionEvent.ACTION_MOVE && splitRoot.width > 0) {
                val pct = ((ev.rawX / splitRoot.width.toFloat()) * 100f).coerceIn(25f, 75f)
                leftWeight = pct
                val first = splitRoot.getChildAt(0)
                val second = splitRoot.getChildAt(2)
                (first.layoutParams as LinearLayout.LayoutParams).weight = leftWeight
                (second.layoutParams as LinearLayout.LayoutParams).weight = 100f - leftWeight
                splitRoot.requestLayout()
            }
            true
        }

        showDock()
    }

    private fun setSplitWeights(firstWeight: Float, secondWeight: Float) {
        val first = splitRoot.getChildAt(0)
        val second = splitRoot.getChildAt(2)
        (first.layoutParams as LinearLayout.LayoutParams).weight = firstWeight
        (second.layoutParams as LinearLayout.LayoutParams).weight = secondWeight
        splitRoot.requestLayout()
    }

    private fun swapPanels() {
        swapped = !swapped
        splitRoot.removeAllViews()
        if (swapped) {
            splitRoot.addView(panelB)
            splitRoot.addView(divider)
            splitRoot.addView(panelA)
        } else {
            splitRoot.addView(panelA)
            splitRoot.addView(divider)
            splitRoot.addView(panelB)
        }
        panelA.isVisible = true
        panelB.isVisible = true
        divider.isVisible = true
        setSplitWeights(leftWeight, 100f - leftWeight)
        Toast.makeText(this, "Panels Swapped", Toast.LENGTH_SHORT).show()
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
