# Keep rules for kotlinx.serialization and PebbleKitAndroid2 models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.keepebble.core.**$$serializer { *; }
-keepclassmembers class com.keepebble.core.** {
    *** Companion;
}
