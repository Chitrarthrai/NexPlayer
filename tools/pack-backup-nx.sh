#!/bin/bash
# Pack the Backup module (save and restore app data),
# signed with the OFFICIAL module key (../module-keys, never copied into
# any repo). Output: ../nx-test-kit/14-backup/backup-1.0.0.nx
# d8 34 crashes on newer javac output: on Windows run with
#   JAVAC="/c/Program Files/Java/jdk-17/bin/javac" TMPDIR=C:/... bash tools/pack-backup-nx.sh
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT="$(pwd)"
MOD="$ROOT/modules-src/backup"
KIT="$ROOT/../NexplayerModuleDevelopmentKit"
OUT="$ROOT/../nx-test-kit/14-backup"
KEY="$ROOT/../module-keys/vault-signing-private.pem"
PY="${PYTHON:-python}"
[ -n "${ANDROID_HOME:-}" ] || { echo "ERROR: set ANDROID_HOME (Android SDK folder)" >&2; exit 1; }
ANDROID_JAR="$ANDROID_HOME/platforms/android-34/android.jar"
BT="$ANDROID_HOME/build-tools/34.0.0"
if [ -x "$BT/d8" ]; then D8=("$BT/d8"); else D8=(cmd //c "$(cygpath -w "$BT/d8.bat")"); fi
HOST_SRC="app/src/main/java/neel/nex/player/modules/host"

if [ ! -f "$KEY" ]; then
  echo "ERROR: official module signing key not found: $KEY" >&2
  echo "Backup is an official module and must be signed with it." >&2
  exit 1
fi

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$WORK/classes" "$WORK/dex" "$OUT"

# Compile against the host contract only; the contract is never dexed.
"${JAVAC:-javac}" -encoding UTF-8 -cp "$ANDROID_JAR" -d "$WORK/classes" \
  "$HOST_SRC"/ModuleHost.java "$HOST_SRC"/NexModule*.java \
  "$MOD"/java/neel/nex/player/modules/backup/*.java
mapfile -t CLASSES < <(find "$WORK/classes/neel/nex/player/modules/backup" -name '*.class')
W() { cygpath -w "$1" 2>/dev/null || echo "$1"; }
D8_ARGS=(--classpath "$(W "$WORK/classes")" --lib "$(W "$ANDROID_JAR")" --min-api 23 --output "$(W "$WORK/dex")")
for c in "${CLASSES[@]}"; do D8_ARGS+=("$(W "$c")"); done
"${D8[@]}" "${D8_ARGS[@]}"

P="$WORK/pkg"
mkdir -p "$P"
cp "$WORK/dex/classes.dex" "$P/classes.dex"
"$PY" -I "$MOD/make_art.py" "$P" >/dev/null
cat > "$P/manifest.json" << 'JSON'
{
  "id": "neel.nex.backup",
  "name": "Backup",
  "version": "1.0.0",
  "versionCode": 1,
  "contract": 1,
  "minHost": 111,
  "signing": 2,
  "entry": "neel.nex.player.modules.backup.BackupModule",
  "author": "NexPlayer",
  "description": "Save your settings, favorites, history and servers to one file, with a password if you like, and restore them on this phone or a new one. Vault files are never included.",
  "permissions": ["app-backup"]
}
JSON

NX="$OUT/backup-1.0.0.nx"
rm -f "$NX"
"$PY" -I "$KIT/nxpack" sign "$P" --key "$KEY" --out "$NX" --v2
"$PY" -I "$KIT/nxpack" validate "$NX"
ls -l "$NX"
sha256sum "$NX"
