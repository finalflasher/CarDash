# NewPipeExtractor + Rhino JS engine (reflection & dynamic evaluation)
-keep class org.schabi.newpipe.** { *; }
-dontwarn org.schabi.newpipe.**
-keep class org.mozilla.javascript.** { *; }
-dontwarn org.mozilla.javascript.**
-keep class org.mozilla.classfile.** { *; }
-dontwarn org.mozilla.classfile.**
-keep class org.jsoup.** { *; }
-dontwarn org.jsoup.**

# Legacy osmdroid refs (if any)
-keep class org.osmdroid.** { *; }
-dontwarn org.osmdroid.**

# OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Media3 / ExoPlayer
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# Keep JavaScriptInterface methods (if any WebView bridge used)
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Keep AndroidX / App classes safely while allowing full shrinking & optimization
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keep class com.car.dash.MainActivity { *; }
-keep class com.car.dash.AppConfig { *; }
-keep class com.car.dash.LiteNavCanvasView { *; }
-keep class com.car.dash.OsmMapFragment { *; }
-keep class com.car.dash.MediaHubFragment { *; }
-keep class com.car.dash.BootSplashOverlay { *; }

# Optimization passes for faster ART execution on Android 9 (SC9853i)
-optimizationpasses 5
-allowaccessmodification
-repackageclasses ''
