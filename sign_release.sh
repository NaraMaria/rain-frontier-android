#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
KEYSTORE="${RAIN_KEYSTORE_PATH:-$HOME/.rain-frontier/release.p12}"
ALIAS="${RAIN_KEY_ALIAS:-rainfrontier}"
APKSIGNER="${ANDROID_HOME:-$HOME/Android/Sdk}/build-tools/36.0.0/apksigner"
ZIPALIGN="${ANDROID_HOME:-$HOME/Android/Sdk}/build-tools/36.0.0/zipalign"

if [ ! -x "$APKSIGNER" ] || [ ! -x "$ZIPALIGN" ]; then
  echo "ERROR: apksigner/zipalign not found in build-tools/36.0.0" >&2
  exit 1
fi

if [ ! -f "$KEYSTORE" ]; then
  echo "[1/2] Creating new release keystore at: $KEYSTORE"
  mkdir -p "$(dirname "$KEYSTORE")"
  chmod 700 "$(dirname "$KEYSTORE")"
  keytool -genkeypair -v \
    -storetype PKCS12 \
    -keystore "$KEYSTORE" \
    -alias "$ALIAS" \
    -keyalg RSA \
    -keysize 4096 \
    -validity 10000 \
    -dname "CN=Rain Frontier Android, O=Rain Frontier Community, C=ID"
  chmod 600 "$KEYSTORE"
  echo "IMPORTANT: Back up $KEYSTORE and your password privately. NEVER commit it to Git!"
fi

PASS="${RAIN_STORE_PASSWORD:-}"
if [ -z "$PASS" ]; then
  read -rsp "Keystore password ($KEYSTORE): " PASS
  echo
fi

echo "[2/2] Aligning & signing release APKs in place..."
for name in RainFrontier-Standard.apk RainFrontier-Ludashi.apk; do
  src="$ROOT/build/$name"
  if [ ! -f "$src" ]; then
    echo "Skipping missing $src"
    continue
  fi
  aligned="$ROOT/build/${name%.apk}.aligned.tmp"
  signed="$ROOT/build/${name%.apk}.signed.tmp"
  rm -f "$aligned" "$signed" "$src.idsig"
  "$ZIPALIGN" -p -f 4 "$src" "$aligned"
  "$APKSIGNER" sign \
    --ks "$KEYSTORE" \
    --ks-key-alias "$ALIAS" \
    --ks-pass "pass:$PASS" \
    --out "$signed" \
    "$aligned"
  rm -f "$aligned"
  "$APKSIGNER" verify --print-certs "$signed" | head -n 3
  mv -f "$signed" "$src"
  rm -f "$src.idsig" "$signed.idsig"
  echo "OK: $src"
done
