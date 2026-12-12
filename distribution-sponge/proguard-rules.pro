# The main JAR's rules (distribution/proguard-rules.pro) with the Sponge JAR's relocated package names.
# Shrink only: no renaming and no bytecode optimization.
-dontobfuscate
-dontoptimize

# Reflection (Lamp, Gson) and readable stack traces need these.
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*,MethodParameters,Exceptions,SourceFile,LineNumberTable

# All of our own code, whole. Lamp and Gson load commands and data classes reflectively.
# The relocated libraries under sponge.libs are shrunk like any other library.
-keep class !gg.flyte.pluginportal.sponge.libs.**,gg.flyte.pluginportal.** { *; }

# Relocation leaves Kotlin metadata naming the old kotlin/ packages. Only kotlin-reflect reads it, and nothing
# here uses kotlin-reflect, so ProGuard passes the metadata through instead of checking it.
-dontprocesskotlinmetadata

# Lamp detects Kotlin classes and suspend functions with Class.forName.
-keep class gg.flyte.pluginportal.sponge.libs.kotlin.Metadata { *; }
-keep interface gg.flyte.pluginportal.sponge.libs.kotlin.coroutines.Continuation

# Class.getEnumConstants() (Lamp enum arguments, Gson) calls values() reflectively.
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# mclo.gs API responses are filled by Gson.
-keepclassmembers class gg.flyte.pluginportal.sponge.libs.mclogs.api.response.** {
    <fields>;
    <init>();
}

# Gson's own rules (META-INF/proguard/gson.pro), for the relocated package.
-keep class gg.flyte.pluginportal.sponge.libs.gson.reflect.TypeToken
-keep class * extends gg.flyte.pluginportal.sponge.libs.gson.reflect.TypeToken
-keepclassmembers class * extends gg.flyte.pluginportal.sponge.libs.gson.TypeAdapter { <init>(); }
-keepclassmembers class * implements gg.flyte.pluginportal.sponge.libs.gson.TypeAdapterFactory { <init>(); }
-keepclassmembers class * implements gg.flyte.pluginportal.sponge.libs.gson.JsonSerializer { <init>(); }
-keepclassmembers class * implements gg.flyte.pluginportal.sponge.libs.gson.JsonDeserializer { <init>(); }
-keepclassmembers class * { @gg.flyte.pluginportal.sponge.libs.gson.annotations.SerializedName <fields>; }

# Compile-time nullability annotations; excluded from the JAR on purpose (see shadowJar).
-dontwarn org.jetbrains.annotations.**
# Gson names these compile-time annotations; the main JAR finds them through the Spigot API, this one has no such library.
-dontwarn com.google.errorprone.annotations.**
# Kotlin stdlib bytecode names these JVM typealiases (java.util.concurrent.atomic.*) as classes.
-dontwarn gg.flyte.pluginportal.sponge.libs.kotlin.concurrent.atomics.**

# Sponge API 22 is Java 25 bytecode, newer than this ProGuard reads, so it is not a library here.
# The Sponge adapter is our code and kept whole; only its references to Sponge's own classes go unchecked.
-dontwarn org.spongepowered.**
-dontwarn org.apache.logging.log4j.**
-dontwarn com.google.inject.**
-dontwarn org.apache.maven.artifact.**
