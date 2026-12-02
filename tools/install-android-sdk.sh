#!/usr/bin/env bash
set -euo pipefail

sdk="$(realpath -m "${1:?Usage: install-android-sdk.sh SDK_DIRECTORY}")"
temporary="$(mktemp -d)"
trap 'rm -rf "$temporary"' EXIT

download() {
    local archive="$1" checksum="$2" destination="$3" entry="$4"
    if [[ -f "$destination/$entry" ]]; then
        return
    fi
    curl --fail --silent --show-error --location --retry 2 \
        "https://dl.google.com/android/repository/$archive" -o "$temporary/$archive"
    printf '%s  %s\n' "$checksum" "$temporary/$archive" | sha1sum --check
    local unpacked
    unpacked="$(mktemp -d "$temporary/unpacked.XXXXXX")"
    unzip -q "$temporary/$archive" -d "$unpacked"
    local package
    package="$(find "$unpacked" -name "$entry" -type f -printf '%h\n')"
    test -f "$package/source.properties"
    mkdir -p "$destination"
    cp -a "$package/." "$destination/"
}

# Package checksums and filenames are from Google's Android SDK repository.
download platform-35_r02.zip 0bb560a90a7a2cbd0dd8348224d518b638fe7949 \
    "$sdk/platforms/android-35" android.jar
download build-tools_r35_linux.zip 2cfaa0bbb2336e9ec18ed3ecea84fa2e2af607bc \
    "$sdk/build-tools/35.0.0" aapt2
