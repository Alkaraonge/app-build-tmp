# جسر الواجهة: أي اسم دالة يُستدعى من جافاسكربت يجب ألا يُختصر
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.ahmed.aradio.MainActivity { *; }
-keep class com.ahmed.aradio.MainActivity$* { *; }
-keep class com.ahmed.aradio.PlayerService { *; }
-keep class androidx.webkit.** { *; }
-dontwarn androidx.webkit.**
