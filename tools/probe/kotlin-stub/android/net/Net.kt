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

    open class NetworkCallback {
        open fun onAvailable(network: Network) = Unit

        open fun onLost(network: Network) = Unit

        open fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = Unit
    }

    fun registerDefaultNetworkCallback(callback: NetworkCallback) = Unit

    fun unregisterNetworkCallback(callback: NetworkCallback) = Unit
}
