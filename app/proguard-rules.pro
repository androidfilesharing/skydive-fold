-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
-keep class com.skydive.fold.core.** { *; }
-keep class com.skydive.fold.service.** { *; }
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keep class com.skydive.fold.core.llm.LlamaNative { *; }
-keep class org.webrtc.** { *; }
-dontwarn org.webrtc.**
-keepclasseswithmembers,includedescriptorclasses class org.jni_zero.** {
    @org.jni_zero.CalledByNative *;
}
-dontwarn org.jni_zero.**
-keep class rikka.shizuku.** { *; }
-dontwarn rikka.shizuku.**
-keepclassmembers class * {
    @kotlinx.serialization.SerialName <fields>;
}
-keep,includedescriptorclasses class com.skydive.fold.**$$serializer { *; }
-keepclassmembers class com.skydive.fold.** {
    *** Companion;
}
-keepclasseswithmembers class com.skydive.fold.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
