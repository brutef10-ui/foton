# JNI: имена native-методов llama должны сохраниться.
-keepclasseswithmembernames class * { native <methods>; }
-keep class com.foton.llama.LlamaNative { *; }
