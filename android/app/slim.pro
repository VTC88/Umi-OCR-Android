# Shrink unused code, not JNI contracts, app algorithms, or ML Kit's reflective
# loading paths. Leave all names intact, including generated SDK entry points.
-dontobfuscate
-dontoptimize
-keep class ai.onnxruntime.** { *; }
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_** { *; }
-keep class app.umi.folio.** { *; }
