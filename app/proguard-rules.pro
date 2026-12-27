# No build is minified today. near.ai's verifier modules run in Jetpack JavaScriptEngine, whose binder and callback classes R8 must not
# strip or rename when that changes (docs/SDK_ADOPTION.md section 9). The SDK's own keep rule comes with :nearai-verifier-android.
-keep class androidx.javascriptengine.** { *; }
