# Keep line numbers so crash logs are readable
-keepattributes SourceFile,LineNumberTable

# Nothing Glyph SDK talks to a system service through AIDL, keep it as is
-keep class com.nothing.** { *; }
-keep interface com.nothing.** { *; }
-dontwarn com.nothing.**
-dontwarn com.nothinglondon.**

# Vosk (offline speech) calls its native library through JNA, which looks classes up by name
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class org.vosk.** { *; }
-dontwarn java.awt.**
-dontwarn com.sun.jna.**
