# Copyright (c) 2026 Xrezt-Hub. All rights reserved.
# Proprietary and confidential.

# Preserve kotlinx.serialization generated serializers for com.saltos.mcengine models
-keep,includedescriptorclasses class com.saltos.mcengine.**$$serializer { *; }
-keepclassmembers class com.saltos.mcengine.** {
    *** Companion;
}
-keepclasseswithmembers class com.saltos.mcengine.** {
    kotlinx.serialization.KSerializer serializer(...);
}
