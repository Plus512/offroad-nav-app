# ════════════════════════════════════════════
# الدليلة — محاكي الطيران — ProGuard/R8 Rules
# ════════════════════════════════════════════

-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# ── MapLibre Native ──
-keep class org.maplibre.android.** { *; }
-dontwarn org.maplibre.android.**

# ── OkHttp ──
-dontwarn okhttp3.**
-dontwarn okio.**

-assumenosideeffects class android.util.Log {
    public static int d(...);
    public static int v(...);
}
