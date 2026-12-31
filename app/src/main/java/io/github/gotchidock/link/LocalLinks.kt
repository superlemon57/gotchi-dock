package io.github.gotchidock.link

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.SocketException

enum class Transport { USB, BLUETOOTH, NETWORK }

data class LocalLink(val name: String, val address: Inet4Address, val transport: Transport)

/** How Android uses an interface, as far as ConnectivityManager tells. Tethered interfaces are not listed. */
enum class Role { SHARED_OR_UNKNOWN, WIFI, ETHERNET, VPN, OTHER }

object LocalLinks {
    fun current(cm: ConnectivityManager): List<LocalLink> {
        val roles = mutableMapOf<String, Role>()
        @Suppress("DEPRECATION") // The callback API does not list networks that already exist in one call.
        for (network in cm.allNetworks) {
            val name = cm.getLinkProperties(network)?.interfaceName ?: continue
            val caps = cm.getNetworkCapabilities(network) ?: continue
            roles[name] = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> Role.VPN
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Role.WIFI
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Role.ETHERNET
                else -> Role.OTHER
            }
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
