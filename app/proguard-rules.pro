# Fasih keeps its own classes un-obfuscated: the TTS service, the JNI bridge
# (TTSEngine and friends are called from native code by name) and the
# settings screens are all looked up by name.
-keep class org.pbt.fasih.** { *; }

# ONNX Runtime and the Barq diacritizer are reached through JNI.
-keep class ai.onnxruntime.** { *; }
-keep class com.microsoft.onnxruntime.** { *; }
-keep class com.planetblindtech.barq.** { *; }

-dontwarn com.android.org.conscrypt.SSLParametersImpl
-dontwarn org.apache.harmony.xnet.provider.jsse.SSLParametersImpl
-dontwarn ai.onnxruntime.**
-dontwarn com.microsoft.onnxruntime.**
