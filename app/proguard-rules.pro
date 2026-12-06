-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# kotlinx.serialization
-keep class dev.vis.booru.data.** { *; }
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> { static <1>$Companion Companion; }
-if @kotlinx.serialization.Serializable class ** { static **$* *; }
-keepclassmembers class <2>$<3> { kotlinx.serialization.KSerializer serializer(...); }
-if @kotlinx.serialization.Serializable class **
-keepclasseswithmembers class <1> { kotlinx.serialization.KSerializer serializer(...); }

# ML Kit (Gemini Nano via the Prompt API) finds its parts by reflection: keep their no-arg constructors.
-keep class com.google.mlkit.** { *; }
-keep class * implements com.google.firebase.components.ComponentRegistrar { <init>(); }
-keepclassmembers class * implements com.google.firebase.components.ComponentRegistrar { <init>(); }

# LiteRT-LM (on-device Gemma) is driven from native code and serialises with Gson; keep it whole.
-keep class com.google.ai.edge.litertlm.** { *; }
-keep class com.google.gson.** { *; }

# LiteRT brings in Play's AI delivery, which starts WorkManager at launch. WorkManager's Room
# database is created by reflection from its generated *_Impl class: keep those.
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keep class androidx.work.impl.WorkDatabase_Impl { *; }
-keep class androidx.work.impl.** { *; }
