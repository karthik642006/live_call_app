# Add project specific ProGuard rules here.
# Keep WebRTC native/JNI classes and Firestore model classes intact in release builds.
-keep class org.webrtc.** { *; }
-dontwarn org.webrtc.**

-keepattributes Signature, InnerClasses, EnclosingMethod
-keepattributes *Annotation*

-keep @androidx.annotation.Keep class * { *; }
-keepclassmembers class * {
    @androidx.annotation.Keep <fields>;
    @androidx.annotation.Keep <methods>;
}
-keepclassmembers class com.google.firebase.firestore.** { *; }
