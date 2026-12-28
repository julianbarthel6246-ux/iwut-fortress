# UniFFI + JNA native bridge
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class uniffi.iwut_core.** { *; }
-dontwarn com.sun.jna.**

# SQLCipher (net.zetetic:sqlcipher-android:4.6.1 + legacy namespace guard)
-keep class net.zetetic.** { *; }
-keep class net.sqlcipher.** { *; }

# Room generated implementations and entities
-keep class * extends androidx.room.RoomDatabase { *; }
-keep class dev.iwut.fortress.data.*_Impl { *; }
-keep @androidx.room.Entity class dev.iwut.fortress.data.** { *; }

# Jetpack Glance AppWidget receivers and providers
-keep class dev.iwut.fortress.widget.**Receiver { *; }
-keep class * extends androidx.glance.appwidget.GlanceAppWidgetReceiver { *; }
-keep class * extends androidx.glance.appwidget.GlanceAppWidget { *; }

# CameraX Camera2 reflective default provider
-keep class androidx.camera.camera2.Camera2Config$DefaultProvider { *; }

# Strip verbose and debug Android logs in Release builds
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
