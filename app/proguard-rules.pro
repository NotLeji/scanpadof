# Keep Room 3 entities & FTS constructors
-keepclassmembers class com.leji.scanpadof.data.** { *; }
# ML Kit already bundles consumer ProGuard rules; suppress optional missing warnings
-dontwarn com.google.errorprone.annotations.**
