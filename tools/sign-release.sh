#!/bin/sh
# Prepodpíše release APK schémami v1 + v2 + v3 tým istým kľúčom (app/debug.keystore) ako doterajšie verzie,
# takže sa nainštaluje priamo cez starú verziu. AGP pri minSdk 26 podpis v1 vynechá, apksigner ho pridá.
# Použitie: tools/sign-release.sh [výstup.apk]   (potrebuje ANDROID_HOME a JDK 17 v PATH)
set -e
cd "$(dirname "$0")/.."
BT="${ANDROID_HOME:?nastav ANDROID_HOME}/build-tools/35.0.0"
IN=app/build/outputs/apk/release/app-release.apk
OUT="${1:-app/build/outputs/apk/release/app-release-v130.apk}"
"$BT/apksigner" sign --ks app/debug.keystore --ks-pass pass:android --ks-key-alias androiddebugkey --key-pass pass:android \
    --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --out "$OUT" "$IN"
"$BT/apksigner" verify --min-sdk-version 21 --verbose --print-certs "$OUT" | grep -E "Verifies|scheme \(|SHA-256 digest"
