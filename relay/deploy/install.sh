#!/usr/bin/env bash
# Builds the relay and installs it for the current user's systemd.
# Needs JDK 17 and Gradle on PATH (source scripts/env.sh).
set -euo pipefail
cd "$(dirname "$0")/../.."
gradle -q :relay:installDist
dest="$HOME/.local/share/deciqueue-relay"
rm -rf "$dest.new"
cp -r relay/build/install/relay "$dest.new"
rm -rf "$dest.old"
[ -d "$dest" ] && mv "$dest" "$dest.old"
mv "$dest.new" "$dest"
mkdir -p "$HOME/.config/systemd/user" "$HOME/.config/deciqueue-relay"
cp relay/deploy/deciqueue-relay.service "$HOME/.config/systemd/user/"
[ -f "$HOME/.config/deciqueue-relay/relay.env" ] || cp relay/deploy/relay.env.example "$HOME/.config/deciqueue-relay/relay.env"
systemctl --user daemon-reload
echo "Installed in $dest. Edit ~/.config/deciqueue-relay/relay.env, then: systemctl --user enable --now deciqueue-relay (or restart)."
