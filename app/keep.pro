# The speech libraries' native code looks these up by name.
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keepclasseswithmembernames class dev.roland.recorder.transcribe.** { native <methods>; }

# Optional parts of commons-compress that the app doesn't use.
-dontwarn org.apache.commons.compress.**
-dontwarn org.tukaani.xz.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.brotli.dec.**
-dontwarn org.objectweb.asm.**
