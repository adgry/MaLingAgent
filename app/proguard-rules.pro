# kotlinx serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class cn.adgry.maling.**$$serializer { *; }
-keepclassmembers class cn.adgry.maling.** { *** Companion; }
-keepclasseswithmembers class cn.adgry.maling.** { kotlinx.serialization.KSerializer serializer(...); }

# jlatexmath（反射加载字体/XML 资源）
-keep class cn.adgry.maling.latex.** { *; }
-dontwarn org.scilab.forge.**
