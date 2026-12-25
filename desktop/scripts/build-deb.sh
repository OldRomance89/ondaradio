#!/usr/bin/env bash
# Crea il pacchetto .deb dall'eseguibile già compilato (tauri build --no-bundle).
# Uso: scripts/build-deb.sh <x.y.z> [cartella di uscita]
set -euo pipefail

VERSION="${1:-}"
if [[ ! "$VERSION" =~ ^[0-9]{1,3}\.[0-9]{1,2}\.[0-9]{1,2}$ ]]; then
  echo "Versione non valida: '$VERSION'" >&2
  exit 1
fi
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="${2:-$ROOT/dist}"
BIN="$ROOT/src-tauri/target/release/onda-radio"
ICONS="$ROOT/src-tauri/icons"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
PKG="$WORK/pkg"

install -Dm755 "$BIN" "$PKG/usr/bin/onda-radio"
install -Dm644 "$ROOT/linux/onda-radio.desktop" "$PKG/usr/share/applications/onda-radio.desktop"
install -Dm644 "$ICONS/32x32.png" "$PKG/usr/share/icons/hicolor/32x32/apps/onda-radio.png"
install -Dm644 "$ICONS/128x128.png" "$PKG/usr/share/icons/hicolor/128x128/apps/onda-radio.png"
install -Dm644 "$ICONS/icon.png" "$PKG/usr/share/icons/hicolor/512x512/apps/onda-radio.png"

# Librerie richieste, ricavate dall'eseguibile
mkdir -p "$WORK/debian" "$PKG/DEBIAN" "$OUT"
printf 'Source: onda-radio\n\nPackage: onda-radio\nArchitecture: amd64\n' > "$WORK/debian/control"
LIBS="$(cd "$WORK" && dpkg-shlibdeps -O "$PKG/usr/bin/onda-radio" | sed -n 's/^shlibs:Depends=//p')"
[ -n "$LIBS" ] || { echo "Dipendenze non trovate" >&2; exit 1; }

cat > "$PKG/DEBIAN/control" <<CONTROL
Package: onda-radio
Version: $VERSION
Architecture: amd64
Maintainer: OldRomance89 <noreply@github.com>
Section: sound
Priority: optional
Installed-Size: $(du -sk "$PKG/usr" | cut -f1)
Depends: $LIBS, gstreamer1.0-plugins-base, gstreamer1.0-plugins-good, gstreamer1.0-plugins-bad, gstreamer1.0-libav
Homepage: https://github.com/OldRomance89/ondaradio
Description: Web radio semplice e senza tracker
 Preferiti, paesi, generi, ricerca e volume uniforme.
CONTROL

dpkg-deb --root-owner-group -b "$PKG" "$OUT/OndaRadio-$VERSION-linux-amd64.deb"
