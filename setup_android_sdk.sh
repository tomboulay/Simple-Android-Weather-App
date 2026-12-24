#!/usr/bin/env bash
#
# setup_android_sdk.sh
#
# Installs everything needed to build Android apps on a RunPod pod (or any
# Ubuntu/Debian machine where you're root):
#   - a Java JDK (21 if available, otherwise 17)
#   - Android SDK command-line tools (latest)
#   - platform-tools, an Android platform and build-tools
#
# Running it means you accept the Android SDK license agreements:
# https://developer.android.com/studio/terms
#
# The SDK, Gradle's download cache and the debug signing key go under /workspace,
# which RunPod keeps when the pod is stopped. That way:
#   - restarting the pod only needs this script to reinstall the JDK (quick);
#     the SDK is already there
#   - builds after the first one reuse Gradle's cache
#   - every APK is signed with the same debug key, so a new build installs over
#     the old one on your phone without uninstalling first
#
# Some volumes don't allow running programs. If that's the case here, the SDK and
# Gradle's cache go under /opt instead (and are reinstalled after a pod restart);
# the signing key and settings still stay on the volume.
#
# Usage (on the pod):
#   bash setup_android_sdk.sh
#
# Optional settings (environment variables):
#   ANDROID_API=37.1          Android platform to install (default 37.1)
#   BUILD_TOOLS=36.0.0        build-tools version (default 36.0.0)
#   BASE_DIR=/workspace       where to put the SDK and caches (default /workspace,
#                             or /opt if /workspace doesn't exist)
#
# Safe to run more than once; it skips what's already installed.

set -euo pipefail

ANDROID_API="${ANDROID_API:-37.1}"
BUILD_TOOLS="${BUILD_TOOLS:-36.0.0}"

if [[ -z "${BASE_DIR:-}" ]]; then
    if [[ -d /workspace && -w /workspace ]]; then BASE_DIR=/workspace; else BASE_DIR=/opt; fi
fi

ENV_FILE="$BASE_DIR/android-env.sh"

log()  { printf '\n\033[1;34m==> %s\033[0m\n' "$*"; }
warn() { printf '\033[1;33mWarning: %s\033[0m\n' "$*" >&2; }
die()  { printf '\033[1;31mError: %s\033[0m\n' "$*" >&2; exit 1; }

# can_run_programs DIR: whether a program stored in DIR can be started. Fails on volumes
# that are mounted "noexec" or that ignore execute permissions.
can_run_programs() {
    local probe result=1
    mkdir -p "$1"
    probe="$(mktemp "$1/.exec-test.XXXXXX")" || return 1
    printf '#!/bin/sh\nexit 0\n' > "$probe"
    chmod 755 "$probe" 2>/dev/null || true
    if "$probe" 2>/dev/null; then result=0; fi
    rm -f "$probe"
    return "$result"
}

# Programs (the SDK, Android CLI, and Gradle's cache, which contains build tools) need a folder they can run from
TOOLS_DIR="$BASE_DIR"
if ! can_run_programs "$TOOLS_DIR"; then
    TOOLS_DIR=/opt/android-build
    can_run_programs "$TOOLS_DIR" || die "Programs can't be run from $BASE_DIR or $TOOLS_DIR."
    warn "Programs can't be run from $BASE_DIR, so the SDK goes in $TOOLS_DIR. It will be reinstalled after a pod restart."
fi
ANDROID_HOME="$TOOLS_DIR/android-sdk"
GRADLE_USER_HOME="$TOOLS_DIR/.gradle"
ANDROID_USER_HOME="$TOOLS_DIR/.android"

# Use sudo only if we're not root (RunPod pods normally run as root)
SUDO=""
if [[ $EUID -ne 0 ]]; then
    command -v sudo >/dev/null || die "Run this as root, or install sudo."
    SUDO="sudo"
fi

command -v apt-get >/dev/null || die "This script needs an Ubuntu or Debian image (apt-get not found)."

# ---------------------------------------------------------------------------
log "Installing system packages (JDK, unzip, rsync, ...)"
# ---------------------------------------------------------------------------
export DEBIAN_FRONTEND=noninteractive
$SUDO apt-get update -qq

# Pick the newest JDK the image's package list offers (AGP 9 needs 17 or newer)
JDK_PKG=""
for v in 21 17; do
    if apt-cache show "openjdk-${v}-jdk-headless" >/dev/null 2>&1; then
        JDK_PKG="openjdk-${v}-jdk-headless"
        break
    fi
done
[[ -n "$JDK_PKG" ]] || die "No OpenJDK 17 or 21 package found for this image."

$SUDO apt-get install -y -qq --no-install-recommends \
    "$JDK_PKG" curl ca-certificates unzip zip rsync git >/dev/null

JAVA_BIN="$(readlink -f "$(command -v java)")"
JAVA_HOME="${JAVA_BIN%/bin/java}"
echo "Java: $("$JAVA_HOME/bin/java" -version 2>&1 | grep -m1 version)"

# ---------------------------------------------------------------------------
log "Installing Android command-line tools into $ANDROID_HOME"
# ---------------------------------------------------------------------------
mkdir -p "$ANDROID_HOME" "$GRADLE_USER_HOME" "$ANDROID_USER_HOME"
ANDROID_CLI="$ANDROID_HOME/cmdline-tools/latest/bin/android"

if [[ -x "$ANDROID_CLI" ]]; then
    echo "Already installed."
else
    # Find the newest command-line tools package in Google's repository list
    REPO_XML="$(curl -fsSL https://dl.google.com/android/repository/repository2-3.xml)" \
        || die "Couldn't reach dl.google.com. Check the pod's internet access."
    ZIP_NAME="$(grep -o 'commandlinetools-linux-[0-9]*_latest\.zip' <<<"$REPO_XML" \
        | sort -t- -k3 -n | tail -1)"
    [[ -n "$ZIP_NAME" ]] || die "Couldn't find the command-line tools download."
    echo "Downloading $ZIP_NAME"

    TMP="$(mktemp -d)"
    curl -fsSL -o "$TMP/cmdline-tools.zip" "https://dl.google.com/android/repository/$ZIP_NAME"
    unzip -q "$TMP/cmdline-tools.zip" -d "$TMP"
    # The zip contains "cmdline-tools/"; the SDK layout expects it at cmdline-tools/latest/
    rm -rf "$ANDROID_HOME/cmdline-tools/latest"
    mkdir -p "$ANDROID_HOME/cmdline-tools"
    mv "$TMP/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
    rm -rf "$TMP"
fi

export JAVA_HOME ANDROID_HOME ANDROID_SDK_ROOT="$ANDROID_HOME" ANDROID_USER_HOME
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$PATH"

# ---------------------------------------------------------------------------
log "Installing platform-tools, platforms/android-$ANDROID_API, build-tools/$BUILD_TOOLS"
# ---------------------------------------------------------------------------
# "android" (Android CLI) replaces sdkmanager. On first use it downloads its main program into
# ANDROID_USER_HOME, so that has to be a folder programs can run from. It has no separate step
# for accepting licenses; installing the packages is what Gradle needs.
"$ANDROID_CLI" --sdk="$ANDROID_HOME" sdk install \
    "platform-tools" \
    "platforms/android-$ANDROID_API" \
    "build-tools/$BUILD_TOOLS" </dev/null \
    || die "Installing the Android SDK packages failed; see the messages above."

# Stop here if anything is missing, instead of failing later in the Gradle build
for f in "platform-tools/adb" "platforms/android-$ANDROID_API/android.jar" "build-tools/$BUILD_TOOLS/aapt2"; do
    [[ -f "$ANDROID_HOME/$f" ]] || die "The SDK install finished, but $ANDROID_HOME/$f is missing."
done

# ---------------------------------------------------------------------------
# Debug signing key
# ---------------------------------------------------------------------------
# Gradle looks for it in ANDROID_USER_HOME. If that isn't on the volume, keep the master
# copy on the volume, so APKs still have the same signature after a pod restart.
if [[ "$TOOLS_DIR" != "$BASE_DIR" ]]; then
    SAVED_KEY="$BASE_DIR/.android/debug.keystore"
    if [[ ! -f "$SAVED_KEY" ]]; then
        log "Creating the debug signing key in $SAVED_KEY"
        mkdir -p "$BASE_DIR/.android"
        # The same name, passwords and lifetime Android's build tools use
        "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$SAVED_KEY" -storetype PKCS12 \
            -alias androiddebugkey -storepass android -keypass android \
            -keyalg RSA -keysize 2048 -validity 10950 \
            -dname "C=US, O=Android, CN=Android Debug" </dev/null
    fi
    cp "$SAVED_KEY" "$ANDROID_USER_HOME/debug.keystore"
fi

# ---------------------------------------------------------------------------
log "Writing environment settings to $ENV_FILE"
# ---------------------------------------------------------------------------
cat > "$ENV_FILE" <<EOF
# Android build environment, written by setup_android_sdk.sh.
# Load it in a shell with:  source $ENV_FILE
export JAVA_HOME="$JAVA_HOME"
export ANDROID_HOME="$ANDROID_HOME"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export ANDROID_USER_HOME="$ANDROID_USER_HOME"
export GRADLE_USER_HOME="$GRADLE_USER_HOME"
export PATH="\$JAVA_HOME/bin:\$ANDROID_HOME/cmdline-tools/latest/bin:\$ANDROID_HOME/platform-tools:\$PATH"
EOF

# Load it in future interactive shells too (~/.bashrc is reset when the pod restarts,
# so build_apk.sh also sources the file directly)
if ! grep -qs "$ENV_FILE" ~/.bashrc; then
    echo "[ -f \"$ENV_FILE\" ] && source \"$ENV_FILE\"" >> ~/.bashrc
fi

# ---------------------------------------------------------------------------
log "Checking the installation"
# ---------------------------------------------------------------------------
# shellcheck source=/dev/null
source "$ENV_FILE"
echo "Android CLI: $("$ANDROID_CLI" --version 2>/dev/null </dev/null | tail -1)"
echo "adb:         $(adb version 2>/dev/null | head -1)"
echo "Platforms:   $(ls "$ANDROID_HOME/platforms" 2>/dev/null | tr '\n' ' ')"
echo "Build tools: $(ls "$ANDROID_HOME/build-tools" 2>/dev/null | tr '\n' ' ')"

free_gb=$(df -BG --output=avail "$TOOLS_DIR" | tail -1 | tr -dc '0-9')
if (( free_gb < 5 )); then
    warn "Only ${free_gb} GB free in $TOOLS_DIR. The first build downloads about 2-3 GB."
fi

log "Done. Android SDK is ready in $ANDROID_HOME"
echo "To use it in this shell:  source $ENV_FILE"
