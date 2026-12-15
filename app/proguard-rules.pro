# Shizuku.newProcess is private in the API and called by reflection (ShizukuSetup).
-keep class rikka.shizuku.Shizuku { *; }
-keep class rikka.shizuku.ShizukuRemoteProcess { *; }
-keep class moe.shizuku.server.** { *; }

# MapLibre's native code calls into its Java classes by name; keep all of it intact
# rather than relying on the library's partial rules.
-keep class org.maplibre.** { *; }
-keep interface org.maplibre.** { *; }
