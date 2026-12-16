# RedReader (Rust port) ProGuard rules.
# -dontobfuscate matches the original RedReader release policy
# (obfuscation deliberately off; CI greps kept it in the Java app).

-dontobfuscate

# Keep the JNI entry point and its host class intact.
-keepclasseswithmembernames class * {
    native <methods>;
}
-keep class org.quantumbadger.redreader.RustCore { *; }

# kotlinx.coroutines / AndroidX keep rules (minimal; release path is
# exercised by CI).
-dontwarn kotlinx.coroutines.**
-dontwarn org.conscrypt.**
-keepattributes *Annotation*, InnerClasses, EnclosingMethod
