// Android-only (no Swift source): the store build's dev pages, which are none (src/devTools holds the dev build's).
package ai.teemoon.app

/**
 * Every variant but debug and a `-Pteemoon.devId=true` release compiles this (app/build.gradle.kts): settings gets no
 * extra row and nothing of src/devTools is in the dex (tools/check_release_devtools.py). Keep it free of strings.
 */
internal object DevPages {
    val all: List<DevPage> = emptyList()
}
