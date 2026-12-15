# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# Gson rules
-keep class com.google.gson.** { *; }
-keepattributes Signature
-keepattributes *Annotation*

# Domain models
-keep class com.sameerasw.airsync.domain.model.** { *; }

# Data Layer
-keep class com.sameerasw.airsync.data.** { *; }

# Ktor & SLF4J missing classes on Android
-dontwarn java.lang.management.ManagementFactory
-dontwarn java.lang.management.RuntimeMXBean
-dontwarn org.slf4j.impl.StaticLoggerBinder
# Shizuku clipboard user service (instantiated by name in a shell-uid process)
-keep class com.sameerasw.airsync.shizuku.** { *; }
-keep class android.content.IOnPrimaryClipChangedListener** { *; }
# Strip debug/verbose logging from release builds: these logs include full message payloads
# (clipboard text, notification content) and run on every sync message.
-assumenosideeffects class android.util.Log {
    public static int d(...);
    public static int v(...);
}
