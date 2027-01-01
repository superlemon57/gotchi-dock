#!/usr/bin/env bash
# One-shot installer for the Gotchi Dock plugin on a pwnagotchi.
#
#   sudo bash install.sh
#
# It copies the plugin, turns it on, and offers the optional extras (hcxtools for
# the capture converter, and the boot-progress service). It only writes under
# /etc/pwnagotchi and /usr/local; nothing leaves the Pi. Re-running it is safe.
set -euo pipefail

REPO="https://raw.githubusercontent.com/superlemon57/gotchi-dock/main"
CONFIG="/etc/pwnagotchi/config.toml"
CONFD="/etc/pwnagotchi/conf.d"
HERE="$(cd "$(dirname "$0")" && pwd)"

say() { printf '\033[1m%s\033[0m\n' "$*"; }
ask() { # ask "question" -> 0 for yes (default yes). Reads the terminal, so it also
        # works under "curl | sudo bash" (stdin is the script). No terminal: skip.
        # stderr is redirected before /dev/tty so a missing terminal stays quiet.
    local reply
    printf '%s [Y/n] ' "$1" 2>/dev/null >/dev/tty || true
    if read -r reply 2>/dev/null </dev/tty; then
        case "$reply" in [nN]*) return 1 ;; *) return 0 ;; esac
    fi
    return 1
}

[ "$(id -u)" -eq 0 ] || { echo "Run it with sudo: sudo bash install.sh" >&2; exit 1; }
if ! command -v pwnagotchi >/dev/null 2>&1 && [ ! -d /etc/pwnagotchi ]; then
    echo "This does not look like a pwnagotchi (no /etc/pwnagotchi). Run it on the Pi." >&2
    exit 1
fi

# 1. The plugin file: use the copy next to this script, or fetch it.
src="$HERE/gotchidock.py"
if [ ! -f "$src" ]; then
    say "Downloading the plugin from $REPO"
    src="$(mktemp)"
    trap 'rm -f "$src"' EXIT
    if command -v curl >/dev/null 2>&1; then curl -fsSL "$REPO/gotchidock.py" -o "$src"
    elif command -v wget >/dev/null 2>&1; then wget -qO "$src" "$REPO/gotchidock.py"
    else echo "Need curl or wget to download the plugin." >&2; exit 1
    fi
fi
grep -q "^VERSION = " "$src" || { echo "The plugin file looks wrong; aborting." >&2; exit 1; }
python3 -c "import ast,sys; ast.parse(open(sys.argv[1]).read())" "$src"

# 2. Where pwnagotchi keeps custom plugins: read the config, else a sensible default.
# Match both "main.custom_plugins = ..." and, under a [main] table, "custom_plugins = ...".
custom="$(grep -E '^\s*(main\.)?custom_plugins\s*=' "$CONFIG" 2>/dev/null | head -1 | sed -E 's/.*=\s*"?([^"#]*)"?.*/\1/' | xargs || true)"
[ -n "$custom" ] || custom="/usr/local/share/pwnagotchi/custom-plugins"
install -d -m 755 "$custom"
install -m 644 "$src" "$custom/gotchidock.py"
say "Installed the plugin in $custom"

# 3. Turn it on through a conf.d drop-in, the same mechanism the app uses.
install -d -m 755 "$CONFD"
umask 077
cat > "$CONFD/gotchidock.toml" <<EOF
# Written by install.sh. Turns the Gotchi Dock plugin on.
main.custom_plugins = "$custom"
main.plugins.gotchidock.enabled = true
EOF
say "Enabled the plugin in $CONFD/gotchidock.toml"

# 4. The capture converter needs hcxpcapngtool (package hcxtools).
if command -v hcxpcapngtool >/dev/null 2>&1; then
    say "hcxtools already present; the app can convert captures to hashcat 22000."
elif ask "Install hcxtools, so the app can convert captures to hashcat 22000?"; then
    apt-get update && apt-get install -y hcxtools
fi

# 5. The real evil twin needs hostapd and dnsmasq (lab use only).
if command -v hostapd >/dev/null 2>&1 && command -v dnsmasq >/dev/null 2>&1; then
    say "hostapd and dnsmasq already present; the real evil twin is available."
elif ask "Install hostapd and dnsmasq, for the lab-only real evil twin?"; then
    apt-get update && apt-get install -y hostapd dnsmasq
    # The plugin starts them on demand; leave the system services off.
    systemctl disable --now hostapd dnsmasq 2>/dev/null || true
fi

# 6. The boot-progress service (useful once the app has paired at least once).
if ask "Install the boot-progress service now (helps after you have paired the app)?"; then
    python3 "$custom/gotchidock.py" install-boot
    say "Boot service installed. It reports progress while pwnagotchi starts."
fi

# 7. The Rogue AP page needs bettercap's local REST API; we do not touch that config.
say "Done."
echo
echo "Next:"
echo "  - Restart pwnagotchi to load the plugin:  sudo systemctl restart pwnagotchi"
echo "  - Open the app and pair with the six digits shown on the Pi's screen."
echo "  - The lab-only Rogue AP page also needs bettercap's api.rest enabled in [bettercap]."
if ask "Restart pwnagotchi now?"; then
    systemctl restart pwnagotchi
fi
