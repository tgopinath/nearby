# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class app.nearby.** { *** Companion; }
-keepclasseswithmembers class app.nearby.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class app.nearby.**$$serializer { *; }
# Retrofit
-keepattributes Signature, Exceptions
-keep,allowobfuscation,allowshrinking interface retrofit2.Call
-keep,allowobfuscation,allowshrinking class retrofit2.Response
-keep,allowobfuscation,allowshrinking class kotlin.coroutines.Continuation
-keep interface app.nearby.core.data.supabase.SupabaseApi { *; }
