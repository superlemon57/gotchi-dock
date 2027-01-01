# Protocol, version 1

TLS 1.3 over TCP, phone as TLS server, default port 47800. One JSON object per line, UTF-8, `\n` terminated. Every object has a string `t`. Unknown types and fields are ignored. Numbers must be finite.

The Pi connects to the gateway of `usb0`, then `bnep0`, then to the addresses in its `hosts` option. With `listen = true` the Pi also accepts TCP on the same port; the phone opens the connection and still acts as TLS server.

## Opening

The Pi hashes the DER certificate it received (SHA-256).

- Known certificate: `{"t":"hello","v":1,"role":"plugin","id":"<16 hex>","token":"<64 hex>"}`. `role` is `plugin` or `boot`.
- Unknown certificate: `{"t":"hello","v":1,"role":"plugin","id":"<16 hex>"}`. Nothing else is sent.

The phone answers `{"t":"welcome","v":1}` or `{"t":"error","code":"..."}` and closes. Codes: `version`, `unknown_device`, `not_pairing`, `busy`, `bad_message`.

## Pairing

`H()` is SHA-256. `N`, `g` are the RFC 5054 3072-bit group. `PAD` left-pads to 384 bytes. Integers travel as lowercase hex. The SRP user name is `gotchidock`, the password is the 6-digit code.

| | Direction | Message |
|---|---|---|
| 1 | phone → Pi | `{"t":"pair_request"}` |
| 2 | Pi → phone | `{"t":"pair_challenge","salt":hex,"B":hex,"ttl":120}`; the code is now on the Pi's screen |
| 3 | phone → Pi | `{"t":"pair_proof","A":hex,"M":hex}` |
| 4 | Pi → phone | `{"t":"pair_accept","M":hex,"token":hex,"name":"..."}` or `{"t":"error","code":"bad_code","left":2}` |
| 5 | phone → Pi | `{"t":"pair_done"}`; both sides store, then close |

```
x = H(salt | H("gotchidock" | ":" | code))     k = H(N | PAD(g))
v = g^x                                        u = H(PAD(A) | PAD(B))
B = k*v + g^b                                  A = g^a
S = (A * v^u)^b = (B - k*g^x)^(a + u*x)        K = H(PAD(S))
T = H("gotchidock-pair-v1" | cert_hash | PAD(A) | PAD(B) | salt)
M(phone) = HMAC(K, "phone" | T)                M(pi) = HMAC(K, "pi" | T)
```

`A mod N`, `B mod N` and `u` must not be zero. A code serves for one proof. The Pi pairs a further phone only with `pair = true` in its options.

Other pairing errors: `locked` (with `wait` in seconds), `expired`, `pairing_closed`.

## Pi to phone

| `t` | Fields |
|---|---|
| `status` | `name`, `mode`, `face`, `text`, `channel`, `aps`, `epoch`, `temp` (°C), `mem` (0-1), `cpu` (0-1), `uptime`, `captures`, `session`, `gps` (`none`, `ok`, `stale`), `version` |
| `face` | `png`: base64 |
| `capture` | `item`, as in `captures` |
| `log` | `src`, `lines`, `cursor`, `lost` (lines dropped), `gap` (true if the previous cursor could not be resumed) |
| `boot` | `phase` (`network`, `services`, `ready`, `failed`), `done`, `total`, `running`, `failed`, `uptime` |
| `reply` | `id`, `ok`, `code`, and the result |
| `pong` | |

## Phone to Pi

| `t` | Fields |
|---|---|
| `gps` | `lat`, `lon`, `alt`, `acc`, `speed`, `time` (RFC 3339), `age` (ms since the fix). The Pi uses `age` and its monotonic clock, never its wall clock |
| `cmd` | `id`, `do`: `reboot`, `shutdown`, `restart_auto`, `restart_manual`, `passive` |
| `captures` | `id`, `offset`. Reply: `items` (`id`, `name`, `ext`, `size`, `time`, `gps`, `kind`), `total`, `convert` |
| `capture_convert` | `id`, `item`. Reply: `hashes`, `count`, `truncated` |
| `capture_get` | `id`, `item`, `offset`. Reply: `data` (base64, 48 KiB at most), `size` |
| `capture_delete` | `id`, `item` |
| `rogue_status` | `id`, optional `item`. Reply: the status shape below |
| `rogue_start` | `id`, `item`, `confirm`: must be `true`, optional `encrypted`, optional `portal`. Reply: the status shape |
| `rogue_stop` | `id`. Reply: the status shape |
| `rogue_attack` | `id`, `item`, `action`: `deauth` or `assoc`, `confirm`: must be `true`. Reply: the status shape |
| `wifi_scan` | `id`. Reply: `available`, `running`, `channels`, `aps` (`id`, `name`, `channel`, `rssi`, `clients`, `secure`, `handshake`, `stations`) |
| `wifi_channel` | `id`, `channel` (0 clears the lock). Reply: the `wifi_scan` shape |
| `plugins_list` | `id`. Reply: `plugins` (`name`, `enabled`, `running`) |
| `plugin_toggle` | `id`, `name`, `enabled`. Reply: the `plugins_list` shape |
| `log_open` | `src`: `pwnagotchi`, `bettercap`, `system`; `cursor` or null |
| `log_close` | |
| `ping` | every 15 s; either side closes after 45 s of silence |

The `boot` role accepts `log_open` (`system`), `log_close` and `ping` only. It ends when the phone reports `{"t":"bye"}`, sent once the plugin is connected.

## Lab Wi-Fi actions

`rogue_*` requests are refused with `ok: false` and one of these codes: `bad_request`, `not_found`, `unavailable`, `busy`, `no_ap`, `no_target`, `no_portal`, `failed`.

The rogue status shape is `active`, `item` (null or a capture id), `available`, `encrypted`, `portal`, `portal_available`, `channels` (the recon lock), and `target` (null, or `visible`, `rssi`, `channel`, `clients`, `handshake` for the capture's access point). While a real evil twin runs it also carries `twin` (`true`), `clients` (associated stations, each an opaque id and `rssi`), `leases` (DHCP, each an opaque `id`, `ip` and client `name`), `queries` (recent DNS names redirected to the portal) and `captured` (portal submissions, each `time`, `ip`, `user`, `pass`).

- `item` is always an opaque capture id; the Pi reads the capture, never a path from the phone.
- `rogue_start` broadcasts cloned beacons through bettercap's `wifi.ap` using the capture's SSID, BSSID and channel. `encrypted` sets `wifi.ap.encryption` (a WPA2 beacon flag only; no key is ever set or recovered). `rogue_stop` stops them. An unfinished beacon is also stopped when the phone's session ends.
- `portal` adds a real evil twin on the monitor radio, for authorised lab testing only. Instead of a cloned beacon, the Pi adds a managed-mode virtual interface on the monitor interface's phy (`iw ... interface add`, type `__ap`), clones the capture's BSSID onto it, gives it `10.0.0.1/24`, and brings up `hostapd` (an open AP on the capture's SSID and channel) with `dnsmasq` (DHCP `10.0.0.10`–`10.0.0.200`, and every DNS name answered with `10.0.0.1`). An `iptables` nat chain redirects port 80 to an in-process captive portal that records what a client submits. On the one radio, bettercap recon is stopped and the monitor interface is taken off the phy (`ip link set ... down`) so the AP owns the channel; both are restored on stop. The twin is open, so `encrypted` is ignored while `portal` is set. It is refused with `no_portal` when `hostapd` or `dnsmasq` is absent; `portal_available` reports whether they exist. Every command and file is fixed; only the validated SSID, BSSID and channel vary. All of it — leases, DNS names and captured credentials — stays on the Pi, in memory, and reaches only the paired phone. On stop (or when the session ends) hostapd, dnsmasq, the portal, the nat chain and the virtual interface are all torn down first, then recon is put back.
- `wifi_scan` reads bettercap's access-point list; each entry's `id` is an opaque hash of the BSSID, and its `stations` are the clients seen on it, each an opaque hash with a signal and a vendor guess (never a MAC). `wifi_channel` locks recon to one channel (`wifi.recon.channel`) or clears it, which lets a target be found faster.
- A capture's `kind` is the Pi's guess from the first beacon: `hotspot`, `open`, `secure`, `enterprise`, `hidden` or absent. It is a hint for the list, read from a bounded prefix of the file and cached. Handshake files often carry no beacon, so with none the Pi falls back to the `ESSID_BSSID` file name and to the presence of an EAPOL frame (which only exists on an encrypted network).
- `plugins_list` reports pwnagotchi's plugins and whether each is enabled and running. `plugin_toggle` writes a fixed `conf.d` drop-in (`main.plugins.<name>.enabled`) for a name matching `[A-Za-z0-9_]{1,40}` and restarts pwnagotchi; it is refused otherwise.
- The `captures` reply's `convert` flag is true when `hcxpcapngtool` is installed. `capture_convert` runs it over one capture (a fixed command, no shell, bounded time and output) and returns its hashcat `22000` lines in `hashes`, with `count` and a `truncated` flag. It is refused with `unavailable` when the tool is absent and `no_hash` when the file holds no handshake.
- `rogue_attack` sends a fixed bettercap action for the capture's BSSID: `wifi.deauth` (`deauth`, all currently seen clients of that access point) or `wifi.assoc` (`assoc`, association request, which may yield a PMKID). They require bettercap's Wi-Fi module to be running and a currently visible access point; no action is sent for a capture without a valid BSSID. Lab actions set bettercap's `wifi.deauth.open`/`acquired` and `wifi.assoc.open`/`acquired` settings in the running bettercap session; those settings stay until bettercap restarts.
- The Pi logs only fixed action outcomes, never the network name, MAC address or position.
- These messages transmit radio frames. They are for networks the user owns or is authorised to test.

## Changing the protocol

Adding a field or a type keeps the version. Anything else increments `v`; the phone refuses versions it does not know with `version`.
