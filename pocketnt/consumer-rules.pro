# PocketNT classes are reached through the merged manifest and internal
# reflection-free callbacks; keep the embedded engine intact for release builds.
-keep class com.pocketnt.app.** { *; }
