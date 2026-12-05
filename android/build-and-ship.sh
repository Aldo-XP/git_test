#!/bin/bash
# Build the signed Hearth widget app and put it on the Mac mini at
#   https://mac-mini.tailae7c59.ts.net:8443/hearth.apk   (behind the invite key, like the rest of Hearth)
# Usage (Git Bash on the PC):  bash android/build-and-ship.sh [--no-ship]
set -e
cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME:-C:\\Users\\smcev\\AppData\\Local\\Programs\\jdk17}"
export ANDROID_HOME="${ANDROID_HOME:-C:\\Users\\smcev\\AppData\\Local\\Android\\Sdk}"
GRADLE="${GRADLE:-$LOCALAPPDATA/Programs/gradle-8.11.1/bin/gradle.bat}"

# The house address + invite key get baked in from the /hearth skill's config, so the app
# works out of the box. secrets.properties is gitignored; nothing here prints the key.
if [ ! -f secrets.properties ]; then
  python - <<'PY'
import json, os
cfg = json.load(open(os.path.expanduser('~/.hearth/config.json')))
with open('secrets.properties', 'w') as f:
    f.write('baseUrl=%s\nkey=%s\n' % (cfg['url'].rstrip('/'), cfg['key']))
print('wrote secrets.properties from ~/.hearth/config.json')
PY
fi

"$GRADLE" assembleRelease --console=plain -q
APK=app/build/outputs/apk/release/app-release.apk
ls -la "$APK"

if [ "$1" != "--no-ship" ]; then
  scp -q "$APK" macmini:Hearth/public/hearth.apk
  echo "shipped -> https://mac-mini.tailae7c59.ts.net:8443/hearth.apk  (open it on the phone)"
fi
