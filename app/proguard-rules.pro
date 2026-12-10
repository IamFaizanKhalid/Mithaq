# iroh is exposed through UniFFI bindings that the bundled native library
# looks up by name, so keep the generated surface intact.
-keep class computer.iroh.** { *; }
-dontwarn computer.iroh.**

# JNA's native dispatcher finds its own classes by name; renaming them makes
# iroh fail to bind at runtime.
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { *; }
-dontwarn com.sun.jna.**

# The app exposes a bound service and AIDL callbacks across processes.
-keep class com.iamfaizankhalid.mithaq.** extends android.app.Service { *; }
