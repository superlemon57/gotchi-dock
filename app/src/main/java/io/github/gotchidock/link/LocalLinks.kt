package io.github.gotchidock.link

import android.annotation.SuppressLint
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.SocketException

enum class Transport { USB, BLUETOOTH, NETWORK }

data class LocalLink(val name: String, val address: Inet4Address, val transport: Transport)

/** How Android uses an interface, as far as ConnectivityManager tells. */
enum class Role { SHARED_OR_UNKNOWN, WIFI, ETHERNET, VPN, OTHER }

object LocalLinks {
    @SuppressLint("InlinedApi") // Older versions answer false for a capability they do not know.
    fun current(cm: ConnectivityManager): List<LocalLink> {
        val roles = mutableMapOf<String, Role>()
        @Suppress("DEPRECATION") // The callback API does not list networks that already exist in one call.
        for (network in cm.allNetworks) {
            val name = cm.getLinkProperties(network)?.interfaceName ?: continue
            val caps = cm.getNetworkCapabilities(network) ?: continue
            roles[name] = role(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_LOCAL_NETWORK), caps::hasTransport)
        }
        val interfaces = try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        } catch (_: SocketException) {
            emptyList()
        }
        return interfaces.filter { !it.isLoopback && it.isUp }.flatMap { face ->
            val transport = classify(face.name, roles[face.name] ?: Role.SHARED_OR_UNKNOWN) ?: return@flatMap emptyList()
            face.inetAddresses.toList().filterIsInstance<Inet4Address>().map { LocalLink(face.name, it, transport) }
        }
    }

    /**
     * Older versions of Android do not list a tethered interface. Newer ones list it as a network with
     * the transport of the cable or radio, and only the local network capability tells it from a
     * connection where the phone is the client.
     */
    fun role(local: Boolean, over: (Int) -> Boolean): Role = when {
        local -> Role.SHARED_OR_UNKNOWN
        over(NetworkCapabilities.TRANSPORT_VPN) -> Role.VPN
        over(NetworkCapabilities.TRANSPORT_WIFI) -> Role.WIFI
        over(NetworkCapabilities.TRANSPORT_ETHERNET) -> Role.ETHERNET
        else -> Role.OTHER
    }

    private val USB = Regex("(usb|eth|rndis|ncm|enx)\\w*")
    private val BLUETOOTH = Regex("(bt-pan|bnep|bt)\\S*")
    private val HOTSPOT = Regex("(wlan|ap|swlan|softap|wifi)\\w*")

    /** Null means: never listen here. Unknown names are refused, which covers mobile data. */
    fun classify(name: String, role: Role): Transport? = when (role) {
        Role.OTHER -> null
        Role.WIFI, Role.VPN -> Transport.NETWORK
        // The phone is a client on this cable: sharing is off.
        Role.ETHERNET -> null
        Role.SHARED_OR_UNKNOWN -> when {
            BLUETOOTH.matches(name) -> Transport.BLUETOOTH
            USB.matches(name) -> Transport.USB
            HOTSPOT.matches(name) -> Transport.NETWORK
            else -> null
        }
    }
}
