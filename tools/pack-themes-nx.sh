#!/bin/bash
# Pack Themes (Akatsuki) as akatsuki-theme-<version>.nx — compile
# against contract only, dex, manifest + signed assets, zip as .nx.
# Signature covers manifest+dex+icon+banner+assets in sorted
# bare-name order (cloud.png, shuriken.png, wallpaper.jpg).
# Output: ../akatsuki-theme-1.0.3.nx  Signing key: ../module-keys/
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT="$(pwd)"
# B-12: no sourcing a home env.sh — arbitrary
# code from a fixed home path must not run at signing time
# on the machine holding the official key. ANDROID_HOME
# comes from the caller's environment, checked here.
[ -n "${ANDROID_HOME:-}" ] || { echo "ERROR: set ANDROID_HOME (Android SDK folder)" >&2; exit 1; }
ANDROID_JAR="$ANDROID_HOME/platforms/android-34/android.jar"
D8="$ANDROID_HOME/build-tools/34.0.0/d8"
KEY_DIR="$ROOT/../module-keys"
for k in "$KEY_DIR/vault-signing-private.pem" "$KEY_DIR/vault-signing-public.der"; do
  [ -f "$k" ] || { echo "ERROR: official module signing key not found: $k" >&2; exit 1; }
done
# B-12: the public key packed into the .nx must be the pair
# of the private key signing it, or the package is invalid
# (or worse, signed by an unexpected key) silently.
if ! openssl pkey -in "$KEY_DIR/vault-signing-private.pem" -pubout -outform DER 2>/dev/null \
    | cmp -s - "$KEY_DIR/vault-signing-public.der"; then
  echo "ERROR: vault-signing-public.der does not match vault-signing-private.pem" >&2
  exit 1
fi
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$WORK/classes" "$WORK/dex" "$WORK/pkg/assets"
javac -encoding UTF-8 -cp "$ANDROID_JAR" -d "$WORK/classes" \
  app/src/main/java/neel/nex/player/modules/host/ModuleHost.java \
  app/src/main/java/neel/nex/player/modules/host/NexModule.java \
  modules-src/themes/java/neel/nex/player/modules/themes/*.java
find "$WORK/classes/neel/nex/player/modules/themes" -name '*.class' > "$WORK/list.txt"
"$D8" --classpath "$WORK/classes" --lib "$ANDROID_JAR" --min-api 23 --output "$WORK/dex" @"$WORK/list.txt"
cat > "$WORK/pkg/manifest.json" << 'JSON'
{
  "id": "neel.nex.themes",
  "name": "Themes",
  "version": "1.0.3",
  "versionCode": 4,
  "contract": 1,
  "minHost": 77,
  "signing": 2,
  "entry": "neel.nex.player.modules.themes.ThemesModule",
  "author": "NexPlayer",
  "description": "Module themes for the whole player. Akatsuki: red-moon wallpaper, frosted maroon glass with blur intensity slider and solid mode, cloud and shuriken icons on every screen.",
  "accent": "#C1272D",
  "permissions": ["theme", "private-storage"]
}
JSON
cp "$WORK/dex/classes.dex" "$WORK/pkg/classes.dex"
cp modules-src/themes/assets/icon.png "$WORK/pkg/icon.png"
cp modules-src/themes/assets/banner.png "$WORK/pkg/banner.png"
cp modules-src/themes/assets/cloud.png "$WORK/pkg/assets/cloud.png"
cp modules-src/themes/assets/shuriken.png "$WORK/pkg/assets/shuriken.png"
cp modules-src/themes/assets/wallpaper.jpg "$WORK/pkg/assets/wallpaper.jpg"
cp "$KEY_DIR/vault-signing-public.der" "$WORK/pkg/publickey.der"
cat "$WORK/pkg/manifest.json" "$WORK/pkg/classes.dex" "$WORK/pkg/icon.png" "$WORK/pkg/banner.png" \
    "$WORK/pkg/assets/cloud.png" "$WORK/pkg/assets/shuriken.png" "$WORK/pkg/assets/wallpaper.jpg" \
  | openssl dgst -sha256 -sign "$KEY_DIR/vault-signing-private.pem" \
  > "$WORK/pkg/signature.bin"
# Signature v2 (names + lengths signed), default on like every
# other official module (B-05). NX_SIGN_V2=0 only for testing an
# old host; the manifest declares "signing": 2, so a v1-only
# package is refused by current hosts.
V2_ENTRY=""
if [ "${NX_SIGN_V2:-1}" = 1 ]; then
  bash "$ROOT/tools/nx-sign-v2.sh" "$WORK/pkg" "$KEY_DIR/vault-signing-private.pem"
  V2_ENTRY=signature-v2.bin
fi
rm -f "$ROOT/../akatsuki-theme-1.0.3.nx"
(cd "$WORK/pkg" && zip -q -X "$ROOT/../akatsuki-theme-1.0.3.nx" manifest.json classes.dex icon.png banner.png assets/cloud.png assets/shuriken.png assets/wallpaper.jpg publickey.der signature.bin $V2_ENTRY)
ls -l "$ROOT/../akatsuki-theme-1.0.3.nx"
sha256sum "$ROOT/../akatsuki-theme-1.0.3.nx"
unzip -l "$ROOT/../akatsuki-theme-1.0.3.nx"
