# JNI: имена native-методов whisper и llama должны сохраниться.
-keepclasseswithmembernames class * { native <methods>; }
-keep class com.foton.whisper.WhisperNative { *; }
-keep class com.foton.llama.LlamaNative { *; }
