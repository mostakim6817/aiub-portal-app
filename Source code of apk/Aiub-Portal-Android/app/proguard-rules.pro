# Network & HTML parsing
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.jsoup.**
-keep class org.jsoup.** { *; }

# Tesseract & Leptonica JNI bindings
-keep class com.googlecode.tesseract.android.** { *; }
-keep class com.googlecode.leptonica.android.** { *; }
-dontwarn com.googlecode.**

# Tink compile-only annotations
-dontwarn com.google.errorprone.annotations.**

# WebView JS Bridges
-keepattributes JavascriptInterface
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.alphax.aiubportal.ui.portal.AiubAndroidBridge { *; }
-keep class com.alphax.aiubportal.ui.portal.PdfViewerBridge { *; }
