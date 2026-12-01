package android.net

class Uri private constructor() {

    companion object {
        fun parse(uriString: String): Uri = Uri()

        fun fromParts(scheme: String, ssp: String, fragment: String?): Uri = Uri()
    }
}

class Network

class LinkProperties {
    val interfaceName: String? = null
}

class ConnectivityManager {
    val activeNetwork: Network? = null

    fun getLinkProperties(network: Network): LinkProperties? = null
}
