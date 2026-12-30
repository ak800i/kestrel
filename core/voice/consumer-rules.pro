# sherpa-onnx's native code reads the fields of its configuration classes and creates its result classes through JNI,
# by their names, so the shrinker cannot see that they are used. The library brings no rules of its own.
-keep class com.k2fsa.sherpa.onnx.** { *; }

# NativeMemory's native method binds to libkestrel_memory.so by its name.
-keepclasseswithmembernames class dev.kestrel.voice.NativeMemory { native <methods>; }

# And the echo canceller's to libkestrel_echo.so.
-keepclasseswithmembernames class dev.kestrel.voice.listen.SpeexEchoCanceller { native <methods>; }
