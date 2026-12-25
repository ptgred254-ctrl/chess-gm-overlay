# Giữ các class AI runtime & UCI bridge
-keep class org.tensorflow.lite.** { *; }
-keep class ai.onnxruntime.** { *; }
-keepattributes *Annotation*,Signature
-dontwarn org.tensorflow.lite.**
-dontwarn ai.onnxruntime.**
