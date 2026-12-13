package com.car.dash

import android.accounts.Account
import android.accounts.AccountManager
import android.app.Activity
import android.app.Dialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.Window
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
 * Pure Native microG (ReVanced / Morphe Style) Authentication Manager — ZERO WebView!
 *
 * How Vanced / Morphe authenticate via microG:
 * 1. Detects installed microG GmsCore (`app.revanced.android.gms`, `com.mgoogle.android.gms`, `org.microg.gms`, or system microG).
 * 2. If no Google account exists inside microG yet, launches microG's native `LoginActivity` directly.
 * 3. Uses Android `AccountManager` + microG OAuth2 (`oauth2:https://www.googleapis.com/auth/youtube`)
 *    to fetch a native Bearer access token shared across YouTube and Music.
 * 4. Automatically refreshes expired microG OAuth2 tokens silently in the background.
 */
object GoogleAuthManager {

    const val YOUTUBE_OAUTH_SCOPE = "oauth2:https://www.googleapis.com/auth/youtube"

    private val MICROG_PACKAGES = listOf(
        "app.revanced.android.gms" to "ReVanced microG (GmsCore)",
        "com.mgoogle.android.gms" to "Vanced microG",
        "org.microg.gms" to "microG Services Core",
        "com.google.android.gms" to "microG / Google Services"
    )

    private val ACCOUNT_TYPES = arrayOf(
        "app.revanced.android.gms",
        "com.mgoogle",
        "com.google"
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

    fun getAvailableMicroGAccounts(ctx: Context): List<Account> {
        return try {
            val am = AccountManager.get(ctx)
            ACCOUNT_TYPES.flatMap { t ->
                try {
                    am.getAccountsByType(t).toList()
                } catch (_: Exception) {
                    emptyList()
                }
            }.distinctBy { "${it.type}:${it.name}" }
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Suppress("DEPRECATION")
    fun buildMicroGAccountPickerIntent(): Intent {
        return AccountManager.newChooseAccountIntent(
            null,
            null,
            ACCOUNT_TYPES,
            true,
            "Select microG Google Account",
            null,
            null,
            null
        )
    }

    /**
     * Launches microG's own native LoginActivity directly (exact ReVanced / Morphe flow).
     */
    fun openMicroGNativeLogin(ctx: Context): Boolean {
        val info = detectMicroG(ctx)
        if (!info.installed) return false
        val candidates = listOf(
            "org.microg.gms.auth.login.LoginActivity",
            "org.microg.gms.ui.SettingsActivity",
            "org.microg.gms.ui.MainActivity"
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
        return try {
            val launch = ctx.packageManager.getLaunchIntentForPackage(info.packageName)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(launch)
                true
            } else false
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Requests a native OAuth2 Bearer token for YouTube & Music straight from microG GmsCore (NO WebView!).
     */
    fun fetchOAuthTokenFromMicroG(
        activity: Activity,
        account: Account,
        onResult: (token: String?, error: String?) -> Unit
    ) {
        val main = Handler(Looper.getMainLooper())
        try {
            val am = AccountManager.get(activity)
            am.getAuthToken(
                account,
                YOUTUBE_OAUTH_SCOPE,
                Bundle(),
                activity,
                { future ->
                    try {
                        val bundle = future.result
                        val token = bundle.getString(AccountManager.KEY_AUTHTOKEN)
                        if (!token.isNullOrBlank()) {
                            AppConfig.setGoogleAccountName(activity, account.name)
                            AppConfig.setGoogleAccountType(activity, account.type)
                            AppConfig.setMicroGOAuthToken(activity, token)
                            YtExtractor.refreshAuth(activity)
                            main.post { onResult(token, null) }
                        } else {
                            // Even if microG signature-restricted OAuth token, bind the account name cleanly
                            AppConfig.setGoogleAccountName(activity, account.name)
                            AppConfig.setGoogleAccountType(activity, account.type)
                            main.post { onResult(null, "Account linked (${account.name}); microG token pending") }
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

    /**
     * Silent background token refresh for YtExtractor (called off main thread when Bearer returns 401).
     */
    fun refreshOAuthTokenBlocking(ctx: Context): String? {
        val accName = AppConfig.getGoogleAccountName(ctx)
        val accType = AppConfig.getGoogleAccountType(ctx)
        if (accName.isBlank()) return null
        return try {
            val am = AccountManager.get(ctx)
            val oldToken = AppConfig.getMicroGOAuthToken(ctx)
            if (oldToken.isNotBlank()) {
                try { am.invalidateAuthToken(accType, oldToken) } catch (_: Exception) {}
            }
            val account = Account(accName, accType)
            val fresh = am.blockingGetAuthToken(account, YOUTUBE_OAUTH_SCOPE, false)
            if (!fresh.isNullOrBlank()) {
                AppConfig.setMicroGOAuthToken(ctx, fresh)
                fresh
            } else null
        } catch (_: Exception) {
            null
        }
    }

    fun signOutAll(ctx: Context) {
        val oldToken = AppConfig.getMicroGOAuthToken(ctx)
        val accType = AppConfig.getGoogleAccountType(ctx)
        if (oldToken.isNotBlank()) {
            try {
                AccountManager.get(ctx).invalidateAuthToken(accType, oldToken)
            } catch (_: Exception) {
            }
        }
        AppConfig.clearGoogleSession(ctx)
        YtExtractor.refreshAuth(ctx)
    }

    /**
     * Clean, lightweight native microG Login Dialog (Zero WebView, Zero RAM bloat!).
     * Lists detected microG accounts for 1-tap sign-in, or launches microG's native LoginActivity.
     */
    fun showNativeMicroGDialog(
        activity: MainActivity,
        onCompleted: (Boolean) -> Unit
    ) {
        val p = AppConfig.getPalette(activity)
        val microG = detectMicroG(activity)
        val accounts = getAvailableMicroGAccounts(activity)

        val d = Dialog(activity)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = AppConfig.surfaceBg(activity, p, 24)
            val pad = AppConfig.dp(activity, 20, false)
            setPadding(pad, pad, pad, pad)
        }

        val title = TextView(activity).apply {
            text = "microG Sign-In (YouTube + Music)"
            textSize = AppConfig.sp(activity, 17.5f)
            setTextColor(p.textPrimary)
            typeface = AppConfig.getTypeface(activity, extraBold = true)
        }
        val subtitle = TextView(activity).apply {
            text = if (microG.installed) {
                "Detected: ${microG.label} (${microG.packageName})\n100% Native OAuth2 • No WebView"
            } else {
                "microG GmsCore not detected! Install ReVanced microG (GmsCore) for native Google sign-in, or use YouTube & Music ad-free without login."
            }
            textSize = AppConfig.sp(activity, 12.5f)
            setTextColor(p.textSecondary)
            setPadding(0, 8, 0, 14)
        }

        val statusTv = TextView(activity).apply {
            text = if (accounts.isNotEmpty()) {
                "Tap your microG account below:"
            } else if (microG.installed) {
                "No Google account added in microG yet. Tap 'Add Account in microG'."
            } else {
                ""
            }
            textSize = AppConfig.sp(activity, 12.5f)
            setTextColor(p.primary)
            setPadding(0, 0, 0, 10)
        }

        root.addView(title)
        root.addView(subtitle)
        if (statusTv.text.isNotBlank()) root.addView(statusTv)

        // Direct 1-tap buttons for every account already signed into microG
        accounts.forEach { acc ->
            val btnAcc = Button(activity).apply {
                text = "Sign in as ${acc.name}"
                isAllCaps = false
                background = AppConfig.roundedBg(activity, p.primary, 16)
                setTextColor(p.onPrimary)
                setOnClickListener {
                    statusTv.text = "Authenticating ${acc.name} via microG..."
                    fetchOAuthTokenFromMicroG(activity, acc) { token, err ->
                        val ok = !token.isNullOrBlank() || AppConfig.getGoogleAccountName(activity).isNotBlank()
                        Toast.makeText(
                            activity,
                            if (!token.isNullOrBlank()) "microG OAuth2 Active: ${acc.name}" else (err ?: "Linked: ${acc.name}"),
                            Toast.LENGTH_SHORT
                        ).show()
                        d.dismiss()
                        onCompleted(ok)
                    }
                }
            }
            root.addView(btnAcc, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 10 })
        }

        // System / microG Account Picker button
        val btnPick = Button(activity).apply {
            text = if (accounts.isEmpty()) "Choose / Link microG Account" else "Pick Another Account"
            isAllCaps = false
            background = AppConfig.roundedBg(activity, p.surfaceContainer, 16)
            setTextColor(p.textPrimary)
            setOnClickListener {
                activity.launchMicroGAccountPicker { picked ->
                    if (picked != null) {
                        statusTv.text = "Requesting OAuth2 token from microG..."
                        fetchOAuthTokenFromMicroG(activity, picked) { token, err ->
                            Toast.makeText(
                                activity,
                                if (!token.isNullOrBlank()) "Signed in via microG: ${picked.name}" else (err ?: "Account linked"),
                                Toast.LENGTH_SHORT
                            ).show()
                            d.dismiss()
                            onCompleted(true)
                        }
                    } else if (microG.installed) {
                        openMicroGNativeLogin(activity)
                    }
                }
            }
        }
        root.addView(btnPick, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 10 })

        // Launch microG's native LoginActivity directly (exact Vanced / Morphe style)
        if (microG.installed) {
            val btnOpenMicroG = Button(activity).apply {
                text = "Add Account in microG App"
                isAllCaps = false
                background = AppConfig.roundedBg(activity, p.surfaceContainer, 16)
                setTextColor(p.textPrimary)
                setOnClickListener {
                    val ok = openMicroGNativeLogin(activity)
                    Toast.makeText(
                        activity,
                        if (ok) "Sign in inside microG, then tap Sign in via microG here" else "Could not open microG settings",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            root.addView(btnOpenMicroG, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 10 })
        }

        val btnClose = Button(activity).apply {
            text = "Close"
            isAllCaps = false
            background = AppConfig.roundedBg(activity, 0x3364748B, 14)
            setTextColor(p.textSecondary)
            setOnClickListener {
                d.dismiss()
                onCompleted(AppConfig.isGoogleLoggedIn(activity))
            }
        }
        root.addView(btnClose, LinearLayout.LayoutParams(-1, -2))

        d.setContentView(root)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.CENTER)
            setLayout((activity.resources.displayMetrics.widthPixels * 0.52).toInt(), -2)
        }
        d.show()
    }
}
