#!/usr/bin/env bash
set -euo pipefail

PKG="io.github.rafaeltj13.r4llauncher"
LEGACY_PKG="io.github.rafaeltj13.murine.debug"
VARIANT_TASK=":assembleAospWithoutQuickstepPhone"
APK_DIR="build/outputs/apk/aospWithoutQuickstep/phone"

ALLOW_FRESH=0
SKIP_BUILD=0

for arg in "$@"; do
    case "$arg" in
        --allow-fresh) ALLOW_FRESH=1 ;;
        --skip-build) SKIP_BUILD=1 ;;
        -h|--help)
            cat <<'EOF'
Usage: ./scripts/install-phone.sh [--skip-build] [--allow-fresh]

Backs up existing launcher data, builds the minified debuggable phone APK
(io.github.rafaeltj13.r4llauncher), installs it in place with `adb install -r`,
and verifies that layout databases and preferences remain intact.
EOF
            exit 0
            ;;
        *)
            echo "Unknown option: $arg" >&2
            exit 1
            ;;
    esac
done

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

find_adb() {
    if command -v adb >/dev/null 2>&1; then
        command -v adb
        return 0
    fi
    local candidates=()
    if [[ -n "${ANDROID_HOME:-}" ]]; then
        candidates+=("$ANDROID_HOME/platform-tools/adb")
    fi
    if [[ -n "${ANDROID_SDK_ROOT:-}" ]]; then
        candidates+=("$ANDROID_SDK_ROOT/platform-tools/adb")
    fi
    if [[ -f "$REPO_ROOT/local.properties" ]]; then
        local sdk_dir
        sdk_dir="$(grep -E '^sdk\.dir=' "$REPO_ROOT/local.properties" | head -n1 | cut -d= -f2- | sed 's/\\:/:/g; s/\\\\/\\/g' || true)"
        if [[ -n "$sdk_dir" ]]; then
            candidates+=("$sdk_dir/platform-tools/adb")
        fi
    fi
    candidates+=("$HOME/Android/Sdk/platform-tools/adb")
    for c in "${candidates[@]}"; do
        if [[ -x "$c" ]]; then
            echo "$c"
            return 0
        fi
    done
    return 1
}

ADB="$(find_adb || true)"
if [[ -z "$ADB" ]]; then
    echo "Error: adb not found in PATH, ANDROID_HOME, ANDROID_SDK_ROOT, local.properties, or ~/Android/Sdk/platform-tools." >&2
    exit 1
fi

SIGNING_PROPS="${R4L_SIGNING_CONFIG:-$HOME/.config/r4l-launcher/signing.properties}"
if [[ ! -f "$SIGNING_PROPS" ]]; then
    echo "Error: signing config not found at $SIGNING_PROPS." >&2
    echo "Copy ~/.config/r4l-launcher/ from your primary machine so laptop and desktop share the same signing key." >&2
    exit 1
fi
SIGNING_DIR="$(cd "$(dirname "$SIGNING_PROPS")" && pwd)"
STORE_FILE_VAL="$(grep -E '^storeFile=' "$SIGNING_PROPS" | head -n1 | cut -d= -f2- | tr -d '\r' || true)"
if [[ -z "$STORE_FILE_VAL" ]]; then
    echo "Error: storeFile is missing in $SIGNING_PROPS." >&2
    exit 1
fi
if [[ "$STORE_FILE_VAL" = /* ]]; then
    KEYSTORE_PATH="$STORE_FILE_VAL"
else
    KEYSTORE_PATH="$SIGNING_DIR/$STORE_FILE_VAL"
fi
if [[ ! -f "$KEYSTORE_PATH" ]]; then
    echo "Error: keystore file not found at $KEYSTORE_PATH." >&2
    exit 1
fi

# Select exactly one connected online device (respecting ANDROID_SERIAL if set).
if [[ -n "${ANDROID_SERIAL:-}" ]]; then
    STATE="$("$ADB" -s "$ANDROID_SERIAL" get-state 2>/dev/null || true)"
    if [[ "$STATE" != "device" ]]; then
        echo "Error: device $ANDROID_SERIAL is not online (state: ${STATE:-missing})." >&2
        exit 1
    fi
    ADB_CMD=("$ADB" -s "$ANDROID_SERIAL")
else
    mapfile -t DEVICES < <("$ADB" devices | awk 'NR>1 && $2=="device" {print $1}')
    if [[ "${#DEVICES[@]}" -eq 0 ]]; then
        echo "Error: no authorized Android device connected. Plug in your phone and enable USB debugging." >&2
        exit 1
    fi
    if [[ "${#DEVICES[@]}" -gt 1 ]]; then
        echo "Error: multiple Android devices connected: ${DEVICES[*]}. Set ANDROID_SERIAL to choose one." >&2
        exit 1
    fi
    ADB_CMD=("$ADB" -s "${DEVICES[0]}")
fi

echo "Using device: ${ADB_CMD[*]} (adb: $ADB)"

backup_pkg() {
    local target_pkg="$1"
    local label="$2"
    local out_dir="$HOME/r4l-launcher-backups/$(date +%F-%H%M%S)-$label"
    (umask 077; mkdir -p "$out_dir")
    echo "Backing up $target_pkg -> $out_dir"
    "${ADB_CMD[@]}" exec-out run-as "$target_pkg" tar -cf - -C "/data/user/0/$target_pkg" . > "$out_dir/data.tar"
    "${ADB_CMD[@]}" exec-out run-as "$target_pkg" tar -cf - -C "/data/user_de/0/$target_pkg" . > "$out_dir/data_de.tar"
    # Not grep -q: its early exit can SIGPIPE tar, which pipefail reports as a failed check.
    if ! tar -tf "$out_dir/data.tar" | grep -E '(^|\./)databases/launcher.*\.db$' >/dev/null; then
        echo "Error: backup of $target_pkg is missing launcher*.db in data.tar. Aborting install." >&2
        exit 1
    fi
    if ! tar -tf "$out_dir/data.tar" | grep -E '(^|\./)shared_prefs/.*\.xml$' >/dev/null; then
        echo "Error: backup of $target_pkg is missing shared_prefs/*.xml in data.tar. Aborting install." >&2
        exit 1
    fi
    tar -tf "$out_dir/data_de.tar" >/dev/null
    echo "Backup verified for $target_pkg."
}

IS_UPDATE=0
FIRST_MIGRATION=0

if "${ADB_CMD[@]}" shell pm path "$PKG" >/dev/null 2>&1; then
    IS_UPDATE=1
    if "${ADB_CMD[@]}" exec-out run-as "$PKG" sh -c 'ls databases/launcher*.db >/dev/null 2>&1'; then
        backup_pkg "$PKG" "r4llauncher"
    elif [[ "$ALLOW_FRESH" -eq 1 ]]; then
        echo "Warning: $PKG is installed but has no launcher DB yet (--allow-fresh specified)."
    else
        echo "Error: $PKG is installed, but backup could not find databases/launcher*.db." >&2
        echo "Open the launcher once first, or pass --allow-fresh if it has never been set up." >&2
        exit 1
    fi
elif "${ADB_CMD[@]}" shell pm path "$LEGACY_PKG" >/dev/null 2>&1; then
    FIRST_MIGRATION=1
    echo "Detected legacy install ($LEGACY_PKG). Backing it up read-only (will NOT uninstall it)."
    backup_pkg "$LEGACY_PKG" "murine-legacy"
else
    echo "No existing $PKG or $LEGACY_PKG installation found; proceeding with fresh install."
fi

if [[ "$SKIP_BUILD" -eq 0 ]]; then
    echo "Building $VARIANT_TASK..."
    ./gradlew "$VARIANT_TASK" -Pr4lSigningConfig="$SIGNING_PROPS"
fi

mapfile -t APKS < <(find "$APK_DIR" -maxdepth 1 -type f -name '*.apk' | sort)
if [[ "${#APKS[@]}" -ne 1 ]]; then
    echo "Error: expected exactly 1 APK in $APK_DIR, found ${#APKS[@]}." >&2
    exit 1
fi
APK="${APKS[0]}"
echo "APK ready: $(ls -lh "$APK")"

echo "Installing in place: $APK"
set +e
INSTALL_OUT="$("${ADB_CMD[@]}" install -r "$APK" 2>&1)"
INSTALL_RC=$?
set -e
echo "$INSTALL_OUT"
if [[ "$INSTALL_RC" -ne 0 ]]; then
    if grep -q "INSTALL_FAILED_UPDATE_INCOMPATIBLE" <<<"$INSTALL_OUT"; then
        echo "" >&2
        echo "Signature mismatch! Do NOT uninstall or clear launcher data." >&2
        echo "Copy the exact ~/.config/r4l-launcher/ directory from the machine that holds the original key." >&2
    fi
    exit "$INSTALL_RC"
fi

echo "Installed package metadata:"
"${ADB_CMD[@]}" shell dumpsys package "$PKG" | grep -E "versionCode=|versionName=" | head -n 4

if [[ "$IS_UPDATE" -eq 1 && "$ALLOW_FRESH" -eq 0 ]]; then
    "${ADB_CMD[@]}" exec-out run-as "$PKG" sh -c 'ls databases/launcher*.db >/dev/null && ls shared_prefs/*.xml >/dev/null'
    echo "Post-install verification passed: databases and shared_prefs are intact."
fi

if [[ "$FIRST_MIGRATION" -eq 1 ]]; then
    cat <<'EOF'

First-time migration from legacy io.github.rafaeltj13.murine.debug complete!
Your old app and data are untouched. To migrate your layout and settings:
  1. Open the old launcher -> Settings -> Misc -> Back up (exports a .rat file).
  2. Open r4l.launcher -> Settings -> Misc -> Restore and pick that .rat file.
  3. Set r4l.launcher as your default Home app in Android settings.
EOF
fi
