# Keep Room 3 entities & FTS constructors
-keepclassmembers class com.leji.scanpadof.data.** { *; }
# Keep ONNX Runtime JNI & wrapper classes under R8 full mode
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
-dontwarn com.google.errorprone.annotations.**
