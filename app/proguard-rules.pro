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

# Keep Android components declared in AndroidManifest.xml
-keep public class dev.freezerx.app.ui.MainActivity { *; }
-keep public class dev.freezerx.app.power.PowerMonitorService { *; }
-keep public class dev.freezerx.app.power.NotificationActionReceiver { *; }
-keep public class dev.freezerx.app.power.BootReceiver { *; }
-keep public class dev.freezerx.app.channel.ModuleProvider { *; }
-keep public class dev.freezerx.app.power.FreezerTileService { *; }
-keep public class dev.freezerx.app.power.FreezerWidgetProvider { *; }
-keep public class dev.freezerx.app.power.WidgetActionReceiver { *; }

-dontwarn android.app.**
