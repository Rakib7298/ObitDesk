# Keep UniFFI JNA native interface and callback classes intact under R8.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class uniffi.orbit_uniffi.** { *; }
