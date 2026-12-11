# JNI: имена native-методов llama должны сохраниться.
-keepclasseswithmembernames class * { native <methods>; }
-keep class com.foton.llama.LlamaNative { *; }
-keep class com.foton.llama.TextListener { *; }
-keep class com.foton.llama.ProgressListener { *; }
