# ONLY the separate test harness: JUnit reflection requires stable names,
# methods and runtime annotations. Drop unused compiler annotations.
-dontoptimize
-dontobfuscate
-keep class app.umi.folio.** { *; }
-keep class androidx.test.** { *; }
-keep class org.junit.** { *; }
-keep class junit.** { *; }
-keepattributes *Annotation*
# Error Prone 2.18's unused IncompatibleModifiers annotation retains a deprecated
# member backed by the javac-only Modifier enum. No Android runtime path uses it.
-dontwarn javax.lang.model.element.Modifier
