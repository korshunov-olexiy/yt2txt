# Keep native TinyASR JNI bridge methods
-keep class com.yt2txt.app.asr.TinyAsrNative { *; }
-keep class com.yt2txt.app.asr.TinyAsrNative$** { *; }

# Keep NewPipeExtractor JS runtime classes
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter
-dontwarn org.mozilla.javascript.tools.**

# Keep Kotlinx Serialization models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
