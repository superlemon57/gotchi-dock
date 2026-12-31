# Threat model

The app knows where the user is and accepts network connections. Everything that arrives on that port is hostile until proven otherwise, including data from a paired Pi.

## What is protected

| Asset | Where it lives |
|---|---|
| Phone position | Phone memory, sent to paired Pis only |
| Phone TLS private key | Android Keystore, StrongBox when present, not exportable |
| Pi token (256 bits) | Pi: root-only file. Phone: SHA-256 of it only |
| Captures, network names, MAC addresses, logs | Pi storage, phone memory while displayed |
| Reboot and shutdown commands | Accepted by the Pi from paired phones only |

## Link

1. TLS 1.3 only. The phone is always the TLS server, whichever side opened the TCP connection.
2. Pairing: the Pi shows a 6-digit code on its own screen. The user types it in the app. Both sides run SRP-6a (RFC 5054, 3072-bit group, SHA-256). Key confirmation covers the hash of the phone certificate as seen by each side, so a relay with another certificate fails.
3. The Pi then pins that certificate and receives no other trust anchor. The phone stores the hash of a random token issued by the Pi inside the confirmed session.
4. Every later connection: the Pi checks the pinned certificate **before** sending its token. The phone checks the token before sending anything about the user.

Certificate dates are ignored on purpose: the Pi Zero has no battery-backed clock. The pin is an exact match on the certificate hash, so dates add nothing. Replay is prevented by TLS 1.3 record protection; 0-RTT is not used.

The Python standard library provides TLS, SHA-256, HMAC, a random source and modular exponentiation. SRP is written from the RFC and checked against its published test vectors. It is not constant-time; each code is used once.

## Attackers

| Attacker | What they can do | What stops them | What remains |
|---|---|---|---|
| Machine on the same network | Connect to the port, listen, alter traffic | TLS, pairing, per-address connection limits, listening only on selected interfaces | Can see that the port is open, and can occupy connection slots |
| Someone recording a pairing | Try codes offline | SRP: a transcript gives no way to test a guess | One online guess per attempt, 3 attempts, then a 10-minute lock |
| Fake Pi | Ask for the position | No token, no position. Pairing needs a code typed by the user | The user can be tricked into pairing a fake Pi they are holding |
| Fake phone | Get captures, send commands | The Pi checks the pinned certificate first | During an open pairing window, someone who can read the Pi's screen can pair |
| Compromised or stolen Pi | Send malformed data; read the positions already in `.gps.json` files | Strict parser, size and rate limits, PNG checks, text shown as text. Removing the device revokes it at once | While paired it receives the live position. That is its purpose |
| Another app on the phone | Connect to the port, send intents | Same pairing; components not exported; immutable `PendingIntent`s | Can see that a port is open |
| Lost phone | Open the app | Android lock screen, no backup, position and network names hidden from widget and lock screen by default | An unlocked phone gives full access |
| Malicious dependency | Run inside the app | Few dependencies, checksum verification, CI actions pinned by commit | A compromised version accepted by a maintainer |

## The Pi's web interface can show the code

pwnagotchi serves a picture of its screen on `/ui`, without a password by default. During pairing that picture contains the code. Anyone who can reach port 8080 of the Pi in those two minutes can read it. They would still have to be the phone the Pi is connected to. Pair over USB or Bluetooth, or set a web password first.

If the stock `gps` plugin is on, the same picture shows the coordinates, which this plugin fills in. Turn the `gps` plugin off to keep them off the screen.

## Unencrypted links

The PwnDroid plugin and pwnagotchi's web interface use plain text. Both are off by default and enabled per device. The app then shows what is exposed: the position for PwnDroid; the face, the commands and the web password for the web interface. The app refuses plain HTTP to any address that is not one of those devices, and to any public address, so a wrong name cannot send the web password across the internet. PwnDroid's plugin has no authentication, so its position listener accepts only the address the user approved.

## Limits enforced by the parser

| | Before authentication | After |
|---|---|---|
| Line length | 4 KiB | 512 KiB phone side, 16 KiB Pi side |
| JSON depth | 8 | 8 |
| Time to authenticate | 10 s, or 150 s in pairing | |
| Connections | 8 per interface, 3 per address | 1 per role and device |
| Rate | | Phone: 2000 messages and 128 MiB per 10 s. Pi: 20 messages per second |
| Pi side TLS handshake | 20 s in all | |
| Image | | 512 KiB, 1024 x 1024 pixels, dimensions read before decoding |

Captures are addressed by an opaque identifier that the Pi looks up in its own list. Log sources are a fixed list. Neither side accepts a path or a shell command.

## Not covered

- A rooted phone or a Pi whose root account is compromised.
- Traffic analysis: the size and timing of messages are visible.
- Denial of service by someone on the same link. On a shared network they can keep the port busy; USB and Bluetooth have their own places.
