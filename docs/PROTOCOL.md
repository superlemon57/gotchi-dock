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
| `cmd` | `id`, `do`: `reboot`, `shutdown`, `restart_auto`, `restart_manual` |
| `captures` | `id`, `offset`. Reply: `items` (`id`, `name`, `ext`, `size`, `time`, `gps`), `total` |
| `capture_get` | `id`, `item`, `offset`. Reply: `data` (base64, 48 KiB at most), `size` |
| `capture_delete` | `id`, `item` |
| `log_open` | `src`: `pwnagotchi`, `bettercap`, `system`; `cursor` or null |
| `log_close` | |
| `ping` | every 15 s; either side closes after 45 s of silence |

The `boot` role accepts `log_open` (`system`), `log_close` and `ping` only. It ends when the phone reports `{"t":"bye"}`, sent once the plugin is connected.

## Changing the protocol

Adding a field or a type keeps the version. Anything else increments `v`; the phone refuses versions it does not know with `version`.
