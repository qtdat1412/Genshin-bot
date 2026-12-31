# GenshinBot Release ProGuard / R8 Rules
# Keep Android components, enums serialized to SharedPreferences/JSON, and data models intact.

-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod

# Android entry points declared in AndroidManifest.xml
-keep public class com.genshin.bot.MainActivity
-keep public class com.genshin.bot.PanelBgPickerActivity
-keep public class com.genshin.bot.ScreenCapturePermissionActivity
-keep public class com.genshin.bot.FloatingOverlayService
-keep public class com.genshin.bot.BotAccessibilityService
-keep public class com.genshin.bot.ScreenCaptureService

# Keep all enum names & valueOf() used by SharedPreferences, Intent extras, and JSON backup
-keepclassmembers enum com.genshin.bot.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keep enum com.genshin.bot.** { *; }

# Keep configuration, backup, catalog, custom rotation, live Q, multi-tap, domain claim, and runtime models
-keep class com.genshin.bot.AutoStopConfig { *; }
-keep class com.genshin.bot.BatteryReading { *; }
-keep class com.genshin.bot.BotConfigSnapshot { *; }
-keep class com.genshin.bot.BurstCheckResult { *; }
-keep class com.genshin.bot.BurstMeasurement { *; }
-keep class com.genshin.bot.BurstThresholds { *; }
-keep class com.genshin.bot.CatalogItem { *; }
-keep class com.genshin.bot.CustomRotation { *; }
-keep class com.genshin.bot.DomainFarmConfig { *; }
-keep class com.genshin.bot.EmergencyKeyConfig { *; }
-keep class com.genshin.bot.HumanizedInputConfig { *; }
-keep class com.genshin.bot.JoystickPushPlan { *; }
-keep class com.genshin.bot.LearnedBurstSample { *; }
-keep class com.genshin.bot.MultiTapConfig { *; }
-keep class com.genshin.bot.OverlayGeometry { *; }
-keep class com.genshin.bot.OverlayPrefsState { *; }
-keep class com.genshin.bot.OverlaySafeInsets { *; }
-keep class com.genshin.bot.PreflightCheckItem { *; }
-keep class com.genshin.bot.PreflightInput { *; }
-keep class com.genshin.bot.PreflightReport { *; }
-keep class com.genshin.bot.ResinAction { *; }
-keep class com.genshin.bot.ResinBudgetConfig { *; }
-keep class com.genshin.bot.ResinPlan { *; }
-keep class com.genshin.bot.RotationStep { *; }
-keep class com.genshin.bot.ScreenMetrics { *; }
-keep class com.genshin.bot.SessionLiveSnapshot { *; }
-keep class com.genshin.bot.SmartSkipLootConfig { *; }
-keep class com.genshin.bot.TapStep { *; }
-keep class com.genshin.bot.TeamSlotMapping { *; }
-keep class com.genshin.bot.ThermalBatteryConfig { *; }
-keep class com.genshin.bot.WoodcuttingConfig { *; }
-keep class com.genshin.bot.BgiTreeBox { *; }
-keep class com.genshin.bot.BgiLetterboxTransform { *; }
-keep class com.genshin.bot.TemplateMatchResult { *; }
-keep class com.genshin.bot.VisionTemplateMeta { *; }

# Keep ONNX Runtime Android JNI classes & native bindings
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
