#!/usr/bin/env bash
#
# build_apk.sh
#
# Run this on your Mac. It:
#   1. connects to your RunPod pod over SSH
#   2. sets up the Android SDK on the pod if it isn't there yet
#      (runs setup_android_sdk.sh, which must sit next to this script)
#   3. uploads the project (only changed files after the first time)
#   4. builds the APK on the pod
#   5. downloads the APK into ./dist
#   6. optionally installs it on a phone connected to your Mac (--install)
#
# The pod needs "full SSH" over a public IP. RunPod's basic SSH
# (ssh.runpod.io) can't transfer files. In the pod's Connect menu, use the
# "SSH over exposed TCP" / "Direct TCP Ports" address, e.g.
#   TCP port -> 203.0.113.10:12345 -> :22
# which means --host 203.0.113.10 --port 12345.
#
# Usage:
#   ./build_apk.sh --host 203.0.113.10 --port 12345
#   ./build_apk.sh --host 203.0.113.10 --port 12345 --key ~/.ssh/id_ed25519 --install
#
# Options:
#   -H, --host IP          pod's public IP                  (or RUNPOD_HOST)
#   -p, --port PORT        pod's external SSH port          (or RUNPOD_PORT)
#   -i, --key FILE         SSH private key (default: your usual SSH keys)
#   -d, --project DIR      project folder (default: ./weather-widget next to this script)
#   -t, --task TASK        Gradle task (default: assembleDebug). Only assembleDebug and
#                          assembleRelease download an APK
#   -o, --out DIR          where to save the APK (default: ./dist)
#       --remote-dir DIR   project folder on the pod (default: /workspace/weather-widget)
#       --install          install on a connected phone with adb after downloading
#       --clean            run "gradlew clean" before building
#       --embed-keys       build your API keys into the APK (see below)
#       --wipe             delete the build outputs from the pod afterwards (the next build
#                          is slower)
#       --setup            run the SDK setup on the pod even if it looks installed
#   -h, --help             show this help
#
# API keys: normally entered in the app after installing it, so the APK has none and is
# safe to share. With --embed-keys, OWM_API_KEY (OpenWeather) and CARTO_API_KEY (radar base
# map) are built in instead. Each is taken from the environment variable of that name, or
# from NAME=... in ~/.gradle/gradle.properties on your Mac, or asked for. DON'T SHARE an APK
# built this way: anyone who has it can extract the keys. They also stay on the pod in
# REMOTE_DIR/app/build until you use --wipe or delete the volume.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

HOST="${RUNPOD_HOST:-}"
PORT="${RUNPOD_PORT:-}"
KEY=""
PROJECT="$SCRIPT_DIR/weather-widget"
TASK="assembleDebug"
OUT_DIR="$PWD/dist"
REMOTE_DIR="/workspace/weather-widget"
INSTALL=false
CLEAN=false
FORCE_SETUP=false
WIPE=false
EMBED_KEYS=false
SETUP_SCRIPT="$SCRIPT_DIR/setup_android_sdk.sh"

log()  { printf '\n\033[1;34m==> %s\033[0m\n' "$*"; }
ok()   { printf '\033[1;32m%s\033[0m\n' "$*"; }
warn() { printf '\033[1;33mWarning: %s\033[0m\n' "$*" >&2; }
die()  { printf '\033[1;31mError: %s\033[0m\n' "$*" >&2; exit 1; }

usage() { sed -n '2,/^set -euo/p' "${BASH_SOURCE[0]}" | sed '$d' | sed 's/^# \{0,1\}//'; exit 0; }

# ---------------------------------------------------------------------------
# Options
# ---------------------------------------------------------------------------
while [[ $# -gt 0 ]]; do
    case "$1" in
        -H|--host)     HOST="$2"; shift 2 ;;
        -p|--port)     PORT="$2"; shift 2 ;;
        -i|--key)      KEY="$2"; shift 2 ;;
        -d|--project)  PROJECT="$2"; shift 2 ;;
        -t|--task)     TASK="$2"; shift 2 ;;
        -o|--out)      OUT_DIR="$2"; shift 2 ;;
        --remote-dir)  REMOTE_DIR="$2"; shift 2 ;;
        --install)     INSTALL=true; shift ;;
        --clean)       CLEAN=true; shift ;;
        --embed-keys)  EMBED_KEYS=true; shift ;;
        --wipe)        WIPE=true; shift ;;
        --setup)       FORCE_SETUP=true; shift ;;
        -h|--help)     usage ;;
        *)             die "Unknown option: $1 (see --help)" ;;
    esac
done

# The build type whose APK the task produces; empty if it doesn't make one
case "${TASK##*:}" in
    assembleDebug)   VARIANT=debug ;;
    assembleRelease) VARIANT=release ;;
    *)               VARIANT="" ;;
esac
[[ "$INSTALL" == false || -n "$VARIANT" ]] || die "--install needs --task assembleDebug or assembleRelease."

[[ -n "$HOST" ]] || die "Give the pod's public IP with --host (see --help)."
[[ -n "$PORT" ]] || die "Give the pod's external SSH port with --port (see --help)."
if [[ "$HOST" == *runpod.io* ]]; then
    die "ssh.runpod.io is RunPod's basic SSH, which can't transfer files.
       Use the public IP and port under 'Direct TCP Ports' in the pod's Connect menu.
       If there's none, the pod needs a public IP with TCP port 22 exposed."
fi

PROJECT="$(cd "$PROJECT" 2>/dev/null && pwd)" || die "Project folder not found."
[[ -f "$PROJECT/gradlew" && -f "$PROJECT/settings.gradle.kts" ]] \
    || die "$PROJECT doesn't look like the project (no gradlew or settings.gradle.kts)."
[[ -f "$SETUP_SCRIPT" ]] || die "setup_android_sdk.sh must be in the same folder as this script."

# ---------------------------------------------------------------------------
# API keys
# ---------------------------------------------------------------------------
# find_key NAME LABEL: sets KEY_VALUE from the environment variable NAME, then
# ~/.gradle/gradle.properties, then by asking (if run in a terminal)
find_key() {
    local name="$1" label="$2" props="$HOME/.gradle/gradle.properties"
    KEY_VALUE="${!name:-}"
    if [[ -z "$KEY_VALUE" && -f "$props" ]]; then
        KEY_VALUE="$(grep -E "^[[:space:]]*${name}[[:space:]]*=" "$props" \
            | tail -1 | cut -d= -f2- | tr -d '[:space:]')" || true
    fi
    if [[ -z "$KEY_VALUE" && -t 0 ]]; then
        read -r -s -p "$label API key (Enter to build without one): " KEY_VALUE; echo
    fi
}
KEY_EXPORTS=""
if [[ "$EMBED_KEYS" == true ]]; then
    find_key OWM_API_KEY OpenWeather;  OWM_KEY="$KEY_VALUE"
    find_key CARTO_API_KEY CARTO;      CARTO_KEY="$KEY_VALUE"
    [[ -n "$OWM_KEY$CARTO_KEY" ]] || die "--embed-keys was given, but no API keys were found."
    KEY_EXPORTS="export ORG_GRADLE_PROJECT_embedKeys=true
export ORG_GRADLE_PROJECT_OWM_API_KEY=$(printf '%q' "$OWM_KEY")
export ORG_GRADLE_PROJECT_CARTO_API_KEY=$(printf '%q' "$CARTO_KEY")"
    warn "Your API keys will be inside this APK. Don't share or publish it."
fi

# ---------------------------------------------------------------------------
# SSH settings
# ---------------------------------------------------------------------------
# - One shared connection for all the steps (ControlMaster), so it only connects once.
# - RunPod reuses IPs and ports for new pods, which have new host keys. Keeping
#   them in a separate known_hosts file stops that from touching your main one.
KNOWN_HOSTS="$HOME/.ssh/known_hosts_runpod"
mkdir -p "$HOME/.ssh"; chmod 700 "$HOME/.ssh"
CONTROL_PATH="$HOME/.ssh/cm-runpod-%r@%h-%p"

SSH_OPTS=(
    -p "$PORT"
    -o "UserKnownHostsFile=$KNOWN_HOSTS"
    -o StrictHostKeyChecking=accept-new
    -o ServerAliveInterval=30
    -o ConnectTimeout=15
    -o ControlMaster=auto
    -o "ControlPath=$CONTROL_PATH"
    -o ControlPersist=10m
)
[[ -n "$KEY" ]] && SSH_OPTS+=(-i "$KEY" -o IdentitiesOnly=yes)
TARGET="root@$HOST"

ssh_run() { ssh "${SSH_OPTS[@]}" "$TARGET" "$@"; }

# scp takes the port as -P, not -p
SCP_OPTS=("${SSH_OPTS[@]}")
SCP_OPTS[0]="-P"

# rsync splits its -e option at spaces, so give it a small script with the SSH options
# properly quoted (a --key path can contain spaces).
RSYNC_SSH="$(mktemp /tmp/build_apk_ssh.XXXXXX)"
{ echo '#!/usr/bin/env bash'; printf 'exec ssh'; printf ' %q' "${SSH_OPTS[@]}"; echo ' "$@"'; } > "$RSYNC_SSH"
chmod 700 "$RSYNC_SSH"

BUILD_STARTED=false
cleanup() {
    rm -f "$RSYNC_SSH"
    # Runs after a failed build too, since that can also leave the key behind
    if [[ "$WIPE" == true && "$BUILD_STARTED" == true ]]; then
        if ssh_run ". '$ENV_FILE'; rm -rf '$REMOTE_DIR/app/build' \"\$GRADLE_USER_HOME\"/caches/build-cache-*"; then
            ok "Build outputs deleted from the pod."
        else
            warn "Couldn't delete the build outputs in $REMOTE_DIR/app/build on the pod. They may contain API keys."
        fi
    fi
}
trap cleanup EXIT

START=$(date +%s)

# ---------------------------------------------------------------------------
log "Connecting to $TARGET:$PORT"
# ---------------------------------------------------------------------------
if ! ssh_run 'echo connected' >/dev/null 2>/tmp/build_apk_ssh_err; then
    cat /tmp/build_apk_ssh_err >&2
    if grep -q "REMOTE HOST IDENTIFICATION HAS CHANGED" /tmp/build_apk_ssh_err; then
        die "This IP/port belonged to an earlier pod. Forget its old key with:
       ssh-keygen -R '[$HOST]:$PORT' -f $KNOWN_HOSTS
       then run this script again."
    fi
    die "Couldn't connect. Check the IP and port in the pod's Connect menu, that the
       pod is running, and that your public key is in RunPod's account settings."
fi
ok "Connected."

# ---------------------------------------------------------------------------
log "Checking the Android SDK on the pod"
# ---------------------------------------------------------------------------
# After a pod restart, /workspace (SDK, caches) is kept but the JDK, which lives on
# the container disk, is gone; the setup script reinstalls it in about a minute.
NEEDS_SETUP=$(ssh_run 'bash -s' <<'EOF'
if [ -f /workspace/android-env.sh ] || [ -f /opt/android-env.sh ]; then
    . /workspace/android-env.sh 2>/dev/null || . /opt/android-env.sh
    if command -v java >/dev/null && [ -x "$ANDROID_HOME/cmdline-tools/latest/bin/android" ] \
       && [ -f "$ANDROID_HOME/platform-tools/adb" ] \
       && ls "$ANDROID_HOME"/platforms/*/android.jar "$ANDROID_HOME"/build-tools/*/aapt2 >/dev/null 2>&1 \
       && command -v rsync >/dev/null; then
        echo no; exit 0
    fi
fi
echo yes
EOF
)

if [[ "$NEEDS_SETUP" == "yes" || "$FORCE_SETUP" == true ]]; then
    echo "Setting up the SDK (first time takes a few minutes)..."
    scp -q "${SCP_OPTS[@]}" "$SETUP_SCRIPT" "$TARGET:/tmp/setup_android_sdk.sh"
    ssh_run 'bash /tmp/setup_android_sdk.sh'
else
    ok "Already set up."
fi

# Where the setup put its environment file (/workspace normally, /opt if no /workspace)
ENV_FILE=$(ssh_run 'if [ -f /workspace/android-env.sh ]; then echo /workspace/android-env.sh; else echo /opt/android-env.sh; fi')

# ---------------------------------------------------------------------------
log "Uploading $PROJECT -> $REMOTE_DIR"
# ---------------------------------------------------------------------------
ssh_run "mkdir -p '$REMOTE_DIR'"
EXCLUDES=(--exclude build/ --exclude .gradle/ --exclude .kotlin/ --exclude .idea/
          --exclude '*.iml' --exclude local.properties --exclude dist/ --exclude .DS_Store)

if command -v rsync >/dev/null; then
    # Only changed files are sent. Build outputs on the pod are kept (excluded),
    # so later builds are incremental.
    rsync -az --delete "${EXCLUDES[@]}" \
        -e "$RSYNC_SSH" \
        "$PROJECT/" "$TARGET:$REMOTE_DIR/"
else
    warn "rsync not found on this Mac; sending the whole project with tar."
    TAR_EXCLUDES=()
    for pat in build .gradle .kotlin .idea '*.iml' local.properties dist .DS_Store; do
        TAR_EXCLUDES+=(--exclude "$pat")
    done
    tar -C "$PROJECT" "${TAR_EXCLUDES[@]}" -czf - . | ssh_run "tar -C '$REMOTE_DIR' -xzf -"
fi
ok "Uploaded."

# ---------------------------------------------------------------------------
log "Building on the pod: ./gradlew $TASK"
# ---------------------------------------------------------------------------
# Any keys go in through the SSH session's input, not the command line, so they
# don't appear in the pod's process list or shell history. --no-build-cache keeps
# copies of them out of Gradle's shared cache. </dev/null stops Gradle from reading the
# rest of this script as its own input. "sh ./gradlew" works even if the volume doesn't
# allow running programs directly.
CLEAN_CMD=""
[[ "$CLEAN" == true ]] && CLEAN_CMD="sh ./gradlew clean --no-build-cache --console=plain -q </dev/null"

BUILD_STARTED=true
ssh_run 'bash -s' <<EOF
set -eo pipefail
source '$ENV_FILE'
cd '$REMOTE_DIR'
$KEY_EXPORTS
$CLEAN_CMD
sh ./gradlew $TASK --no-build-cache --console=plain 2>&1 </dev/null | grep -vE '^Picked up '
EOF
ok "Build finished."

if [[ -z "$VARIANT" ]]; then
    echo "The task '$TASK' doesn't build an APK this script can download, so there's nothing to save."
    echo "Remember to stop the pod when you're finished, so you're not billed for idle time."
    exit 0
fi

# ---------------------------------------------------------------------------
log "Downloading the APK"
# ---------------------------------------------------------------------------
REMOTE_APK=$(ssh_run "ls -t '$REMOTE_DIR'/app/build/outputs/apk/$VARIANT/*.apk 2>/dev/null | head -1")
[[ -n "$REMOTE_APK" ]] || die "The build didn't produce an APK."

mkdir -p "$OUT_DIR"
STAMP=$(date +%Y%m%d-%H%M)
# Mark APKs that contain keys, so they aren't published by mistake
NAME="weather-widget-$VARIANT"
[[ "$EMBED_KEYS" == true ]] && NAME="$NAME-PRIVATE-KEYS"
LOCAL_APK="$OUT_DIR/$NAME-$STAMP.apk"
scp -q "${SCP_OPTS[@]}" "$TARGET:$REMOTE_APK" "$LOCAL_APK"
cp "$LOCAL_APK" "$OUT_DIR/$NAME.apk"   # always the newest
ok "Saved $LOCAL_APK ($(du -h "$LOCAL_APK" | cut -f1))"

# ---------------------------------------------------------------------------
if [[ "$INSTALL" == true ]]; then
    log "Installing on your phone"
    command -v adb >/dev/null || die "adb not found. Install it with: brew install android-platform-tools"
    DEVICES=$(adb devices | awk 'NR>1 && $2=="device"' | wc -l | tr -d ' ')
    [[ "$DEVICES" -ge 1 ]] || die "No phone found. Connect it by USB with USB debugging turned on, then run: adb devices"
    adb install -r "$LOCAL_APK"
    ok "Installed. Long-press your home screen > Widgets > Weather Widget to add it."
fi

ELAPSED=$(( $(date +%s) - START ))
log "Done in $((ELAPSED / 60))m $((ELAPSED % 60))s"
echo "APK: $OUT_DIR/$NAME.apk"
echo "Remember to stop the pod when you're finished, so you're not billed for idle time."
