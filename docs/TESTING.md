# Tests

## What ran

| Where | What |
|---|---|
| JVM and Python, on a computer | Pairing, reconnection, position written next to a capture, commands, captures, log resume and boot progress, between the app's real network code and the plugin's real code |
| Same | Attacks: wrong code, lock, relay with another certificate, malformed and oversized messages, slow and silent connections, 50 000 mutated messages, revoked device |
| Same, with a fake bettercap | Rogue AP protocol, capture metadata parsing, command quoting, beacon start and restore, WPA2 flag, channel lock and scan, target lookup, evil-twin portal bring-up and teardown, deauth and assoc errors |
| Robolectric, on a computer | Every main screen and the widget, drawn in light, dark, French, large font, folding and tablet sizes |
| Android emulator, on every push | The shrunk APK installs and opens on Android 12, 16 and 17 |
| Pixel phone and Raspberry Pi Zero W | Detection and tethering over USB, pairing, face, position, full screen, themes and widget, with version 0.1.3. Bluetooth, network links and GrapheneOS have no recorded result |

## Unproven assumptions

These come from documentation or from reading source code. The checklist below settles them. Items 1 to 3 held for USB on the phone above.

1. The USB tether interface is named `usb*`, `eth*`, `rndis*` or `ncm*`, and the Bluetooth one `bt-pan` or `bnep*`. A phone that uses another name shows "Ethernet tethering off". Recent Android versions also list the tether as a network with the local network capability; the name still decides between USB and Bluetooth.
2. Android's documentation says incoming local connections need `ACCESS_LOCAL_NETWORK`. It does not say whether tethers count.
3. `UsbManager` lists a Pi in gadget mode even though Android itself drives its network interface. If it does not, the USB step stays unconfirmed until tethering is on.
4. With an always-on VPN that blocks other traffic, replies to a tethered Pi may be dropped.
5. A foreground service can update the widget every 10 seconds without being throttled.
6. The Pi's kernel stall described in raspberrypi/linux#7829 is cured by turning tethering off and on.
7. Boot progress reaches the phone early enough to be useful. It depends on when `usb0` gets its address.

The Rogue AP lab actions have only run against a fake bettercap. Beacon cloning, deauth, association, PMKID capture and the evil-twin captive portal on real hardware have no recorded result. The pwnagotchi image ships bettercap 2.32.4, whose `wifi.ap` only injects beacons (no client association or DHCP), so the portal and DNS spoof come up but do not bridge real clients; on that binary the evil twin is a clone beacon plus a captive page reachable only on the same link, not a full data path.

## Checklist with a Pi

Write down the phone, the Android version, the Pi model and the image version. In case of failure, open "Find the problem" and copy the report. It has no position, network name or secret.

USB:

1. Install the app and the plugin. Choose "USB cable". Plug in the Pi with the phone unlocked.
2. "Pi detected on USB" turns green. (3)
3. Turn on Ethernet tethering. "Ethernet tethering on" turns green. (1)
4. Type the code. The face appears. No address was typed. (2)
5. Go outside. "The Pi has the position" appears. After a capture, `<capture>.gps.json` holds the right place.
6. Unplug, wait a minute, plug back in with tethering on. The face comes back alone.
7. Restart the Pi from the app. The screen stays on, the stages advance, then the face returns and the screen can turn off.
8. Run `install-boot`, then repeat 7. Services are counted before the face appears. (7)
9. Stop bettercap with `sudo systemctl mask bettercap`, restart, and check that the app names it. Then unmask it.

Bluetooth:

10. Pair the Pi with `bt-tether`, turn on Bluetooth tethering, unplug USB. The app says "Connected over Bluetooth". (1)

Phone:

11. Lock the phone for 15 minutes with the Pi connected. The Pi still receives positions.
12. Add the widget in a small and a large size. It follows the face, then says "Not connected" after "Stop". (5)
13. Repeat 4 with a VPN on, then with "Block connections without VPN". (4)
14. Refuse the nearby devices permission, then the location. The app says what is missing and offers the right button.

GrapheneOS:

15. Restart the Pi with the phone locked. The Pi is refused. Unlock, plug in again: it works, with the USB-C setting unchanged.
16. Install in a secondary profile and repeat 4. Until this has been done, secondary profiles are not supported.
