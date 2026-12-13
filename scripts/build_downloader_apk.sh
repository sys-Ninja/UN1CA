#!/usr/bin/env bash
# Copyright (c) 2026 sys-Ninja
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Builds the UnicaDownloader priv-app APK and drops the signed binary into the
# mediadownloader ROM mod so apply_modules.sh can pick it up.
#
# Requires JDK 17 and the Android SDK (ANDROID_HOME/ANDROID_SDK_ROOT).
# Gradle 8.9 is downloaded on demand if no suitable gradle is on PATH.

set -e

SRC_DIR="$(dirname "$(readlink -f "$0")")/.."
APP_DIR="$SRC_DIR/unica/apps/mediadownloader"
OUT_APK="$SRC_DIR/unica/mods/videodownloader/system/priv-app/UnicaDownloader/UnicaDownloader.apk"
GRADLE_VERSION="8.9"

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ] || [ ! -d "$SDK" ]; then
    echo "Android SDK not found. Set ANDROID_HOME." >&2
    exit 1
fi

GRADLE_BIN="$(command -v gradle || true)"
# The AGP/Kotlin plugin versions used here do not support Gradle 9+, which
# newer runner images ship by default; fall back to the pinned 8.x download.
if [ -n "$GRADLE_BIN" ] && ! "$GRADLE_BIN" --version 2>/dev/null | grep -q '^Gradle 8\.'; then
    GRADLE_BIN=""
fi
if [ -z "$GRADLE_BIN" ]; then
    GRADLE_HOME="$SRC_DIR/out/gradle-$GRADLE_VERSION"
    if [ ! -x "$GRADLE_HOME/bin/gradle" ]; then
        echo "Downloading Gradle $GRADLE_VERSION..."
        mkdir -p "$SRC_DIR/out"
        curl -fsSL -o "$SRC_DIR/out/gradle.zip" \
            "https://services.gradle.org/distributions/gradle-$GRADLE_VERSION-bin.zip"
        unzip -q -o "$SRC_DIR/out/gradle.zip" -d "$SRC_DIR/out"
        rm -f "$SRC_DIR/out/gradle.zip"
    fi
    GRADLE_BIN="$GRADLE_HOME/bin/gradle"
fi

echo "Gradle: $GRADLE_BIN"
echo "Output: $OUT_APK"

(cd "$APP_DIR" && "$GRADLE_BIN" --no-daemon assembleRelease)

UNSIGNED="$APP_DIR/app/build/outputs/apk/release/app-release-unsigned.apk"
if [ ! -f "$UNSIGNED" ]; then
    UNSIGNED="$APP_DIR/app/build/outputs/apk/release/app-release.apk"
fi
if [ ! -f "$UNSIGNED" ]; then
    echo "Gradle output APK not found." >&2
    exit 1
fi

BUILD_TOOLS="$(find "$SDK/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n 1)"
if [ -z "$BUILD_TOOLS" ]; then
    echo "Android build-tools not found in $SDK." >&2
    exit 1
fi

CERT_PREFIX="aosp"
if [ -s "$SRC_DIR/security/unica_platform.pk8" ] && \
        [ -s "$SRC_DIR/security/unica_platform.x509.pem" ]; then
    CERT_PREFIX="unica"
fi
echo "Signing with ${CERT_PREFIX}_platform key"

ALIGNED="$APP_DIR/app/build/outputs/apk/release/aligned.apk"
"$BUILD_TOOLS/zipalign" -f -p 4 "$UNSIGNED" "$ALIGNED"

mkdir -p "$(dirname "$OUT_APK")"
"$BUILD_TOOLS/apksigner" sign \
    --key "$SRC_DIR/security/${CERT_PREFIX}_platform.pk8" \
    --cert "$SRC_DIR/security/${CERT_PREFIX}_platform.x509.pem" \
    --out "$OUT_APK" \
    "$ALIGNED"

echo "Done: $OUT_APK"
