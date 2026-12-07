#!/usr/bin/env bash
# Checks a built APK before it is published:
#   --not-debuggable        the manifest must not set android:debuggable
#   --signer <sha256>       the v2/v3 signing certificate must match
#   --same-signer-as <apk>  must be signed by the same certificate as <apk>
# Prints the signer fingerprint. Needs Android build-tools (apksigner, aapt2).
set -euo pipefail

apk="${1:?apk}"; shift
[ -s "$apk" ] || { echo "::error::Missing or empty APK: $apk"; exit 1; }

bt="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}/build-tools"
bt="$(ls -d "$bt"/*/ 2>/dev/null | sort -V | tail -n1)"
[ -n "$bt" ] || { echo "::error::Android build-tools not found"; exit 1; }

signer_of() {
  # The label differs between build-tools versions: "Signer #1 certificate
  # SHA-256 digest: <hex>" (36.0.0) or "V2 Signer: certificate SHA-256
  # digest: <hex>" (newer). Take the first one, whatever its prefix.
  local out
  out="$("$bt/apksigner" verify --print-certs "$1")"
  awk '/Signer.*certificate SHA-256 digest: / { sub(/.*certificate SHA-256 digest: /, ""); print; exit }' <<< "$out"
}

"$bt/apksigner" verify "$apk"
signer="$(signer_of "$apk")"
if [ -z "$signer" ]; then
  echo "::error::Could not read the signer of $apk. apksigner reported:"
  "$bt/apksigner" verify --print-certs "$apk" | grep -i 'certificate' || true
  exit 1
fi
echo "$(basename "$apk") signer SHA-256: $signer"

while [ $# -gt 0 ]; do
  case "$1" in
    --not-debuggable)
      # Capture first: with pipefail, `aapt2 | grep -q` reports failure when
      # grep exits early and aapt2 gets SIGPIPE, hiding a match.
      badging="$("$bt/aapt2" dump badging "$apk")"
      if grep -qx 'application-debuggable' <<< "$badging"; then
        echo "::error::$apk is debuggable"; exit 1
      fi
      echo "$(basename "$apk") is not debuggable."
      shift ;;
    --signer)
      [ "$signer" = "$2" ] || { echo "::error::$apk is signed by $signer, expected $2"; exit 1; }
      shift 2 ;;
    --same-signer-as)
      other="$(signer_of "$2")"
      [ "$signer" = "$other" ] || { echo "::error::$apk ($signer) and $2 ($other) have different signers"; exit 1; }
      echo "Same signer as $(basename "$2")."
      shift 2 ;;
    *) echo "::error::Unknown option $1"; exit 1 ;;
  esac
done
