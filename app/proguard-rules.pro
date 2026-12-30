# FreezerX R8 / ProGuard Obfuscation & Keep Rules
-optimizationpasses 5
-allowaccessmodification
-repackageclasses 'f.x'
-flattenpackagehierarchy 'f.x'

# Keep kotlinx.serialization serializers & @Serializable models (ConfigCodec, RuntimeSnapshot, IPC)
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-keep,includedescriptorclasses class dev.freezerx.common.**$$serializer { *; }
-keepclassmembers class dev.freezerx.common.** {
    *** Companion;
}
-keepclasseswithmembers class dev.freezerx.common.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep enum dev.freezerx.common.** { *; }

# Keep LSPosed / Xposed module entry point (loaded reflectively via assets/xposed_init)
-keep public class dev.freezerx.app.XposedInit {
    public <init>();
    public void handleLoadPackage(...);
}

# Keep Android components declared in AndroidManifest.xml
-keep public class dev.freezerx.app.ui.MainActivity { *; }
-keep public class dev.freezerx.app.power.PowerMonitorService { *; }
-keep public class dev.freezerx.app.power.NotificationActionReceiver { *; }
-keep public class dev.freezerx.app.power.BootReceiver { *; }
-keep public class dev.freezerx.app.channel.ModuleProvider { *; }
-keep public class dev.freezerx.app.power.FreezerTileService { *; }

# Suppress harmless warnings from compileOnly Xposed API
-dontwarn de.robv.android.xposed.**
-dontwarn android.app.**
