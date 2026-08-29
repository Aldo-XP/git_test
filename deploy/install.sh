#!/bin/bash
# One-time setup on the Mac mini: installs Hearth as a login item that
# auto-starts and stays running (launchd), and keeps the Mac awake.
#   bash deploy/install.sh
set -e

APP_DIR="$(cd "$(dirname "$0")/.." && pwd)"
NODE_BIN="$(command -v node || true)"
if [ -z "$NODE_BIN" ]; then
  echo "Node.js isn't installed. Install it first:  brew install node   (or from nodejs.org)"
  exit 1
fi

mkdir -p "$APP_DIR/data" "$HOME/Library/LaunchAgents"
PLIST="$HOME/Library/LaunchAgents/com.hearth.app.plist"
sed -e "s|__NODE__|$NODE_BIN|g" -e "s|__DIR__|$APP_DIR|g" \
  "$APP_DIR/deploy/com.hearth.app.plist" > "$PLIST"

UID_N="$(id -u)"
launchctl bootout "gui/$UID_N/com.hearth.app" 2>/dev/null || true
launchctl bootstrap "gui/$UID_N" "$PLIST" 2>/dev/null || launchctl load "$PLIST"
launchctl kickstart "gui/$UID_N/com.hearth.app" 2>/dev/null || true

echo ""
echo "✅ Hearth is running and will auto-start at login → http://localhost:4747"
echo ""
echo "Keeping the Mac awake so the app never disappears (asks for your password):"
if sudo pmset -a sleep 0 displaysleep 10 autorestart 1; then
  echo "✅ Mac will stay awake (display can still sleep) and auto-restart after power failure."
else
  echo "⚠️  Skipped. Run it yourself later:  sudo pmset -a sleep 0 displaysleep 10 autorestart 1"
fi
echo ""
echo "Tip: System Settings → Users & Groups → turn ON automatic login for this user,"
echo "so Hearth comes back on its own after a reboot."
