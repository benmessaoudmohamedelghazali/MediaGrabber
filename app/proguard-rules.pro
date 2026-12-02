-keep class com.yausername.** { *; }
-keep class com.fasterxml.jackson.** { *; }
-dontwarn com.fasterxml.jackson.**

# JNI symbols refer to this exact package and class name.
-keep class com.mediahub.grabber.Native { *; }
