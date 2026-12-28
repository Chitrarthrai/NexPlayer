#!/bin/bash
# nx-sign-v2.sh <package-dir> <private.pem>
# Writes <package-dir>/signature-v2.bin: SHA256withRSA over "NXSIG2\n"
# then one "name length sha256" line per entry (signature files
# excluded), sorted by entry name. Must match
# NxPackage.v2SignedText and the ModuleKit's nxpack/pack.sh.
# Hosts without the v2 verifier (5.0.21 and older) refuse a package
# that carries signature-v2.bin, so the pack scripts only call this
# with NX_SIGN_V2=1.
set -euo pipefail
PKG="$1" KEY="$2"
[ -d "$PKG" ] || { echo "ERROR: package dir not found: $PKG" >&2; exit 1; }
[ -f "$KEY" ] || { echo "ERROR: signing key not found: $KEY" >&2; exit 1; }
# B-12: entry allowlist, same set the host accepts
# (NxPackage.entryCap). A stray file in the package dir —
# even a misplaced private key — must never be hashed into
# the signature or shipped. Names with spaces/newlines
# cannot match the allowlist, so the signed-text format
# stays unambiguous.
for e in manifest.json classes.dex publickey.der; do
  [ -f "$PKG/$e" ] || { echo "ERROR: package is missing $e" >&2; exit 1; }
done
# Refuse symlinks/special files outright: find -type f
# would silently skip them (host rejects them at install).
if [ -n "$(cd "$PKG" && find . ! -type f ! -type d -print -quit)" ]; then
  echo "ERROR: non-regular entry in .nx package dir" >&2; exit 1
fi
(cd "$PKG" && find . -type f | sed 's|^\./||') | while IFS= read -r e; do
  case "$e" in
    manifest.json|classes.dex|publickey.der|icon.png|banner.png|signature.bin|signature-v2.bin) ;;
    assets/*)
      bare="${e#assets/}"
      case "$bare" in
        *[!a-z0-9._-]*|[^a-z0-9]*|*/*|'')
          echo "ERROR: entry not allowed in .nx: $e" >&2; exit 1 ;;
      esac
      [ "${#bare}" -le 64 ] || { echo "ERROR: entry name too long: $e" >&2; exit 1; }
      ;;
    *) echo "ERROR: entry not allowed in .nx: $e" >&2; exit 1 ;;
  esac
done
TEXT="$(mktemp)"
trap 'rm -f "$TEXT"' EXIT
{
  printf 'NXSIG2\n'
  (cd "$PKG" && find . -type f ! -name signature.bin ! -name signature-v2.bin \
      | sed 's|^\./||' | LC_ALL=C sort) | while IFS= read -r e; do
    printf '%s %s %s\n' "$e" "$(wc -c < "$PKG/$e" | tr -d ' ')" \
      "$(sha256sum "$PKG/$e" | cut -d' ' -f1)"
  done
} > "$TEXT"
openssl dgst -sha256 -sign "$KEY" -out "$PKG/signature-v2.bin" "$TEXT"
