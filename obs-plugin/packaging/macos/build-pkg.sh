#!/bin/bash
# Build a double-click-installable .pkg for the FlowCam OBS plugin's macOS bundle.
#
# Usage: build-pkg.sh <path-to-flowcam.plugin> <version> <output.pkg>
#
# We don't have an Apple Developer ID, so this package is unsigned — Gatekeeper will still warn
# on first open (right-click -> Open, or allow it in System Settings -> Privacy & Security), the
# same one-time friction as the plain zip. What this buys over the zip is that there's no manual
# folder-hunting or `xattr -cr`: the installer finds ~/Library/Application Support/obs-studio and
# strips quarantine itself (see scripts/postinstall).
set -euo pipefail

PLUGIN_BUNDLE="$1"
VERSION="$2"
OUT_PKG="$3"
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

if [ ! -d "$PLUGIN_BUNDLE" ]; then
  echo "error: $PLUGIN_BUNDLE is not a directory" >&2
  exit 1
fi

STAGING=$(mktemp -d)
trap 'rm -rf "$STAGING"' EXIT

# pkgbuild payloads install relative to "/" — stage the bundle under a neutral, root-writable
# path that postinstall then relocates into the console user's actual home directory.
mkdir -p "$STAGING/Library/Application Support/flowcam-staging"
cp -R "$PLUGIN_BUNDLE" "$STAGING/Library/Application Support/flowcam-staging/flowcam.plugin"

pkgbuild \
  --root "$STAGING" \
  --identifier com.flowcam.obsplugin \
  --version "$VERSION" \
  --install-location / \
  --scripts "$HERE/scripts" \
  "$OUT_PKG"

echo "built: $OUT_PKG"
