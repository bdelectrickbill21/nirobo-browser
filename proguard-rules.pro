# Keeps the JavaScript bridge working: the about: pages call these methods by name.
-keepattributes *JavascriptInterface*
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class org.nirobo.browser.Bridge { *; }
-keep class org.nirobo.browser.*$*Receiver { *; }
-keep public class * extends android.content.BroadcastReceiver
-keep public class * extends android.appwidget.AppWidgetProvider
-dontwarn org.jetbrains.annotations.**
