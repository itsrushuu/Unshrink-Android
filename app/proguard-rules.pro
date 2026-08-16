# libarchive's native side calls into these classes/methods by their exact,
# unobfuscated names (e.g. Java_me_zhanghai_android_libarchive_Archive_readNew).
# R8 renaming or stripping them breaks the JNI link at runtime, not at build time,
# so this is easy to miss until a release build crashes on first launch.
-keep class me.zhanghai.android.libarchive.** { *; }
