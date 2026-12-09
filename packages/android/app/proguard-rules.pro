# Keep the JavaScript bridge surfaces; the pages bind them dynamically.
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault
-keepclassmembers class ai.opencode.android.Bridge {
    @android.webkit.JavascriptInterface <methods>;
}

# JNI resolves this class and its native methods by their source names.
-keep class ai.opencode.android.OpenCodePtyNative { *; }
