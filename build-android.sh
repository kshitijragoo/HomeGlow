#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
python3 bridge/provision.py
cd android
./gradlew :app:assembleRelease :app:lintRelease --console=plain
cd ..
mkdir -p dist
cp android/app/build/outputs/apk/release/app-release.apk dist/HomeGlow.apk.tmp
mv dist/HomeGlow.apk.tmp dist/HomeGlow.apk
python3 bridge/publish_update.py dist/HomeGlow.apk
sha256sum dist/HomeGlow.apk
