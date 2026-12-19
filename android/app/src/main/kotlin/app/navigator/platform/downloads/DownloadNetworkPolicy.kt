package app.navigator.platform.downloads

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import app.navigator.core.DownloadTransportConfiguration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// parity: downloads.network-policy
/**
 * What the default network is, in the words the transport configuration
 * uses. `constrained` stands in for iOS Low Data Mode: on Android that is
 * Data Saver, which only limits metered networks.
 */
data class NetworkSnapshot(
  val connected: Boolean,
  val cellular: Boolean = false,
  val metered: Boolean = false,
  val constrained: Boolean = false,
) {
  companion object {
    val offline = NetworkSnapshot(connected = false)
    val wifi = NetworkSnapshot(connected = true)
  }
}

/**
 * The downloads network rule. Swift hands it to URLSession through
 * `allowsCellularAccess`, `allowsExpensiveNetworkAccess` and
 * `allowsConstrainedNetworkAccess`. Android has no session that enforces
 * them, so the gated transport asks this before and during each transfer.
 */
object DownloadNetworkPolicy {
  fun allows(network: NetworkSnapshot, configuration: DownloadTransportConfiguration): Boolean {
    if (!network.connected) return false
    if (network.cellular && !configuration.allowsCellularAccess) return false
    if (network.metered && !configuration.allowsExpensiveNetworkAccess) return false
    if (network.constrained && !configuration.allowsConstrainedNetworkAccess) return false
    return true
  }

  /** The snapshot for a network's capabilities, or offline without them. */
  fun snapshot(capabilities: NetworkCapabilities?, dataSaver: Boolean): NetworkSnapshot {
    capabilities ?: return NetworkSnapshot.offline
    val metered = !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    return NetworkSnapshot(
      connected = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
      cellular = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
      metered = metered,
      // data saver only limits metered networks, so unmetered wi-fi stays allowed.
      constrained = dataSaver && metered,
    )
  }
}

/** The current network, as the gated transport reads it. */
interface NetworkGate {
  val network: StateFlow<NetworkSnapshot>
}

/** A gate whose network a test sets by hand. */
class FixedNetworkGate(initial: NetworkSnapshot = NetworkSnapshot.wifi) : NetworkGate {
  private val _network = MutableStateFlow(initial)
  override val network: StateFlow<NetworkSnapshot> = _network.asStateFlow()

  fun set(snapshot: NetworkSnapshot) {
    _network.value = snapshot
  }
}

/**
 * Follows the default network with `ConnectivityManager`. The default
 * network is the one new connections use, so it is the one a transfer
 * would move to when wi-fi drops.
 */
class AndroidNetworkGate(context: Context) : NetworkGate {
  private val connectivity = context.getSystemService(ConnectivityManager::class.java)
  private val _network = MutableStateFlow(current())
  override val network: StateFlow<NetworkSnapshot> = _network.asStateFlow()

  init {
    try {
      connectivity?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
          _network.value = DownloadNetworkPolicy.snapshot(capabilities, dataSaver())
        }

        override fun onLost(network: Network) {
          _network.value = NetworkSnapshot.offline
        }
      })
    } catch (_: RuntimeException) {
      // a process can hold only so many callbacks; downloads then read the network once.
    }
  }

  private fun current(): NetworkSnapshot {
    val manager = connectivity ?: return NetworkSnapshot.offline
    return DownloadNetworkPolicy.snapshot(manager.getNetworkCapabilities(manager.activeNetwork), dataSaver())
  }

  private fun dataSaver(): Boolean =
    connectivity?.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
}
