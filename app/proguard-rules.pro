# Keep line numbers so crash logs are readable
-keepattributes SourceFile,LineNumberTable

# Nothing Glyph SDK talks to a system service through AIDL, keep it as is
-keep class com.nothing.** { *; }
-keep interface com.nothing.** { *; }
-dontwarn com.nothing.**
-dontwarn com.nothinglondon.**
