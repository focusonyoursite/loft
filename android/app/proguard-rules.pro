# Loft for Android — R8 / ProGuard release rules

# Preserve line numbers and anonymized source file names for crash diagnostics
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault,Signature,InnerClasses,EnclosingMethod

# Keep AndroidManifest entrypoints
-keep public class app.loft.android.MainActivity { *; }
-keep public class app.loft.android.service.LoftAccessibilityService { *; }

# Keep Kotlin metadata for Compose / runtime inspection
-keep class kotlin.Metadata { *; }

# Keep kotlinx.serialization companions/serializers when used
-keepattributes *Annotation*,InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class app.loft.android.**$$serializer { *; }
-keepclassmembers class app.loft.android.** {
    *** Companion;
}
-keepclasseswithmembers class app.loft.android.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# OkHttp / Okio optional platform backends probed dynamically at runtime
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
