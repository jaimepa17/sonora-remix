-keep, includedescriptorclasses class org.rustls.platformverifier.** { *; }
-keep class com.sun.jna.** { *; }
-keep class uniffi.sonora_android_core.** { *; }
-keep class io.github.jaimepa17.sonoraremix.core.NativeBridge { *; }
-keepclassmembers class io.github.jaimepa17.sonoraremix.auth.PoTokenMinter$Bridge {
    @android.webkit.JavascriptInterface <methods>;
}
-dontwarn com.sun.jna.**
-keep class io.github.jaimepa17.sonoraremix.MainActivity* { *; }
-keep class io.github.jaimepa17.sonoraremix.offline.DownloadWorker { *; }
-keep class io.github.jaimepa17.sonoraremix.widget.** { *; }
-keep class io.github.jaimepa17.sonoraremix.playback.SonoraMediaService { *; }
-keep class * extends androidx.room.RoomDatabase { *; }
-keep class * extends androidx.room.RoomDatabase$Callback { *; }
-keep class androidx.work.impl.WorkDatabase_Impl { *; }
-keep class * extends androidx.work.ListenableWorker { public <init>(...); }
-keep class * extends androidx.startup.Initializer { *; }
-keep class androidx.work.** { *; }
-keep class androidx.glance.** { *; }
-keep class androidx.datastore.preferences.protobuf.** { *; }
