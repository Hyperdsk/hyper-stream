#!/usr/bin/env bash
# deb-depends.sh app.deb...   adds what the video player's library (libmpv) needs to a .deb's
# dependencies. jpackage only looks at the app's own programs, not at the files Compose puts beside
# them, so without this the app could install and then not play. Needs dpkg-deb and fakeroot or root.
set -euo pipefail

# libmpv.so.2's own needs, by package. Names differ since Ubuntu 24.04 and Debian 13 ("t64")
needs="libpulse0, libva2, libva-drm2, libssl3t64 | libssl3"

for deb in "$@"; do
  dir=$(mktemp -d)
  dpkg-deb -R "$deb" "$dir/app"
  # The build system's names alone would keep the app off Ubuntu 22.04 and Debian 12
  sed -i -E "/^Depends:/ { s/ *$//; s/\b(libasound2|libpng16-16)t64\b/\1t64 | \1/g; s/$/, $needs/ }" "$dir/app/DEBIAN/control"
  dpkg-deb --root-owner-group -b "$dir/app" "$dir/new.deb" >/dev/null
  mv "$dir/new.deb" "$deb"
  rm -rf "$dir"
  dpkg-deb -f "$deb" Depends
done
