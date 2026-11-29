# Keep app classes (including WebView @JavascriptInterface bridges & internal data models)
-keep class it.mio.iptv.** { *; }

# Keep LibVLC classes & native JNI callbacks intact
-keep class org.videolan.libvlc.** { *; }
-dontwarn org.videolan.libvlc.**

# Keep WebView JavaScript interfaces
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Keep Material3 Expressive reflection hook used for filter chips width animation
-keepclassmembers class com.google.android.material.button.MaterialButton {
    public void setWidthChangeMax(int);
}

# Keep Media3 / ExoPlayer classes (HLS, DASH, DRM, extractors, codecs)
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# Optional transitive classes referenced by Coil/OkHttp/LibVLC
-dontwarn coil.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.**
-dontwarn kotlin.reflect.**
-dontwarn java.lang.invoke.**
-ignorewarnings
