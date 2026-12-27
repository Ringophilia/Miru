# The application owns this optimization for all dependencies, including Chromium.
-allowaccessmodification

# Unified Rust native core (libmiru_core.so) JNI entry points.
-keep class app.miru.nativecore.MiruNativeBridge {
    native <methods>;
}
