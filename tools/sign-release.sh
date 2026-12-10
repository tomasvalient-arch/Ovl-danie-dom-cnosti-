#!/bin/sh
# Prepodpíše release APK schémami v1 + v2 + v3 tým istým kľúčom (app/debug.keystore) ako doterajšie verzie,
# takže sa nainštaluje priamo cez starú verziu. AGP pri minSdk 26 podpis v1 vynechá, apksigner ho pridá
# (v1 potrebujú niektoré telefóny, napr. Xiaomi / POCO, pri kontrole balíka).
# Použitie: tools/sign-release.sh [výstup.apk]   (potrebuje ANDROID_HOME a JDK 17 v PATH; BUILD_TOOLS=<priečinok> prepíše výber)
# Beží aj v GitHub Actions (workflow build.yml), takže hotové Domov.apk je podpísané rovnako ako doteraz.
set -e
cd "$(dirname "$0")/.."
: "${ANDROID_HOME:=${ANDROID_SDK_ROOT:-}}"
BT="${BUILD_TOOLS:-}"
if [ -z "$BT" ]; then
    [ -n "$ANDROID_HOME" ] || { echo "Nastav ANDROID_HOME." >&2; exit 1; }
    # najnovšie build-tools, v ktorých je apksigner
    for d in $(ls -1 "$ANDROID_HOME/build-tools" 2>/dev/null | sort -V); do
        [ -x "$ANDROID_HOME/build-tools/$d/apksigner" ] && BT="$ANDROID_HOME/build-tools/$d"
    done
fi
[ -x "$BT/apksigner" ] || { echo "Nenašiel som apksigner (build-tools)." >&2; exit 1; }
IN=app/build/outputs/apk/release/app-release.apk
OUT="${1:-app/build/outputs/apk/release/app-release-v132.apk}"
"$BT/apksigner" sign --ks app/debug.keystore --ks-pass pass:android --ks-key-alias androiddebugkey --key-pass pass:android \
    --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --out "$OUT" "$IN"
RES=$("$BT/apksigner" verify --min-sdk-version 21 --verbose --print-certs "$OUT")
echo "$RES" | grep -E "Verifies|scheme \(|SHA-256 digest"
# poistka: musia byť všetky tri schémy, inak by sa APK na niektorých telefónoch nenainštalovalo
for v in "v1 scheme (JAR signing): true" "v2 scheme (APK Signature Scheme v2): true" "v3 scheme (APK Signature Scheme v3): true"; do
    echo "$RES" | grep -q -F "$v" || { echo "CHYBA: chýba podpis – $v" >&2; exit 1; }
done
