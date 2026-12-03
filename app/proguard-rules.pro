# ProGuard / R8 rules for TG WS Proxy (com.requiemsystems.tgwsproxy)
# Keep R8 shrinking & optimization while disabling class/method obfuscation (open-source app, reduces AV/Play Protect false positives)
-dontobfuscate

# Android components
-keep class com.requiemsystems.tgwsproxy.MainActivity { *; }
-keep class com.requiemsystems.tgwsproxy.ProxyService { *; }
-keep class com.requiemsystems.tgwsproxy.ProxyTileService { *; }
-keep class com.requiemsystems.tgwsproxy.BootReceiver { *; }
-keep class androidx.core.content.FileProvider { *; }

# OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# DataStore & Protobuf
-keep class androidx.datastore.** { *; }
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite {
    <fields>;
}

# Kotlin Coroutines
-dontwarn kotlinx.coroutines.**
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}
