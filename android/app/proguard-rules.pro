# JNA (used by UniFFI bindings) and the generated bindings must survive R8.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class app.flowcam.core.** { *; }
-dontwarn java.awt.**

# JNI hot path: Rust looks this up by name.
-keep class app.flowcam.net.NativeBridge { *; }
