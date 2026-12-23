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

# Keep MediaPipe Tasks Vision JNI/native bridge classes intact
-keep class com.google.mediapipe.** { *; }
-dontwarn com.google.mediapipe.**

# Keep Google ARCore SDK native/JNI classes intact
-keep class com.google.ar.core.** { *; }
-dontwarn com.google.ar.core.**
