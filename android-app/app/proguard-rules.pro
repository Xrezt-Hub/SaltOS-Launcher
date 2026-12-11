# Copyright (c) 2026 Xrezt-Hub. All rights reserved.
# Proprietary and confidential.

# Preserve JNI entry points for Rust core-native (libsaltos_core.so)
-keep class com.saltos.launcher.nativebridge.NativeBridge {
    public static native <methods>;
}

# Preserve kotlinx.serialization generated serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.saltos.launcher.**$$serializer { *; }
-keepclassmembers class com.saltos.launcher.** {
    *** Companion;
}
-keepclasseswithmembers class com.saltos.launcher.** {
    kotlinx.serialization.KSerializer serializer(...);
}
