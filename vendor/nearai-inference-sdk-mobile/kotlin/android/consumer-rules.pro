# Nothing to keep: the SDK generates no code, and its glue and modules are resources read by name. The library's packages are kept so
# the public API an app calls survives the app's own shrinker as written. Add a rule for androidx.javascriptengine only if the
# minified instrumented run shows it needs one (design doc, section 3.1).
-keep class ai.teemoon.nearai.** { *; }
-keep class ai.teemoon.sigstore.** { *; }
# Nimbus JOSE+JWT carries Gson, whose classes name annotations that its jar leaves out. An app usually has them from Guava; one that hasn't must
# not fail to shrink for them. Nothing reads them at run time.
-dontwarn com.google.errorprone.annotations.**
