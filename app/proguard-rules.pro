# Keep kotlinx.serialization generated serializers and annotations
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.ansu.ai.core.model.**$$serializer { *; }
-keepclassmembers class com.ansu.ai.core.model.** {
    *** Companion;
}
-keepclasseswithmembers class com.ansu.ai.core.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep OkHttp / Room metadata
-dontwarn okhttp3.**
-dontwarn okio.**
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.paging.**

# Keep WebView JS bridge methods
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
