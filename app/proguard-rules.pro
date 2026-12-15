# Shizuku.newProcess is private in the API and called by reflection (ShizukuSetup).
-keep class rikka.shizuku.Shizuku { *; }
-keep class rikka.shizuku.ShizukuRemoteProcess { *; }
-keep class moe.shizuku.server.** { *; }
