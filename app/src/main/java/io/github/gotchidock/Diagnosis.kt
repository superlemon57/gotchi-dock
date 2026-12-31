package io.github.gotchidock

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import io.github.gotchidock.link.Transport

data class Facts(
    val way: Transport,
    val running: Boolean = false,
    /** Android lists a USB network device. */
    val usbPi: Boolean = false,
    val usbOther: Boolean = false,
    val links: Set<Transport> = emptySet(),
    val localNetworkAllowed: Boolean = true,
    val listening: Boolean = false,
    val connected: Boolean = false,
    val plainOnly: Boolean = false,
    val paired: Boolean = false,
    val gpsWanted: Boolean = true,
    val gpsAllowed: Boolean = false,
    val gpsOn: Boolean = false,
    val phoneFix: Boolean = false,
    val piGps: String = "",
)

enum class Check { SERVICE, PERMISSION, USB, SHARING, PI, PLUGIN, GPS }

enum class Result { OK, FAILED, WAITING, UNKNOWN }

enum class Remedy { NONE, START, ALLOW_NETWORK, OPEN_SHARING, OPEN_NETWORK_SETTING, HELP_CABLE, HELP_PLUGIN, PAIR, ALLOW_LOCATION, OPEN_LOCATION, OPEN_APP_SETTINGS }

data class Step(val check: Check, val result: Result, val fix: Remedy = Remedy.NONE)

/** Turns observations into steps. A step is `UNKNOWN` when an earlier one makes it unobservable. */
fun diagnose(f: Facts): List<Step> {
    val steps = mutableListOf<Step>()
    fun add(check: Check, ok: Boolean, fix: Remedy, waiting: Boolean = false) {
        val blocked = steps.any { it.result == Result.FAILED && it.check != Check.USB }
        steps += when {
            ok -> Step(check, Result.OK)
            blocked -> Step(check, Result.UNKNOWN)
            waiting -> Step(check, Result.WAITING, fix)
            else -> Step(check, Result.FAILED, fix)
        }
    }
    add(Check.SERVICE, f.running, Remedy.START)
    add(Check.PERMISSION, f.localNetworkAllowed, Remedy.ALLOW_NETWORK)
    val shared = f.way in f.links
    if (f.way == Transport.USB) add(Check.USB, f.usbPi || shared || f.connected, Remedy.HELP_CABLE)
    add(
        Check.SHARING,
        shared || f.connected,
        if (f.way == Transport.NETWORK) Remedy.OPEN_NETWORK_SETTING else Remedy.OPEN_SHARING,
    )
    if (steps.last().result != Result.OK && f.way == Transport.USB && !f.usbPi) {
        // Without a device on the cable, sharing cannot be judged: Android disables the switch.
        steps[steps.lastIndex] = Step(Check.SHARING, Result.UNKNOWN)
    }
    val reachable = shared && f.listening
    add(Check.PI, f.connected, if (f.paired || f.plainOnly) Remedy.HELP_PLUGIN else Remedy.PAIR, waiting = reachable && f.paired)
    if (!shared && !f.connected) steps[steps.lastIndex] = Step(Check.PI, Result.UNKNOWN)
    if (f.connected) {
        steps += if (f.plainOnly) Step(Check.PLUGIN, Result.FAILED, Remedy.HELP_PLUGIN) else Step(Check.PLUGIN, Result.OK)
    } else {
        steps += Step(Check.PLUGIN, Result.UNKNOWN)
    }
    if (f.gpsWanted) {
        steps += when {
            !f.gpsAllowed -> Step(Check.GPS, Result.FAILED, Remedy.ALLOW_LOCATION)
            !f.gpsOn -> Step(Check.GPS, Result.FAILED, Remedy.OPEN_LOCATION)
            !f.connected -> Step(Check.GPS, Result.UNKNOWN)
            f.piGps == "ok" -> Step(Check.GPS, Result.OK)
            else -> Step(Check.GPS, Result.WAITING)
        }
    }
    return steps
}

/** A USB gadget that carries Ethernet: CDC ECM, NCM or RNDIS, or a known Pi identifier. */
fun isNetworkGadget(vendor: Int, product: Int, interfaces: List<Triple<Int, Int, Int>>): Boolean =
    (vendor == 0x2e8a && product == 0x0013) || (vendor == 0x0525 && product == 0xa4a2) ||
        interfaces.any { (c, sub, protocol) ->
            (c == UsbConstants.USB_CLASS_COMM && sub in setOf(6, 13)) ||
                (c == UsbConstants.USB_CLASS_WIRELESS_CONTROLLER && sub == 1 && protocol == 3) ||
                (c == UsbConstants.USB_CLASS_COMM && sub == 2 && protocol == 255)
        }

fun UsbDevice.isPi() = isNetworkGadget(
    vendorId,
    productId,
    (0 until interfaceCount).map { getInterface(it).run { Triple(interfaceClass, interfaceSubclass, interfaceProtocol) } },
)
