# ONNX Runtime's native code finds its Java classes, their constructors and their fields through JNI, by their names, so
# the shrinker cannot see that they are used. The library brings no rules of its own.
-keep class ai.onnxruntime.** { *; }
