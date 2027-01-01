# Working on Gotchi Dock

For people and coding agents. The README says what the project does; this file says how to change it without breaking it.

## What is where

One repository, two programs that talk to each other:

- `app/`: the Android app. Kotlin, Compose, Glance. Android 12 (API 31) or later.
- `gotchidock.py`: the pwnagotchi plugin. One file, Python standard library only, root on a Pi Zero.

| Path, under `app/src/main/java/io/github/gotchidock/` | Role |
|---|---|
| `Dock.kt` | The state of the app and everything it does. Start here |
| `DockService.kt` | Foreground service that keeps `Dock` alive |
| `Store.kt` | Settings and paired devices on disk |
| `link/` | TLS server, SRP pairing, message parsing, choice of interfaces |
| `ui/` | Screens. `Root.kt` is the navigation, `Design.kt` the shared components, `Actions` in `Theme.kt` is all a screen can ask for |
| `widget/` | Home screen widget |

Read before changing the link: [docs/PROTOCOL.md](docs/PROTOCOL.md) and [docs/SECURITY.md](docs/SECURITY.md).

## Build and test

JDK 21, the Android SDK, `python3` and `openssl`.

    ./gradlew testDebugUnitTest lintDebug assembleRelease
    bash tests/run.sh
    python3 tools/check_apk.py app/build/outputs/apk/release/app-release-unsigned.apk

Run all three before you push. Lint warnings are errors. The Kotlin tests start the real Python link code, so a change on either side can break the other's tests.

- One test class: `./gradlew testDebugUnitTest --tests '*LogicTest*'`.
- Screen tests write pictures to `app/build/screens/`. Look at them after a visual change: the tests do not compare them.
- No Pi: `python3 tools/fake-gotchi/fake_gotchi.py --help`.
- README picture: run `*ReadmeTest*`, then `tools/readme_image.py`.
- Unit tests run the code before R8. A class created by reflection can pass them and crash in the release: add a rule to `app/proguard-rules.pro`. `tools/start-test.sh` opens a signed release APK on a connected emulator.

State what you ran and where: computer, emulator, real phone or real Pi. Do not report hardware as working from a unit test. Record hardware results in [docs/TESTING.md](docs/TESTING.md).

## Rules

Security:

- Everything from the network is hostile, a paired Pi included. Keep the limits on size, rate, depth, time and connections.
- No position, command or personal data before pairing. The Pi checks the phone's certificate before it sends its token.
- Do not invent cryptography. Do not weaken TLS 1.3, SRP or the pinned certificate.
- Listen only on the interfaces `LocalLinks` accepts. Never on all addresses or on mobile data.
- Unencrypted links stay off by default, and the app says what they expose.
- No path or shell command crosses the link. Captures go by identifier, log sources by a fixed list.
- No position, MAC address, network name, code or token in the app's or the plugin's own log messages.
- Only the launcher activity, the widget receiver and the Quick Settings tiles are exported. The system binds them, so each is guarded by its bind permission.

Scope:

- No Google services, WebView, telemetry, ads, account or third-party server. Map tiles stay optional and off.
- A new permission or native library must be justified in the change and added to `tools/check_apk.py`.

Repository:

- It is public. No real address, network name, position, host name or e-mail in code, tests, pictures or commits. Use made-up names and documentation ranges such as `192.0.2.0/24`.
- Never commit a key or keystore. Releases are signed in GitHub Actions.
- Every dependency is locked by checksum in `gradle/verification-metadata.xml`. After changing one, run `./gradlew --write-verification-metadata sha256 testDebugUnitTest lintDebug assembleRelease` and review the difference. Do not turn verification off.
- Pin GitHub Actions by commit.

## Style

- Text on screen is short and lives in `values/strings.xml` and `values-fr/strings.xml`. Change both. In settings, add a description only when it says what is exposed.
- The app talks like a pwnagotchi: playful in empty, waiting and good-news texts, in few words, and never forced. Errors, security, privacy and anything that asks for a decision stay plain.
- Material 3 Expressive. Screens are built from `Design.kt`: `Screen`, `Group`, `Entry`, `Buttons`, `Choice`, `Tile`. Buttons of one group have one size. No margin, corner or list style of its own in a screen.
- Colours come from `MaterialTheme.colorScheme`, so that Material You and the orange theme both work. The brand's orange is `#F15A24`.
- Comments explain why, not what.
- A protocol change goes into both programs, their tests and `docs/PROTOCOL.md`. Adding a field keeps the version.
- Commits: one subject, in the imperative.

## Traps

- **`main` is what Pis install.** The plugin repository address in the README points to it. A broken `gotchidock.py` there reaches users without a release.
- Newer Android versions list a tethered interface as a network, older ones do not. See `LocalLinks.role`.
- Satellites may never answer indoors. `Gps.kt` also uses the system's own estimate.
- Glance keeps a widget's content alive and only recomposes it. Read state inside `provideContent`.
- Turning the phone rebuilds the activity. Keep screen state in `rememberSaveable`.
- A Pi Zero has no clock battery. Use monotonic time and ages, never its date.
- Maven Central sometimes refuses GitHub's runners with a 429. That is why a mirror comes first in `settings.gradle.kts`.

## Release

Maintainer only. An agent asks before pushing a tag.

1. Raise `versionCode` and `versionName` in `app/build.gradle.kts`, `VERSION` in `gotchidock.py` (Pis only update when it rises, so raise it for a plugin fix too), and the APK name in the README.
2. Push `main`, then a tag `vX.Y.Z` equal to `versionName`.
3. Actions runs the tests, opens the APK on three Android versions, signs and publishes it.
4. Replace the generated notes with a few short lines.
