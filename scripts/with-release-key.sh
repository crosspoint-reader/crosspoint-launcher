#!/bin/bash
# Supply the Android keystore to a single build or signing command.
set -euo pipefail

export CROSSPOINT_KEYSTORE="${CROSSPOINT_KEYSTORE:-$HOME/.android/crosspoint-release.jks}"
if [[ -f "$CROSSPOINT_KEYSTORE" ]]; then
    if [[ -z "${CROSSPOINT_KEYSTORE_PASSWORD:-}" ]]; then
        CROSSPOINT_KEYSTORE_PASSWORD=$(security find-generic-password -a crosspoint-release -s crosspoint-release-keystore -w)
    fi
    export CROSSPOINT_KEYSTORE_PASSWORD
    exec "$@"
fi

if [[ "$CROSSPOINT_KEYSTORE" != "$HOME/.android/crosspoint-release.jks" ]]; then
    echo "Keystore not found: $CROSSPOINT_KEYSTORE" >&2
    exit 1
fi

umask 077
key_dir=$(mktemp -d "${TMPDIR:-/tmp}/crosspoint-sign.XXXXXXXX")
CROSSPOINT_KEYSTORE="$key_dir/crosspoint-release.jks"
trap 'rm -f "$CROSSPOINT_KEYSTORE"; rmdir "$key_dir"' EXIT
trap 'exit 1' HUP INT TERM

item=(--vault-name Personal --item-title "CrossPoint Android release signing")
pass-cli item view "${item[@]}" --field keystore_b64 | base64 -d > "$CROSSPOINT_KEYSTORE"
CROSSPOINT_KEYSTORE_PASSWORD=$(pass-cli item view "${item[@]}" --field store_password)
export CROSSPOINT_KEYSTORE_PASSWORD
"$@"
