package ai.teemoon.app

/** [Prefs] over a map: the JVM tests' SharedPreferences. Test-only, so it lives with the tests (was in AppSettings.kt). */
class InMemoryPrefs : Prefs {
    val map = HashMap<String, Any>()
    override fun getString(key: String) = map[key] as? String
    override fun putString(key: String, value: String) { map[key] = value }
    override fun getBoolean(key: String) = map[key] as? Boolean
    override fun putBoolean(key: String, value: Boolean) { map[key] = value }
    override fun getInt(key: String) = map[key] as? Int
    override fun putInt(key: String, value: Int) { map[key] = value }
}
