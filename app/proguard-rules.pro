# PdfBox-Android
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
-keep class org.bouncycastle.** { *; }
-dontwarn com.tom_roush.pdfbox.**
-dontwarn com.tom_roush.fontbox.**
-dontwarn org.bouncycastle.**

# ML Kit Text Recognition
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_text_common.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**

# Room & Domain Models
-keep class com.resyst.qscan.data.local.db.** { *; }
-keep class com.resyst.qscan.domain.model.** { *; }
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# Self-updater: receivers/service/worker are instantiated by name from the manifest / WorkManager
-keep class com.resyst.qscan.update.InstallReceiver { *; }
-keep class com.resyst.qscan.update.PackageReplacedReceiver { *; }
-keep class com.resyst.qscan.update.UpdateService { *; }
-keep class com.resyst.qscan.update.UpdateCheckWorker { *; }
