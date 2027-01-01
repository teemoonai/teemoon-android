package ai.teemoon.confidential

enum class DocumentService(private vararg val hosts: String) {
    INTEL("https://api.trustedservices.intel.com", "https://certificates.trustedservices.intel.com"),
    AMD("https://kdsintf.amd.com");

    fun serves(url: String): Boolean = hosts.any { url.startsWith("$it/") }

    companion object {
        val INTEL_PCS = INTEL.hosts[0]
        val INTEL_CERTIFICATES = INTEL.hosts[1]
        val AMD_KDS = AMD.hosts[0]
        fun of(url: String): DocumentService? = entries.firstOrNull { it.serves(url) }
    }
}
