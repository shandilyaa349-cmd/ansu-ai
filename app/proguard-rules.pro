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

# Keep enum values/valueOf used by SettingsStore and Room mappers
-keepclassmembers enum com.ansu.ai.core.model.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Suppress benign warnings from optional transitive annotations/coroutines/Compose
-dontwarn java.lang.instrument.**
-dontwarn javax.annotation.**
-dontwarn kotlin.Metadata

