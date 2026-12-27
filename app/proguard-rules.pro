# Keep exact JNI bridge required by upstream libmozc.so
-keep class com.google.android.apps.inputmethod.libs.mozc.session.MozcJni {
    *;
}

# Keep exact JNI bridge required by on-device Zenzai llama.cpp (libzenzai_llama.so)
-keep class io.github.miniime.keyboard.engine.ZenzaiJni {
    *;
}

# Keep generated Mozc protobuf classes used across JNI
-keep class org.mozc.android.inputmethod.japanese.protobuf.** { *; }

# Keep kotlinx.serialization models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class io.github.miniime.keyboard.**$$serializer { *; }
-keepclassmembers class io.github.miniime.keyboard.** {
    *** Companion;
}
-keepclasseswithmembers class io.github.miniime.keyboard.** {
    kotlinx.serialization.KSerializer serializer(...);
}
