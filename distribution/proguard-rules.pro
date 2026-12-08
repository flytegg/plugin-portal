# Shrink only: no renaming and no bytecode optimization.
-dontobfuscate
-dontoptimize

# Reflection (Lamp, Gson) and readable stack traces need these.
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*,MethodParameters,Exceptions,SourceFile,LineNumberTable

# All of our own code, whole. Lamp and Gson load commands and data classes reflectively.
# The relocated libraries under libs/ are shrunk like any other library.
-keep class !gg.flyte.pluginportal.libs.**,gg.flyte.pluginportal.** { *; }

# Lamp detects Kotlin classes and suspend functions with Class.forName.
-keep class kotlin.Metadata { *; }
-keep interface kotlin.coroutines.Continuation

# Class.getEnumConstants() (Lamp enum arguments, Gson) calls values() reflectively.
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# mclo.gs API responses are filled by Gson.
-keepclassmembers class gs.mclo.api.response.** {
    <fields>;
    <init>();
}

# Gson's own rules (META-INF/proguard/gson.pro), for the relocated package.
-keep class gg.flyte.pluginportal.libs.gson.reflect.TypeToken
-keep class * extends gg.flyte.pluginportal.libs.gson.reflect.TypeToken
-keepclassmembers class * extends gg.flyte.pluginportal.libs.gson.TypeAdapter { <init>(); }
-keepclassmembers class * implements gg.flyte.pluginportal.libs.gson.TypeAdapterFactory { <init>(); }
-keepclassmembers class * implements gg.flyte.pluginportal.libs.gson.JsonSerializer { <init>(); }
-keepclassmembers class * implements gg.flyte.pluginportal.libs.gson.JsonDeserializer { <init>(); }
-keepclassmembers class * { @gg.flyte.pluginportal.libs.gson.annotations.SerializedName <fields>; }

# Compile-time nullability annotations; excluded from the JAR on purpose (see shadowJar).
-dontwarn org.jetbrains.annotations.**
# Kotlin stdlib bytecode names these JVM typealiases (java.util.concurrent.atomic.*) as classes.
# Nothing here uses the experimental atomics API, so the referencing code is removed.
-dontwarn kotlin.concurrent.atomics.**

# Sponge API 22 is Java 25 bytecode, newer than this ProGuard reads, so it is not a library here.
# The Sponge adapter is our code and kept whole; only its references to Sponge's own classes go unchecked.
-dontwarn org.spongepowered.**
-dontwarn org.apache.logging.log4j.**
-dontwarn com.google.inject.**
-dontwarn org.apache.maven.artifact.**
