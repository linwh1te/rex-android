# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keep,includedescriptorclasses class com.tinycraft.rexandroid.**$$serializer { *; }
-keepclassmembers class com.tinycraft.rexandroid.** {
    *** Companion;
}
-keepclasseswithmembers class com.tinycraft.rexandroid.** {
    kotlinx.serialization.KSerializer serializer(...);
}
# OkHttp
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-keep class org.bouncycastle.math.ec.rfc8032.** { *; }
-keep class org.bouncycastle.math.ec.rfc7748.** { *; }
-keep class org.bouncycastle.crypto.params.Ed25519* { *; }
-keep class org.bouncycastle.crypto.params.X25519* { *; }
-keep class org.bouncycastle.crypto.signers.Ed25519* { *; }
-keep class org.bouncycastle.crypto.agreement.X25519* { *; }
-dontwarn org.openjsse.**
# JSch: algorithms are loaded by class name; optional integrations are absent on Android.
-keep class com.jcraft.jsch.** { *; }
-dontwarn com.jcraft.jsch.**
-dontwarn org.bouncycastle.**
-keep class org.bouncycastle.math.ec.rfc8032.** { *; }
-keep class org.bouncycastle.math.ec.rfc7748.** { *; }
-keep class org.bouncycastle.crypto.params.Ed25519* { *; }
-keep class org.bouncycastle.crypto.params.X25519* { *; }
-keep class org.bouncycastle.crypto.signers.Ed25519* { *; }
-keep class org.bouncycastle.crypto.agreement.X25519* { *; }
-dontwarn org.newsclub.**
-dontwarn com.sun.jna.**
-dontwarn org.slf4j.**
-dontwarn org.apache.logging.log4j.**
-dontwarn org.ietf.jgss.**
-dontwarn javax.security.auth.**
