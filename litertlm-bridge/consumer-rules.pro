# LiteRT-LM is called from native code by class and method name (JNI callbacks, message
# construction), and it ships no consumer rules of its own.
-keep class com.google.ai.edge.litertlm.** { *; }
-keep class com.flockyou.litertlm.** { *; }
# Tool calling uses kotlin-reflect; this app does not use tools.
-dontwarn kotlin.reflect.jvm.**
-dontwarn com.google.ai.edge.litertlm.**
