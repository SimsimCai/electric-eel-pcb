# Koog discovers these suspend tools and argument names from Kotlin metadata.
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,Signature,InnerClasses,EnclosingMethod
-keep class kotlin.Metadata { *; }
-keep class lab.rcprobe.BoardTools { *; }
-keep @interface ai.koog.agents.core.tools.annotations.** { *; }

# The WebView bridge entry points are invoked by name from the offline engine.
-keepclassmembers class lab.rcprobe.** {
    @android.webkit.JavascriptInterface <methods>;
}

# Ktor's optional IntelliJ debugger probe catches their absence on Android.
-dontwarn java.lang.management.ManagementFactory
-dontwarn java.lang.management.RuntimeMXBean
