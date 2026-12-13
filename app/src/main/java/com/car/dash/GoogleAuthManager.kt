package com.car.dash

import android.accounts.Account
import android.accounts.AccountManager
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.Window
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

data class MicroGInfo(
    val installed: Boolean,
    val packageName: String,
    val label: String,
    val isMicroG: Boolean
)

/**
 * Single Unified Google / microG Login Manager:
 * - One sign-in authenticates Google Maps, YouTube, AND YouTube Music together.
 * - Detects microG (ReVanced GmsCore, Vanced microG, or System microG/GMS).
 * - Uses Android AccountManager + microG `weblogin:` MergeSession token when available,
 *   and seamlessly syncs Cookies across accounts.google.com, www.google.com (Maps),
 *   www.youtube.com, and music.youtube.com in a single pass.
 */
object GoogleAuthManager {

    private val MICROG_PACKAGES = listOf(
        "app.revanced.android.gms" to "ReVanced microG (GmsCore)",
        "com.mgoogle.android.gms" to "Vanced microG",
        "org.microg.gms" to "microG Services Core",
        "com.google.android.gms" to "microG / Google Services"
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
                    label = if (appLabel.isNotBlank()) "$appLabel ($pkg)" else defaultLabel,
                    isMicroG = looksLikeMicroG
                )
            } catch (_: Exception) {
            }
        }
        return MicroGInfo(false, "", "Not installed", false)
    }

    fun getAvailableGoogleAccounts(ctx: Context): List<Account> {
        return try {
            val am = AccountManager.get(ctx)
            val types = listOf("com.google", "com.mgoogle", "app.revanced.android.gms")
            types.flatMap { t ->
                try { am.getAccountsByType(t).toList() } catch (_: Exception) { emptyList() }
            }.distinctBy { "${it.type}:${it.name}" }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Builds the AccountManager picker intent (triggers microG native account picker / Add Account).
     */
    @Suppress("DEPRECATION")
    fun buildMicroGAccountPickerIntent(): Intent {
        return AccountManager.newChooseAccountIntent(
            null,
            null,
            arrayOf("com.google", "com.mgoogle", "app.revanced.android.gms"),
            true,
            "Select or Add Google Account (via microG)",
            null,
            null,
            null
        )
    }

    /**
     * Attempts to launch microG's own native LoginActivity directly (for ReVanced/Vanced microG).
     */
    fun tryOpenMicroGLoginActivity(ctx: Context): Boolean {
        val info = detectMicroG(ctx)
        if (!info.installed) return false
        val candidates = listOf(
            "org.microg.gms.auth.login.LoginActivity",
            "org.microg.gms.ui.SettingsActivity"
        )
        for (cls in candidates) {
            try {
                val i = Intent().apply {
                    component = ComponentName(info.packageName, cls)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.startActivity(i)
                return true
            } catch (_: Exception) {
            }
        }
        return false
    }

    /**
     * Exchanges a microG / AccountManager Google account for a single-use `weblogin:` MergeSession URL
     * that logs the shared WebView CookieManager into Google Maps + YouTube + YT Music in one shot.
     */
    fun fetchWebLoginUrlFromMicroG(
        activity: Activity,
        account: Account,
        onResult: (mergeUrl: String?, error: String?) -> Unit
    ) {
        val main = Handler(Looper.getMainLooper())
        try {
            val am = AccountManager.get(activity)
            val tokenType = "weblogin:continue=https%3A%2F%2Fwww.google.com%2Fmaps"
            am.getAuthToken(
                account,
                tokenType,
                Bundle(),
                activity,
                { future ->
                    try {
                        val bundle = future.result
                        val token = bundle.getString(AccountManager.KEY_AUTHTOKEN)
                        if (!token.isNullOrBlank() && token.startsWith("http")) {
                            main.post { onResult(token, null) }
                        } else {
                            main.post { onResult(null, "microG did not return a web session token") }
                        }
                    } catch (e: Exception) {
                        main.post { onResult(null, e.localizedMessage ?: "microG auth cancelled") }
                    }
                },
                main
            )
        } catch (e: Exception) {
            main.post { onResult(null, e.localizedMessage ?: "microG AccountManager error") }
        }
    }

    fun captureAndPersistCookies(ctx: Context, accountHint: String = ""): Boolean {
        val cm = CookieManager.getInstance()
        cm.flush()
        val ytCookies = listOf(
            cm.getCookie("https://www.youtube.com").orEmpty(),
            cm.getCookie("https://music.youtube.com").orEmpty()
        ).filter { it.isNotBlank() }.joinToString("; ")
        val gmCookies = listOf(
            cm.getCookie("https://www.google.com/maps").orEmpty(),
            cm.getCookie("https://www.google.com").orEmpty(),
            cm.getCookie("https://accounts.google.com").orEmpty()
        ).filter { it.isNotBlank() }.joinToString("; ")

        val mergedYt = dedupeCookieHeader(ytCookies.ifBlank { gmCookies })
        val mergedGm = dedupeCookieHeader(gmCookies.ifBlank { ytCookies })

        if (mergedYt.isNotBlank()) AppConfig.setGoogleCookies(ctx, mergedYt)
        if (mergedGm.isNotBlank()) AppConfig.setGoogleMapsCookies(ctx, mergedGm)
        if (accountHint.isNotBlank()) AppConfig.setGoogleAccountName(ctx, accountHint)

        YtExtractor.refreshCookies(ctx)
        return AppConfig.isGoogleLoggedIn(ctx)
    }

    fun signOutAll(ctx: Context) {
        AppConfig.clearGoogleSession(ctx)
        try {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies(null)
            cm.flush()
        } catch (_: Exception) {
        }
        YtExtractor.refreshCookies(ctx)
    }

    private fun dedupeCookieHeader(raw: String): String {
        val map = LinkedHashMap<String, String>()
        raw.split(";").forEach { part ->
            val trimmed = part.trim()
            val eq = trimmed.indexOf('=')
            if (eq > 0) {
                val k = trimmed.substring(0, eq).trim()
                val v = trimmed.substring(eq + 1).trim()
                if (k.isNotBlank()) map[k] = v
            }
        }
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    /**
     * Unified One-Time microG + Shared Cookie Login Dialog:
     * - Automatically tries microG account picker first when tapped (or if user wants microG).
     * - Once signed in, chains Maps -> YouTube -> YT Music cookie sync automatically and closes!
     */
    @SuppressLint("SetJavaScriptEnabled")
    fun showUnifiedLoginDialog(
        activity: MainActivity,
        reason: String = "Maps + YouTube + YT Music",
        onCompleted: (Boolean) -> Unit
    ) {
        val d = Dialog(activity)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val microG = detectMicroG(activity)
        val accounts = getAvailableGoogleAccounts(activity)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF101622.toInt())
        }

        val topBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xFF182234.toInt())
            setPadding(20, 12, 20, 12)
        }

        val titleCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val titleTv = TextView(activity).apply {
            text = "Single Login ($reason)"
            setTextColor(Color.WHITE)
            textSize = 15.5f
        }
        val statusTv = TextView(activity).apply {
            text = if (microG.installed) {
                "microG Ready: ${microG.label} • 1 login syncs Maps, YouTube & YT Music"
            } else {
                "One-time Google login • Automatically syncs Maps, YouTube & YT Music"
            }
            setTextColor(0xFFA8C7FA.toInt())
            textSize = 11.5f
        }
        titleCol.addView(titleTv)
        titleCol.addView(statusTv)

        var syncStep = 0 // 0 = waiting for login, 1 = syncing YouTube, 2 = syncing YT Music, 3 = done
        var capturedAccountName = ""
        lateinit var webView: WebView

        val btnMicroG = Button(activity).apply {
            text = if (microG.installed) "Use microG" else "System Account"
            isAllCaps = false
            setBackgroundColor(0xFF2563EB.toInt())
            setTextColor(Color.WHITE)
            setPadding(18, 6, 18, 6)
            setOnClickListener {
                statusTv.text = "Opening microG account picker..."
                activity.launchMicroGAccountPicker { account ->
                    if (account != null) {
                        capturedAccountName = account.name
                        statusTv.text = "Syncing ${account.name} from microG..."
                        fetchWebLoginUrlFromMicroG(activity, account) { mergeUrl, err ->
                            if (!mergeUrl.isNullOrBlank()) {
                                syncStep = 0
                                webView.loadUrl(mergeUrl)
                            } else {
                                statusTv.text = err ?: "Finish login below (same account will sync)"
                                if (microG.installed && accounts.isEmpty()) {
                                    tryOpenMicroGLoginActivity(activity)
                                }
                            }
                        }
                    } else if (microG.installed) {
                        val opened = tryOpenMicroGLoginActivity(activity)
                        statusTv.text = if (opened) {
                            "Opened microG Login — sign in there or below"
                        } else {
                            "Sign in below to sync Maps, YouTube & YT Music"
                        }
                    }
                }
            }
        }

        val btnSaveClose = Button(activity).apply {
            text = "Save & Done"
            isAllCaps = false
            setBackgroundColor(0xFF16A34A.toInt())
            setTextColor(Color.WHITE)
            setPadding(18, 6, 18, 6)
            setOnClickListener {
                val ok = captureAndPersistCookies(activity, capturedAccountName)
                Toast.makeText(
                    activity,
                    if (ok) "Logged in for Maps + YouTube + YT Music!" else "Login not completed yet",
                    Toast.LENGTH_SHORT
                ).show()
                d.dismiss()
                onCompleted(ok)
            }
        }

        val btnCancel = Button(activity).apply {
            text = "Close"
            isAllCaps = false
            setBackgroundColor(0xFF334155.toInt())
            setTextColor(Color.WHITE)
            setPadding(14, 6, 14, 6)
            setOnClickListener {
                d.dismiss()
                onCompleted(AppConfig.isGoogleLoggedIn(activity))
            }
        }

        topBar.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f))
        topBar.addView(btnMicroG, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = 8 })
        topBar.addView(btnSaveClose, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = 8 })
        topBar.addView(btnCancel)

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)

        webView = WebView(activity).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            // Strip "; wv)" so Google Sign-In never rejects the WebView as insecure
            settings.userAgentString = TurboNetwork.CHROME_MOBILE_UA
            cm.setAcceptThirdPartyCookies(this, true)

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val u = request.url.toString()
                    if (u.startsWith("intent://") || u.startsWith("geo:") || u.startsWith("market:")) {
                        return true
                    }
                    return false
                }

                override fun onPageFinished(view: WebView, url: String) {
                    super.onPageFinished(view, url)
                    val host = Uri.parse(url).host.orEmpty().lowercase()
                    val googleCk = cm.getCookie("https://www.google.com").orEmpty()
                    val ytCk = cm.getCookie("https://www.youtube.com").orEmpty()
                    val hasGoogleAuth = googleCk.contains("SID=") || googleCk.contains("SAPISID=") || googleCk.contains("__Secure-1PSID=")
                    val hasYtAuth = ytCk.contains("SID=") || ytCk.contains("SAPISID=") || ytCk.contains("__Secure-1PSID=")

                    if (syncStep == 0 && (hasGoogleAuth || host.contains("google.com") && url.contains("/maps"))) {
                        if (hasGoogleAuth) {
                            syncStep = 1
                            statusTv.text = "Maps logged in! Syncing YouTube session..."
                            view.loadUrl("https://accounts.google.com/ServiceLogin?service=youtube&passive=true&continue=https%3A%2F%2Fwww.youtube.com%2F")
                        }
                    } else if (syncStep == 1 && (hasYtAuth || host.contains("youtube.com"))) {
                        syncStep = 2
                        statusTv.text = "Syncing YouTube Music session..."
                        view.loadUrl("https://music.youtube.com/")
                    } else if (syncStep == 2 && host.contains("music.youtube.com")) {
                        syncStep = 3
                        val ok = captureAndPersistCookies(activity, capturedAccountName)
                        if (ok) {
                            Toast.makeText(
                                activity,
                                "Single Login Complete! Maps + YouTube + YT Music synced.",
                                Toast.LENGTH_SHORT
                            ).show()
                            d.dismiss()
                            onCompleted(true)
                        }
                    }
                }
            }
        }

        // If microG already has a Google account on the device, try auto-bridging it first!
        if (accounts.isNotEmpty()) {
            val firstAcc = accounts.first()
            capturedAccountName = firstAcc.name
            statusTv.text = "Found microG account (${firstAcc.name}) — syncing automatically..."
            fetchWebLoginUrlFromMicroG(activity, firstAcc) { mergeUrl, _ ->
                if (!mergeUrl.isNullOrBlank()) {
                    webView.loadUrl(mergeUrl)
                } else {
                    webView.loadUrl("https://accounts.google.com/ServiceLogin?continue=https%3A%2F%2Fwww.google.com%2Fmaps")
                }
            }
        } else {
            webView.loadUrl("https://accounts.google.com/ServiceLogin?continue=https%3A%2F%2Fwww.google.com%2Fmaps")
        }

        root.addView(topBar)
        root.addView(webView, LinearLayout.LayoutParams(-1, -1))
        d.setContentView(root)
        d.setOnDismissListener {
            try { webView.destroy() } catch (_: Exception) {}
        }
        d.window?.setLayout(
            (activity.resources.displayMetrics.widthPixels * 0.88).toInt(),
            (activity.resources.displayMetrics.heightPixels * 0.90).toInt()
        )
        d.show()
    }
}
