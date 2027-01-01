# Gotchi Dock

An Android app for [pwnagotchi](https://github.com/jayofelony/pwnagotchi). It shows the face, sends the phone's position to the Pi so captures are located, follows the Pi while it starts, and streams its logs.

Use pwnagotchi only on networks you own or are authorised to test.

![Home screen, start tracking, captures, logs, full screen, icon and widget](docs/images/screens.png)

## What it does

- Links over a USB cable, Bluetooth, or a network (Wi-Fi, hotspot, VPN). It finds the Pi without an address on USB and Bluetooth.
- Sends the position while a paired Pi is connected. GPS is off the rest of the time.
- Shows each step while the Pi starts, with the time it took and the usual total. Names the service that failed.
- Lists captures with their position. Exports and deletes them.
- Streams the pwnagotchi, bettercap and system logs, with search, level filter and export.
- Shows the Pi's screen full screen in landscape, and keeps the phone awake meanwhile.
- Shows the face on the home screen in a resizable widget.
- Finds what is wrong when the link fails, one step at a time.
- A lab-only Rogue AP page, driven from the Pi's bettercap API: cloned beacons (optionally a WPA2 flag or an evil twin with a captive portal and spoofed DNS), a live access-point scan with a channel lock, and deauthentication and association requests for captures the Pi already has. No password is ever recovered. Every action asks first and is for networks you own or are authorised to test.

It has no account, ads, telemetry, WebView or Google services. Its only native library is the small one that comes with Compose. The optional map downloads tiles from OpenStreetMap; it is off by default because the tile server then sees the area you look at.

## Install the app

Android 12 or later.

[<img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" alt="Get it on Obtainium" height="56">](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/superlemon57/gotchi-dock)

[Obtainium](https://obtainium.imranr.dev) installs the app from this repository and tells you about updates. If the button does nothing, add `https://github.com/superlemon57/gotchi-dock` in Obtainium by hand. You can also download the APK from [Releases](https://github.com/superlemon57/gotchi-dock/releases).

SHA-256 of the signing certificate:

    dd2de0dcfac5f39899860642b915d2b272845855ac71bbfe1b318becb8d57cb8

Check it with:

    apksigner verify --print-certs gotchi-dock-v0.3.0.apk

## Install the plugin

On the Pi, in `/etc/pwnagotchi/config.toml`, add this address to `main.custom_plugin_repos`:

    https://github.com/superlemon57/gotchi-dock/archive/main.zip

Then:

    sudo pwnagotchi plugins update
    sudo pwnagotchi plugins install gotchidock
    sudo systemctl restart pwnagotchi

The plugin is one file, `gotchidock.py`, and uses only the Python standard library.

| Option | Default | Meaning |
|---|---|---|
| `main.plugins.gotchidock.hosts` | `[]` | Phone addresses to try on a network, for example over a VPN |
| `main.plugins.gotchidock.listen` | `false` | Let the phone open the connection. Every machine that reaches the Pi then sees the port |
| `main.plugins.gotchidock.pair` | `false` | Accept another phone when one is already paired |
| `main.plugins.gotchidock.position` | `"0,82"` | Where the pairing code appears on the Pi's screen |

Boot progress before pwnagotchi runs needs a small service. Pair first, then:

    sudo python3 /etc/pwnagotchi/custom-plugins/gotchidock.py install-boot

`remove-boot` removes it.

The Rogue AP page needs bettercap's local REST API (`api.rest`) with its credentials configured in `[bettercap]` (`hostname`, `port`, `username`, `password`; pwnagotchi's defaults are `localhost:8081` and `pwnagotchi`/`pwnagotchi`). The Pi's bettercap Wi-Fi module must be running to clone a beacon or send a lab action; pwnagotchi's automatic channel hopping can interrupt a clone, so use a static channel/mode for lab work, or the Settings "passive mode" button, which drops a fixed conf.d file that turns off the active pwnagotchi frames. The evil-twin portal also needs bettercap's `dns.spoof` and `http.server` modules; the page hides the option when they are absent. No radio test is automated.

## Connect

**USB.** Use a data cable and the Pi's `USB` port, not `PWR IN`. Keep the phone unlocked while the Pi starts, then turn on Ethernet tethering in Android's settings. Android does not let apps turn it on.

**Bluetooth.** Set up pwnagotchi's `bt-tether` plugin and turn on Bluetooth tethering.

**Network.** Turn on "Wi-Fi, hotspot and VPN" in the app's settings, then put the phone's address in `hosts`, or set `listen = true` and type the Pi's address in the app.

The app then asks for the six digits shown on the Pi's screen. Without a screen, run `gotchidock.py code` on the Pi.

If the USB link comes up but nothing gets through, some Pi kernels stall when the phone talks first ([raspberrypi/linux#7829](https://github.com/raspberrypi/linux/pull/7829)). Update the kernel, or turn Ethernet tethering off and on once the Pi has started.

### GrapheneOS

By default the USB-C port only charges while the phone is locked. A Pi plugged into a locked phone is powered but refused. Unlock the phone, then plug the Pi in again. There is no need to weaken the setting: the app keeps the screen on while the Pi starts.

If the Network permission is denied, the app cannot receive the Pi.

## Without the plugin

The app can use pwnagotchi's own web interface: the face, restart commands and, with the stock `logtail` plugin, the log. It can also send the position to the PwnDroid plugin. Both are unencrypted. They are off until you add a device that way, and the app says what is exposed.

## Protections and limits

- The link uses TLS 1.3. Pairing runs SRP-6a on the six-digit code, so a recorded pairing cannot be used to find the code. The Pi then accepts only that phone's certificate, and the phone accepts only that Pi's token.
- The phone listens on the USB and Bluetooth tethers only, unless you turn on network links. It never listens on mobile data.
- Data from the Pi is treated as hostile, even once paired: size, rate and depth are bounded, images are checked before decoding, and text is shown as text.
- Removing a Pi in the app revokes it at once.
- Nobody outside the project has reviewed this code.
- A paired Pi receives your position. If it is stolen, its capture files contain the places where they were made.
- While pairing, pwnagotchi's web interface shows the code to anyone who can open it.
- Someone on the same network can see the port and can keep it busy.

The full threat model is in [docs/SECURITY.md](docs/SECURITY.md), the protocol in [docs/PROTOCOL.md](docs/PROTOCOL.md).

To report a vulnerability, use GitHub's private reporting on this repository.

## Build

JDK 21 and the Android SDK are needed.

    ./gradlew assembleDebug testDebugUnitTest lintDebug
    bash tests/run.sh

`tools/fake-gotchi/fake_gotchi.py` stands in for a Pi. It speaks the protocol, serves `/ui`, and can start slowly, fail a service, flood the logs, drop the link or send invalid data. See `--help`.

To contribute, by hand or with a coding agent, start with [AGENTS.md](AGENTS.md). [docs/TESTING.md](docs/TESTING.md) says what was tested and how.

## Licence

[GPL-3.0](LICENSE). Not affiliated with pwnagotchi or PwnDroid.
