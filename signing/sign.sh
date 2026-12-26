#!/usr/bin/env bash
# بيوقّع الـAPK بالمفتاح الجديد. المفتاح والباسورد في GitHub Secrets بس، ومش في الكود.
# الاستخدام: signing/sign.sh <unsigned.apk> <out.apk>
# signing/lineage.bin: شهادة انتقال من المفتاح القديم للجديد (مش سر)،
# عشان أندرويد 9 وأحدث يقبل المفتاح الجديد كتحديث عادي من غير مسح البرنامج.
set -euo pipefail
IN="$1"; OUT="$2"
HERE="$(cd "$(dirname "$0")" && pwd)"
if [ -z "${SIGNING_KEYSTORE_B64:-}" ] || [ -z "${SIGNING_PASSWORD:-}" ]; then
  echo "::error::SIGNING_KEYSTORE_B64 / SIGNING_PASSWORD مش موجودين في GitHub Secrets"
  exit 1
fi
export SIGNING_PASSWORD
if [ -n "${ANDROID_HOME:-}" ]; then
  BT="$(ls -d "$ANDROID_HOME"/build-tools/*/ | grep -E '/[0-9.]+/$' | sort -V | tail -1)"
  PATH="$BT:$PATH"
fi
T="$(mktemp -d)"; trap 'rm -rf "$T"' EXIT
printf '%s' "$SIGNING_KEYSTORE_B64" | tr -d '[:space:]' | base64 -d > "$T/ks.p12"
zipalign -f -p 4 "$IN" "$T/aligned.apk"
EXTRA=()
if apksigner sign --help | grep -q -- '--rotation-min-sdk-version'; then
  EXTRA=(--rotation-min-sdk-version 28)
fi
apksigner sign --lineage "$HERE/lineage.bin" "${EXTRA[@]}" --v4-signing-enabled false \
  --ks "$T/ks.p12" --ks-key-alias old --ks-pass env:SIGNING_PASSWORD \
  --next-signer --ks "$T/ks.p12" --ks-key-alias new --ks-pass env:SIGNING_PASSWORD \
  --out "$OUT" "$T/aligned.apk"
apksigner verify --verbose --print-certs "$OUT" | grep -vi '^WARNING'
