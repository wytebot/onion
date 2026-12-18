# JNI looks these up by name.
-keep class com.dfox.onion.audio.NativeBridge { *; }
-keepclasseswithmembernames class * { native <methods>; }
