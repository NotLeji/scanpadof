# Keep Room 3 entities & FTS constructors
-keepclassmembers class com.leji.scanpadof.data.** { *; }
# Keep ML Kit Play Services vision/scanner reflection targets under R8 full mode
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.errorprone.annotations.**
