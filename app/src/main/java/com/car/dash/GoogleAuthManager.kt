package com.car.dash

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.widget.EditText
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

data class MicroGInfo(
    val installed: Boolean,
    val packageName: String,
    val label: String,
    val isMicroG: Boolean
)

/**
 * Vektor v3.0.0 Google Account & microG Sign-In Manager:
 * - Supports seamless Account Switching without the 0.5s black auto-close bug:
 *   clears old Google/YouTube cookies BEFORE loading AccountChooser (no passive=true auto-bounce)
 *   and waits until user completes auth on accounts.google.com before capturing session cookies.
 * - Immediately destroys the temporary WebView after capturing SAPISID cookies (zero ongoing RAM).
 * - Also detects ReVanced / Vanced / GmsCore microG and provides 1-tap launch to microG settings.
 */
object GoogleAuthManager {

    private const val LOGIN_URL =
        "https://accounts.google.com/ServiceLogin?service=youtube&uilel=3&hl=en&continue=https%3A%2F%2Fmusic.youtube.com%2F"

    private const val SWITCH_ACCOUNT_URL =
        "https://accounts.google.com/AccountChooser?service=youtube&uilel=3&hl=en&continue=https%3A%2F%2Fmusic.youtube.com%2F"

        private const val EMBEDDED_LOGIN_URL =
        "https://accounts.google.com/EmbeddedSetup?hl=en"

    private const val CLEAN_MOBILE_CHROME_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private fun buildCleanChromeUa(ctx: Context): String {
        return try {
            val raw = WebSettings.getDefaultUserAgent(ctx)
            val cleaned = raw
                .replace("; wv)", ")")
                .replace("; wv;", ";")
                .replace(Regex("""Version/[0-9.]+\s*"""), "")
                .replace(Regex("""\s{2,}"""), " ")
                .trim()
            if (cleaned.contains("Chrome/")) cleaned else CLEAN_MOBILE_CHROME_UA
        } catch (_: Exception) {
            CLEAN_MOBILE_CHROME_UA
        }
    }

    private val MICROG_PACKAGES = listOf(
        "app.revanced.android.gms" to "ReVanced microG (GmsCore)",
        "com.mgoogle.android.gms" to "Vanced microG",
        "org.microg.gms" to "microG Services Core",
        "com.google.android.gms" to "Google Services"
    )

    fun detectMicroG(ctx: Context): MicroGInfo {
        val pm = ctx.packageManager
        for ((pkg, defaultLabel) in MICROG_PACKAGES) {
            try {
                val appInfo = pm.getApplicationInfo(pkg, 0)
                val appLabel = pm.getApplicationLabel(appInfo)?.toString().orEmpty()
                val looksLikeMicroG = pkg != "com.google.android.gms" ||
                    appLabel.contains("microg", ignoreCase = true) ||
                    appLabel.contains("gmscore", ignoreCase = true)
                return MicroGInfo(
                    installed = true,
                    packageName = pkg,
                    label = if (appLabel.isNotBlank()) appLabel else defaultLabel,
                    isMicroG = looksLikeMicroG
                )
            } catch (_: Exception) {
            }
        }
        return MicroGInfo(false, "", "Not installed", false)
    }

    fun openMicroGSettings(ctx: Context): Boolean {
        val info = detectMicroG(ctx)
        if (!info.installed || !info.isMicroG) return false
        return try {
            val launch = ctx.packageManager.getLaunchIntentForPackage(info.packageName)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(launch)
                true
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    fun refreshOAuthTokenBlocking(@Suppress("UNUSED_PARAMETER") ctx: Context): String? = null

    fun signOutAll(ctx: Context) {
        try {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies(null)
            cm.flush()
        } catch (_: Exception) {
        }
        AppConfig.clearGoogleSession(ctx)
        YtExtractor.refreshAuth(ctx)
    }

    private fun extractMergedYouTubeCookies(): String {
        val cm = CookieManager.getInstance()
        // STRICTLY YouTube domains only! Never merge accounts.google.com (.google.com) cookies,
        // which lack .youtube.com LOGIN_INFO/SAPISID and cause YouTube APIs to treat requests as logged out!
        val domains = listOf(
            "https://youtube.com",
            "https://www.youtube.com",
            "https://music.youtube.com"
        )
        val merged = LinkedHashMap<String, String>()
        for (domain in domains) {
            val raw = try { cm.getCookie(domain).orEmpty() } catch (_: Exception) { "" }
            raw.split(";").forEach { part ->
                val eq = part.indexOf('=')
                if (eq > 0) {
                    val k = part.substring(0, eq).trim()
                    val v = part.substring(eq + 1).trim()
                    if (k.isNotBlank() && v.isNotBlank()) merged[k] = v
                }
            }
        }
        return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun hasValidSapisid(cookieHeader: String): Boolean {
        val hasApiSid = cookieHeader.contains("SAPISID=") ||
            cookieHeader.contains("__Secure-3PAPISID=") ||
            cookieHeader.contains("__Secure-1PAPISID=")
        val hasYtSession = cookieHeader.contains("LOGIN_INFO=") ||
            (cookieHeader.contains("SID=") && cookieHeader.contains("SSID="))
        return hasApiSid && hasYtSession
    }

    /**
     * Opens a temporary 1-time Google Sign-In / Switch Account dialog.
     * When [forceSwitchAccount] is true, old cookies are wiped asynchronously BEFORE loading
     * Google's AccountChooser so the dialog never flashes black and auto-closes with stale cookies!
     */
    @SuppressLint("SetJavaScriptEnabled")
    fun showGoogleSignInDialog(
        activity: MainActivity,
        forceSwitchAccount: Boolean = false,
        onCompleted: (Boolean) -> Unit
    ) {
        val p = AppConfig.getPalette(activity)
        val tfBold = AppConfig.getTypeface(activity, extraBold = true)
        val d = Dialog(activity)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)

        var completed = false
        var userVisitedAuthFlow = !forceSwitchAccount
        val mainHandler = Handler(Looper.getMainLooper())
        var webViewRef: WebView? = null

        fun cleanupWebView() {
            webViewRef?.let { wv ->
                try {
                    wv.stopLoading()
                    wv.loadUrl("about:blank")
                    wv.clearHistory()
                    wv.removeAllViews()
                    wv.destroy()
                } catch (_: Exception) {
                }
            }
            webViewRef = null
        }

        var verifyingNow = false

        fun tryCaptureSession(forceToastIfMissing: Boolean = false): Boolean {
            if (completed) return true
            if (verifyingNow) return false
            if (!forceToastIfMissing && !userVisitedAuthFlow) return false
            try { CookieManager.getInstance().flush() } catch (_: Exception) {}
            val cookies = extractMergedYouTubeCookies()
            if (hasValidSapisid(cookies)) {
                verifyingNow = true
                AppConfig.setGoogleCookies(activity, cookies)
                YtExtractor.refreshAuth(activity)
                activity.lifecycleScope.launch {
                    val realName = YtExtractor.fetchAccountName(activity)
                    verifyingNow = false
                    if (!realName.isNullOrBlank()) {
                        completed = true
                        AppConfig.setGoogleAccountName(activity, realName)
                        AppConfig.setGoogleAuthVerified(activity, true)
                        cleanupWebView()
                        if (d.isShowing) d.dismiss()
                        Toast.makeText(activity, "Signed in as $realName! Syncing YouTube & Music...", Toast.LENGTH_SHORT).show()
                        onCompleted(true)
                    } else if (forceToastIfMissing) {
                        AppConfig.setGoogleAuthVerified(activity, false)
                        Toast.makeText(
                            activity,
                            "YouTube session not active yet — wait for YouTube Music home to load, then tap Done",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                return true
            }
            if (forceToastIfMissing) {
                Toast.makeText(activity, "Finish signing into Google until YouTube Music loads, then tap Done", Toast.LENGTH_SHORT).show()
            }
            return false
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = AppConfig.surfaceBg(activity, p, 22)
            val pad = AppConfig.dp(activity, 14, false)
            setPadding(pad, pad, pad, pad)
        }

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(4, 0, 4, AppConfig.dp(activity, 6, false))
        }
        val titleCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val titleTv = TextView(activity).apply {
            text = if (forceSwitchAccount) "Switch Google Account" else "Sign in to Google (YouTube & Music)"
            textSize = AppConfig.sp(activity, 15.5f)
            setTextColor(p.textPrimary)
            typeface = tfBold
        }
        val subTv = TextView(activity).apply {
            text = if (forceSwitchAccount) {
                "Sign in with your other Google account • Syncs Playlists & Feed"
            } else {
                "1-time login • Syncs your Playlists, Liked Songs & Feed natively"
            }
            textSize = AppConfig.sp(activity, 11.5f)
            setTextColor(p.textSecondary)
        }
        titleCol.addView(titleTv)
        titleCol.addView(subTv)

        var useEmbeddedMode = false
        var embeddedRedirectedToYt = false

        val btnMode = Button(activity).apply {
            text = if (useEmbeddedMode) "A9 Safe" else "Standard"
            isAllCaps = false
            typeface = tfBold
            textSize = 11.5f
            minWidth = 0
            minimumWidth = 0
            background = AppConfig.roundedBg(activity, p.surfaceContainer, 12)
            setTextColor(p.textPrimary)
            setPadding(AppConfig.dp(activity, 10, false), AppConfig.dp(activity, 6, false), AppConfig.dp(activity, 10, false), AppConfig.dp(activity, 6, false))
            setOnClickListener {
                useEmbeddedMode = !useEmbeddedMode
                embeddedRedirectedToYt = false
                text = if (useEmbeddedMode) "A9 Safe" else "Standard"
                val targetUrl = if (useEmbeddedMode) EMBEDDED_LOGIN_URL
                    else if (forceSwitchAccount) SWITCH_ACCOUNT_URL else LOGIN_URL
                webViewRef?.loadUrl(targetUrl, mapOf("X-Requested-With" to ""))
            }
        }

        val btnSync = Button(activity).apply {
            text = "Sync"
            isAllCaps = false
            typeface = tfBold
            textSize = 11.5f
            minWidth = 0
            minimumWidth = 0
            background = AppConfig.roundedBg(activity, p.surfaceContainer, 12)
            setTextColor(p.textPrimary)
            setPadding(AppConfig.dp(activity, 10, false), AppConfig.dp(activity, 6, false), AppConfig.dp(activity, 10, false), AppConfig.dp(activity, 6, false))
            setOnClickListener {
                val curCookies = AppConfig.getGoogleCookies(activity)
                val input = EditText(activity).apply {
                    hint = "Paste Vektor session cookie from Pad/Phone..."
                    imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI or android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN
                    setTextColor(p.textPrimary)
                    setHintTextColor(p.textSecondary)
                    minLines = 2
                    maxLines = 4
                }
                val b = AlertDialog.Builder(activity)
                    .setTitle("Sync Google Session")
                    .setMessage(if (curCookies.isNotBlank()) "Copy this device's session or paste from Redmi Pad 6 / phone:" else "Paste session copied from Redmi Pad 6 / phone:")
                    .setView(input)
                    .setPositiveButton("Apply") { _, _ ->
                        val pasted = input.text?.toString()?.trim().orEmpty()
                        if (hasValidSapisid(pasted)) {
                            AppConfig.setGoogleCookies(activity, pasted)
                            AppConfig.setGoogleAuthVerified(activity, true)
                            YtExtractor.refreshAuth(activity)
                            completed = true
                            cleanupWebView()
                            d.dismiss()
                            Toast.makeText(activity, "Google Session Synced", Toast.LENGTH_SHORT).show()
                            onCompleted(true)
                        } else {
                            Toast.makeText(activity, "Invalid session string", Toast.LENGTH_SHORT).show()
                        }
                    }
                    .setNegativeButton("Close", null)
                if (curCookies.isNotBlank()) {
                    b.setNeutralButton("Copy Current") { _, _ ->
                        val cb = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cb?.setPrimaryClip(ClipData.newPlainText("vektor_google_session", curCookies))
                        Toast.makeText(activity, "Session copied to clipboard", Toast.LENGTH_SHORT).show()
                    }
                }
                b.show()
            }
        }

        val btnDone = Button(activity).apply {
            text = "Done"
            isAllCaps = false
            typeface = tfBold
            minWidth = 0
            minimumWidth = 0
            background = AppConfig.roundedBg(activity, p.primary, 12)
            setTextColor(p.onPrimary)
            setPadding(AppConfig.dp(activity, 14, false), AppConfig.dp(activity, 6, false), AppConfig.dp(activity, 14, false), AppConfig.dp(activity, 6, false))
            setOnClickListener { tryCaptureSession(forceToastIfMissing = true) }
        }
        val btnCancel = Button(activity).apply {
            text = "Cancel"
            isAllCaps = false
            typeface = tfBold
            minWidth = 0
            minimumWidth = 0
            background = AppConfig.roundedBg(activity, p.surfaceContainer, 12)
            setTextColor(p.textPrimary)
            setPadding(AppConfig.dp(activity, 12, false), AppConfig.dp(activity, 6, false), AppConfig.dp(activity, 12, false), AppConfig.dp(activity, 6, false))
            setOnClickListener {
                cleanupWebView()
                d.dismiss()
                onCompleted(AppConfig.hasYouTubeCookieAuth(activity))
            }
        }
        header.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = 8 })
        header.addView(btnMode, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = 6 })
        header.addView(btnSync, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = 6 })
        header.addView(btnDone, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = 6 })
        header.addView(btnCancel, LinearLayout.LayoutParams(-2, -2))
        root.addView(header)

        val loadingBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            visibility = View.VISIBLE
        }
        root.addView(loadingBar, LinearLayout.LayoutParams(-1, AppConfig.dp(activity, 4, false)).apply {
            bottomMargin = AppConfig.dp(activity, 4, false)
        })

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)

        val wv = WebView(activity).apply {
            // Never flash a black rectangle while Google's white sign-in page loads!
            setBackgroundColor(Color.WHITE)
            cm.setAcceptThirdPartyCookies(this, true)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.userAgentString = buildCleanChromeUa(activity)
            settings.javaScriptCanOpenWindowsAutomatically = true
            settings.setSupportMultipleWindows(false)
            addJavascriptInterface(object {
                @JavascriptInterface
                fun closeView() {
                    mainHandler.post {
                        if (!completed && !embeddedRedirectedToYt) {
                            embeddedRedirectedToYt = true
                            userVisitedAuthFlow = true
                            webViewRef?.loadUrl("https://music.youtube.com/")
                        }
                    }
                }
                @JavascriptInterface
                fun setBackButtonEnabled(@Suppress("UNUSED_PARAMETER") enabled: Boolean) {}
                @JavascriptInterface
                fun setNewAccountCreated() {}
                @JavascriptInterface
                fun getAndroidId(): String = "0"
            }, "mm")
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val u = request?.url?.toString().orEmpty()
                    if (u.contains("accounts.google.com") || u.contains("accounts.youtube.com")) {
                        userVisitedAuthFlow = true
                    }
                    // NEVER abort loading music.youtube.com / www.youtube.com — let SetSID & YouTube finish writing .youtube.com cookies!
                    return false
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    loadingBar.visibility = View.GONE
                    val u = url.orEmpty()
                    if (u.contains("accounts.google.com") || u.contains("accounts.youtube.com")) {
                        userVisitedAuthFlow = true
                    }
                    if (userVisitedAuthFlow && (
                            u.startsWith("https://music.youtube.com") ||
                            u.startsWith("https://www.youtube.com") ||
                            u.startsWith("https://m.youtube.com")
                        )
                    ) {
                        mainHandler.postDelayed({ tryCaptureSession() }, 950L)
                    }
                }
            }
        }
        webViewRef = wv
        root.addView(wv, LinearLayout.LayoutParams(-1, 0, 1f))

        val pollTask = object : Runnable {
            override fun run() {
                if (completed || !d.isShowing) return
                val u = wv.url.orEmpty()
                if (useEmbeddedMode && !embeddedRedirectedToYt) {
                    val gCookies = try { cm.getCookie("https://accounts.google.com").orEmpty() } catch (_: Exception) { "" }
                    if (gCookies.contains("oauth_token=") || (gCookies.contains("SID=") && gCookies.contains("SAPISID="))) {
                        embeddedRedirectedToYt = true
                        userVisitedAuthFlow = true
                        wv.loadUrl("https://music.youtube.com/")
                        mainHandler.postDelayed(this, 1400L)
                        return
                    }
                }
                if (userVisitedAuthFlow && u.contains("youtube.com") && !u.contains("accounts.google.com") && tryCaptureSession()) {
                    return
                }
                mainHandler.postDelayed(this, 1400L)
            }
        }

        d.setOnDismissListener {
            mainHandler.removeCallbacks(pollTask)
            cleanupWebView()
        }

        d.setContentView(root)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            setGravity(Gravity.CENTER)
            setLayout(
                (activity.resources.displayMetrics.widthPixels * 0.78).toInt(),
                (activity.resources.displayMetrics.heightPixels * 0.88).toInt()
            )
            AppConfig.styleDialogWindow(this)
        }
        d.show()

        if (forceSwitchAccount || !AppConfig.hasYouTubeCookieAuth(activity)) {
            // Async cookie wipe finishes cleanly BEFORE loading Google's AccountChooser!
            cm.removeAllCookies {
                mainHandler.post {
                    try { cm.flush() } catch (_: Exception) {}
                    if (d.isShowing && webViewRef != null) {
                        wv.loadUrl(if (useEmbeddedMode) EMBEDDED_LOGIN_URL else if (forceSwitchAccount) SWITCH_ACCOUNT_URL else LOGIN_URL, mapOf("X-Requested-With" to ""))
                        mainHandler.postDelayed(pollTask, 2200L)
                    }
                }
            }
        } else {
            wv.loadUrl(if (useEmbeddedMode) EMBEDDED_LOGIN_URL else LOGIN_URL, mapOf("X-Requested-With" to ""))
            mainHandler.postDelayed(pollTask, 2200L)
        }
    }
}
