# Keep native TinyASR JNI bridge methods
-keep class com.yt2txt.app.asr.TinyAsrNative { *; }
-keep class com.yt2txt.app.asr.TinyAsrNative$** { *; }

# Keep youtubedl-android classes
-keep class com.yausername.youtubedl_android.** { *; }
-dontwarn com.yausername.youtubedl_android.**

# Keep Kotlinx Serialization models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
