# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class starguide.**$$serializer { *; }
-keepclassmembers class starguide.** { *** Companion; }
-keepclasseswithmembers class starguide.** { kotlinx.serialization.KSerializer serializer(...); }
# Astronomy Engine uses reflection-free code; keep public API names for stack traces
-keepnames class io.github.cosinekitty.astronomy.** { *; }
