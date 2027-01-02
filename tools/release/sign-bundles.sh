#!/usr/bin/env bash
# Sign ridehud-{phone,watch}-<version>-unsigned.aab with the upload key. Reads KEYSTORE (base64), KEYSTORE_PASSWORD and CERT_SHA256 from the environment.
set -euo pipefail

folder="$1"
version="$2"
for name in KEYSTORE KEYSTORE_PASSWORD CERT_SHA256; do
  [[ -n "${!name:-}" ]] || { echo "error: $name is not set" >&2; exit 1; }
done

umask 077
keys="$(mktemp -d "${TMPDIR:-/tmp}/sign.XXXXXX")"
trap 'rm -rf "$keys"' EXIT
printf '%s' "$KEYSTORE" | base64 --decode > "$keys/upload.jks"

for kind in phone watch; do
  signed="$folder/ridehud-$kind-$version.aab"
  jarsigner -keystore "$keys/upload.jks" -storepass:env KEYSTORE_PASSWORD -signedjar "$signed" "$folder/ridehud-$kind-$version-unsigned.aab" upload > "$keys/log" || { cat "$keys/log" >&2; exit 1; }
  # jarsigner and keytool also succeed on an unsigned bundle, so their output decides.
  [[ "$(jarsigner -verify "$signed")" == *"jar verified."* ]] || { echo "error: $signed is not signed" >&2; exit 1; }
  found="$(keytool -printcert -jarfile "$signed" | sed -n 's/^[[:space:]]*SHA256: //p')"
  [[ "$found" == "$CERT_SHA256" ]] || { echo "error: $signed is signed with another key (${found:-none}) than UPLOAD_CERT_SHA256" >&2; exit 1; }
  echo "Signed $(basename "$signed")"
done
