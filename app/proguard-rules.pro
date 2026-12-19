# MediaGrabber ProGuard/R8 Rules
# PR 7: Comprehensive rules for release builds

# Keep native methods
-keepclasseswithmembernames class * {
    native <methods>;
}

# Keep Room entities and DAOs
-keep class com.mediahub.grabber.data.entity.** { *; }
-keep class com.mediahub.grabber.data.dao.** { *; }
-keep class * extends androidx.room.RoomDatabase { *; }

# Keep data classes used in JSON serialization
-keep class com.mediahub.grabber.Job { *; }
-keep class com.mediahub.grabber.JobStatus { *; }
-keep class com.mediahub.grabber.Kind { *; }
-keep class com.mediahub.grabber.FormatRow { *; }

# Keep YouTube-DL library
-keep class com.yausername.youtubedl_android.** { *; }
-keep class com.yausername.ffmpeg.** { *; }
-keep class com.yausername.aria2c.** { *; }

# Keep Media3/ExoPlayer
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# Keep WebView bridge methods
-keepclassmembers class com.mediahub.grabber.WebHomeActivity {
    public *;
}
-keepclassmembers class com.mediahub.grabber.MainActivity {
    public *;
}

# Keep Kotlin metadata for reflection
-keep class kotlin.Metadata { *; }
-dontwarn kotlin.reflect.jvm.internal.**

# Keep coroutines
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}

# Keep Parcelable
-keepclassmembers class * implements android.os.Parcelable {
    public static final android.os.Parcelable$Creator CREATOR;
}

# Keep Serializable
-keepclassmembers class * implements java.io.Serializable {
    static final long serialVersionUID;
    private static final java.io.ObjectStreamField[] serialPersistentFields;
    !static !transient <fields>;
    !private <fields>;
    !private <methods>;
    private void writeObject(java.io.ObjectOutputStream);
    private void readObject(java.io.ObjectInputStream);
    java.lang.Object writeReplace();
    java.lang.Object readResolve();
}

# Jackson/Gson (if used for JSON)
-keep class com.fasterxml.jackson.** { *; }
-keep class org.codehaus.jackson.** { *; }
-dontwarn com.fasterxml.jackson.**

# Guava
-dontwarn com.google.common.**
-keep class com.google.common.** { *; }

# Commons IO / Compress / Lang
-dontwarn org.apache.commons.**
-keep class org.apache.commons.** { *; }

# Keep BuildConfig
-keep class com.mediahub.grabber.BuildConfig { *; }

# Enums
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Annotations
-keepattributes *Annotation*
-keepattributes Signature
-keepattributes Exceptions
