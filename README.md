# Gotchi Dock

An Android app for [pwnagotchi](https://github.com/jayofelony/pwnagotchi). It shows the face, sends the phone's position to the Pi so captures are located, follows the Pi while it starts, and streams its logs.

> **For authorised testing only.** This is a hobby project for use on networks you own or have permission to test. Nobody outside the project has reviewed the code.

![Home screen, captures, the evil twin diagnostics, logs, full screen, icon and widget](docs/images/screens.png)

## What it does

- Links over USB, Bluetooth, or a network (Wi-Fi, hotspot, VPN), finding the Pi without an address on USB and Bluetooth.
- Sends the position while a paired Pi is connected; GPS is off the rest of the time.
- Shows each step while the Pi starts, with timings and the service that failed.
- Lists captures with their position and network type, exports or deletes them, and converts them to hashcat's 22000 format when the Pi has hcxtools.
- Scans access points and their clients, with a channel lock.
- Streams the pwnagotchi, bettercap and system logs, with search and level filter.
- Shows the face full screen in landscape and in a home-screen widget.
- Manages pwnagotchi's plugins and guides you when the link fails.
- A lab-only Rogue AP page: cloned beacons through bettercap, a real evil twin (a hostapd access point with dnsmasq DHCP/DNS and a captive portal that records what a client types), a live view of who associated, got a lease and which names they looked up, an AP scan, and deauth/association for captures the Pi already has. For networks you own or are authorised to test; every action asks first, and nothing it catches leaves the Pi but your paired phone.
- Optional biometric app lock, and Quick Settings tiles to connect, restart the Pi, or toggle the link.

It has no account, ads, telemetry, WebView or Google services. The optional map downloads tiles from OpenStreetMap and is off by default.

## Install the app

Android 12 or later.

[<img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" alt="Get it on Obtainium" height="56">](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/superlemon57/gotchi-dock)

[Obtainium](https://obtainium.imranr.dev) installs the app from this repository and tells you about updates; if the button does nothing, add `https://github.com/superlemon57/gotchi-dock` by hand. You can also download the APK from [Releases](https://github.com/superlemon57/gotchi-dock/releases).

SHA-256 of the signing certificate, checked with `apksigner verify --print-certs`:

    dd2de0dcfac5f39899860642b915d2b272845855ac71bbfe1b318becb8d57cb8

## Install the plugin

On the Pi, run the installer. It copies the plugin, turns it on, and offers the optional extras (hcxtools for the capture converter, hostapd and dnsmasq for the real evil twin, and the boot-progress service):

    curl -fsSL https://raw.githubusercontent.com/superlemon57/gotchi-dock/main/install.sh | sudo bash

It only writes under `/etc/pwnagotchi` and `/usr/local`, and nothing leaves the Pi. To read it first, download [`install.sh`](install.sh) and `gotchidock.py` and run `sudo bash install.sh`.

The plugin is one file, `gotchidock.py`, and uses only the Python standard library. Boot progress before pwnagotchi runs needs a small service: pair first, then run `sudo python3 <plugins>/gotchidock.py install-boot` (`remove-boot` undoes it); the installer offers to do this. Restart pwnagotchi to load the plugin.

| Option (`main.plugins.gotchidock.`) | Default | Meaning |
|---|---|---|
| `hosts` | `[]` | Phone addresses to try, for example over a VPN |
| `listen` | `false` | Let the phone open the connection; every machine that reaches the Pi then sees the port |
| `pair` | `false` | Accept another phone when one is already paired |
| `position` | `"0,82"` | Where the pairing code appears on the Pi's screen |

The Rogue AP page needs bettercap's local REST API (`api.rest`) with the credentials in `[bettercap]`, and its Wi-Fi module running. The real evil twin needs `hostapd` and `dnsmasq` on the Pi (the installer offers them); it adds a managed-mode AP interface on the monitor radio's phy and, while it runs, stops recon and takes the monitor interface off the phy so the one radio is the AP's. The page hides that option when the tools are absent. The wire protocol is in [docs/PROTOCOL.md](docs/PROTOCOL.md).

## Connect

- **USB.** Use a data cable and the Pi's `USB` port. Keep the phone unlocked while the Pi starts, then turn on Ethernet tethering in Android's settings.
- **Bluetooth.** Set up pwnagotchi's `bt-tether` plugin and turn on Bluetooth tethering.
- **Network.** Turn on "Wi-Fi, hotspot and VPN" in the app's settings, then put the phone's address in `hosts`, or set `listen = true` and type the Pi's address in the app.

The app then asks for the six digits shown on the Pi's screen. Without a screen, run `gotchidock.py code` on the Pi.

The app can also use pwnagotchi's own web interface (face, restart, logs) or the PwnDroid plugin, both unencrypted; the app says what is exposed.

## Safety

- The link uses TLS 1.3, paired with SRP-6a on the six-digit code; the Pi then accepts only that phone and the phone only that Pi.
- The phone listens on the USB and Bluetooth tethers only, never on mobile data, unless you turn on network links.
- Data from the Pi is treated as hostile even once paired: size, rate and depth are bounded, images are checked before decoding, text is shown as text.
- A paired Pi receives your position, and its capture files hold where they were made. While pairing, the web interface shows the code to anyone who can open it.

The threat model is in [docs/SECURITY.md](docs/SECURITY.md). To report a vulnerability, use GitHub's private reporting on this repository.

## Build

JDK 21 and the Android SDK are needed.

    ./gradlew assembleDebug testDebugUnitTest lintDebug
    bash tests/run.sh

`tools/fake-gotchi/fake_gotchi.py` stands in for a Pi. To contribute, start with [AGENTS.md](AGENTS.md); [docs/TESTING.md](docs/TESTING.md) says what was tested.

## Licence

[GPL-3.0](LICENSE). Not affiliated with pwnagotchi or PwnDroid.
