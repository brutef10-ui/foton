# JNI: имена native-методов whisper должны сохраниться.
-keepclasseswithmembernames class * { native <methods>; }
-keep class com.foton.whisper.WhisperNative { *; }
