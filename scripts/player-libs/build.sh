#!/usr/bin/env bash
# Builds libmpv, the desktop video player, as one file with everything inside it but system libraries.
#
#   scripts/player-libs/build.sh <work folder> <output folder>
#
# For the system it runs on: macOS (arm64 or x86_64), Linux or, in an MSYS2 shell, Windows. Needs a
# C/C++ compiler, git and python3; meson, ninja, cmake and pkgconf go into the work folder (on Windows
# they come from MSYS2). x86_64 also needs nasm, and Linux the ALSA, PulseAudio, fontconfig, OpenSSL
# and VA-API headers. .github/workflows/player-libs.yml installs those and runs this for every system.
#
# LGPL only: nothing GPL is switched on in mpv or FFmpeg.
set -euo pipefail

work=$(mkdir -p "$1" && cd "$1" && pwd)
out=$(mkdir -p "$2" && cd "$2" && pwd)
os=$(uname -s)
case "$os" in MINGW*) os=Windows ;; esac
jobs=$(getconf _NPROCESSORS_ONLN)
prefix="$work/prefix"
mkdir -p "$work/src" "$work/logs" "$prefix/lib/pkgconfig"

# name, repository, tag, commit. The commit is checked: a tag can be moved
sources="
mpv       https://github.com/mpv-player/mpv        v0.42.0     b0841e8c4d15
ffmpeg    https://github.com/FFmpeg/FFmpeg         n9.1        74e4393595cf
placebo   https://github.com/haasn/libplacebo      v7.387.0    275f7dea2792
ass       https://github.com/libass/libass         0.17.5      4a05d8127f52
fribidi   https://github.com/fribidi/fribidi       v1.0.18     15393e4937aa
harfbuzz  https://github.com/harfbuzz/harfbuzz     15.2.0      ed51d202cfd0
freetype  https://github.com/freetype/freetype     VER-2-15-0  37515cf56ba3
dav1d     https://github.com/videolan/dav1d        1.6.0       fea5342874fe
xml2      https://github.com/GNOME/libxml2         v2.15.4     96498992efa4
"

fetch() {
  local dir="$work/src/$1"
  if [ ! -d "$dir" ]; then
    local sub=(); [ "$1" = placebo ] && sub=(--recurse-submodules --shallow-submodules)
    git -c advice.detachedHead=false clone -q --depth 1 -b "$3" ${sub[@]+"${sub[@]}"} "$2" "$dir"
  fi
  local got; got=$(git -C "$dir" rev-parse HEAD)
  case "$got" in "$4"*) ;; *) echo "$1 $3 is $got, expected $4" >&2; exit 1 ;; esac
}
pids=()
while read -r name url tag commit; do
  [ -n "$name" ] || continue
  fetch "$name" "$url" "$tag" "$commit" & pids+=($!)
done <<< "$sources"
for p in "${pids[@]}"; do wait "$p"; done

# Our own fixes (see each file's first lines), once
here=$(cd "$(dirname "$0")" && pwd)
for patch in "$here"/*.patch; do
  dir="$work/src/$(basename "$patch" | sed 's/-.*//')"
  git -C "$dir" apply --reverse --check "$patch" 2>/dev/null || git -C "$dir" apply "$patch"
done

# Our libraries are all static, so whoever links to one also needs what it links to: --static
if [ "$os" = Windows ]; then
  export PKG_CONFIG="pkgconf --static"
else
  if [ ! -x "$work/tools/bin/meson" ]; then
    python3 -m venv "$work/tools"
    "$work/tools/bin/pip" -q install "meson>=1.3" ninja cmake pkgconf jinja2
  fi
  export PATH="$work/tools/bin:$PATH"
  printf '#!/bin/sh\nexec "%s" --static "$@"\n' "$work/tools/bin/pkgconf" > "$work/tools/bin/pkg-config-static"
  chmod +x "$work/tools/bin/pkg-config-static"
  export PKG_CONFIG="$work/tools/bin/pkg-config-static"
fi
export PKG_CONFIG_PATH="$prefix/lib/pkgconfig"
export CFLAGS="-O2 -fPIC" CXXFLAGS="-O2 -fPIC" LDFLAGS=""
if [ "$os" = Darwin ]; then
  # What the app's own Java needs
  export MACOSX_DEPLOYMENT_TARGET=11.0
  # Only our own libraries: never something Homebrew happens to have
  export PKG_CONFIG_LIBDIR="$prefix/lib/pkgconfig"
elif [ "$os" = Linux ]; then
  # Ours first, then the system's
  export PKG_CONFIG_LIBDIR="$prefix/lib/pkgconfig:/usr/lib/$(gcc -dumpmachine)/pkgconfig:/usr/share/pkgconfig"
elif [ "$os" = Windows ]; then
  # The compiler's own libraries go inside too: a PC doesn't have them
  export LDFLAGS="-static"
fi

step() { # name, command...: runs it once, its output in logs/
  local name=$1; shift
  [ -e "$work/logs/$name.done" ] && return
  echo "building $name"
  # In the background, so that the first command to fail ends it ("if ! command" would carry on)
  "$@" > "$work/logs/$name.log" 2>&1 &
  if ! wait $!; then tail -40 "$work/logs/$name.log" >&2; echo "$name failed" >&2; exit 1; fi
  touch "$work/logs/$name.done"
}
meson_lib() { # source, options...
  local src="$work/src/$1"; shift
  rm -rf "$src/_build"
  meson setup "$src/_build" "$src" --prefix "$prefix" --libdir lib --buildtype release --default-library static \
    --wrap-mode nodownload "$@"
  ninja -C "$src/_build" install
}

freetype() { meson_lib freetype -Dharfbuzz=disabled -Dbrotli=disabled -Dbzip2=disabled -Dpng=disabled -Dzlib=internal; }
fribidi() { meson_lib fribidi -Ddocs=false -Dbin=false -Dtests=false; }
harfbuzz() { meson_lib harfbuzz -Dauto_features=disabled -Dfreetype=enabled; }
ass() {
  # Where the fonts are found
  local fonts
  case "$os" in Darwin) fonts=coretext ;; Windows) fonts=directwrite ;; *) fonts=fontconfig ;; esac
  meson_lib ass -Dauto_features=disabled -Dasm=enabled -D$fonts=enabled
}
dav1d() { meson_lib dav1d -Denable_tools=false -Denable_tests=false; }
xml2() { meson_lib xml2 -Dauto_features=disabled -Dpython=disabled; }
# Colours only: the app draws the picture itself, no graphics card interfaces
placebo() {
  meson_lib placebo -Dauto_features=disabled -Dvulkan=disabled -Dopengl=disabled -Dd3d11=disabled \
    -Dglslang=disabled -Dshaderc=disabled -Dlcms=disabled -Dlibdovi=disabled -Dunwind=disabled -Ddemos=false -Dtests=false
  # Partly C++, which it doesn't tell the C compiler that links mpv. Static: no version of it to depend on
  local cpp
  case "$os" in Darwin) cpp=-lc++ ;; *) cpp=-l:libstdc++.a ;; esac
  sed -i.bak "s|^Libs:.*|& $cpp|" "$prefix/lib/pkgconfig/libplacebo.pc"
}
ffmpeg() {
  # The system's own https and hardware decoding
  local parts=()
  case "$os" in
    Darwin) parts=(--enable-securetransport --enable-videotoolbox --enable-audiotoolbox) ;;
    Windows) parts=(--enable-schannel --enable-d3d11va --enable-dxva2) ;;
    *) parts=(--enable-version3 --enable-openssl --enable-vaapi) ;;
  esac
  cd "$work/src/ffmpeg"
  # libxml2 doesn't say so itself: without this its functions are looked for in a DLL
  if [ "$os" = Windows ]; then CFLAGS="$CFLAGS -DLIBXML_STATIC"; fi
  # Playing only: no encoders, no writing files, no devices
  ./configure --prefix="$prefix" --enable-static --disable-shared --enable-pic --disable-autodetect \
    --disable-programs --disable-doc --disable-debug --disable-avdevice --disable-encoders --disable-muxers --disable-devices \
    --enable-libdav1d --enable-libxml2 --enable-zlib --enable-iconv "${parts[@]}" \
    --pkg-config="$PKG_CONFIG" --extra-cflags="$CFLAGS" --extra-ldflags="$LDFLAGS" ||
    { tail -60 ffbuild/config.log; return 1; }
  make -j"$jobs" install
}
mpv() {
  local parts=()
  case "$os" in
    Darwin) parts=(-Dcoreaudio=enabled) ;;
    # prefer_static: meson takes zlib's and iconv's DLLs otherwise, -static or not
    Windows) parts=(-Dwasapi=enabled -Dwin32-threads=enabled -Dprefer_static=true) ;;
    *) parts=(-Dalsa=enabled -Dpulse=enabled) ;;
  esac
  local src="$work/src/mpv"
  rm -rf "$src/_build"
  if [ "$os" = Darwin ]; then
    # The sound output uses two helpers that mpv only builds along with its window
    cp "$src/osdep/utils-mac.c" "$src/osdep/utils-mac-sound.c"
    grep -q utils-mac-sound "$src/meson.build" ||
      sed -i '' "s|^if features\['cocoa'\]\$|if darwin and not features['cocoa']\\
    sources += files('osdep/utils-mac-sound.c')\\
endif\\
\\
&|" "$src/meson.build"
  elif [ "$os" = Linux ]; then
    export LDFLAGS="-static-libgcc -Wl,--exclude-libs,ALL -Wl,--no-undefined -Wl,--as-needed"
  fi
  meson setup "$src/_build" "$src" --prefix "$prefix" --libdir lib --buildtype release --default-library shared \
    --wrap-mode nodownload -Dauto_features=disabled -Dgl=disabled -Dgpl=false -Dcplayer=false -Dlibmpv=true -Dbuild-date=false \
    -Diconv=enabled -Dzlib=enabled -Dvector=enabled "${parts[@]}"
  ninja -C "$src/_build" install
}

# What doesn't need the others, at the same time
step freetype freetype
first=()
step fribidi fribidi & first+=($!)
step harfbuzz harfbuzz & first+=($!)
step dav1d dav1d & first+=($!)
step xml2 xml2 & first+=($!)
step placebo placebo & first+=($!)
for p in "${first[@]}"; do wait "$p"; done
step ass ass & a=$!
step ffmpeg ffmpeg & f=$!
wait $a; wait $f
step mpv mpv

if [ "$os" = Darwin ]; then
  lib="$out/libmpv.2.dylib"
  cp "$prefix/lib/libmpv.2.dylib" "$lib"; chmod u+w "$lib"
  strip -x "$lib"
  install_name_tool -id @rpath/libmpv.2.dylib "$lib"
  codesign -f -s - "$lib"
  # The Mac linker lets missing functions pass, and the app would crash on the first use of one
  if nm -m "$prefix/lib/libmpv.2.dylib" | grep 'dynamically looked up'; then echo "functions are missing" >&2; exit 1; fi
  # Only what every Mac has
  if otool -L "$lib" | tail -n +3 | grep -vE '^\s+(/usr/lib/|/System/Library/)'; then echo "links to something a Mac doesn't have" >&2; exit 1; fi
elif [ "$os" = Windows ]; then
  lib="$out/libmpv-2.dll"
  cp "$prefix/bin/libmpv-2.dll" "$lib"
  strip --strip-unneeded "$lib"
  # Only what every PC has: the compiler's own libraries and graphics drivers (vulkan-1.dll) aren't there
  needs=$(objdump -p "$lib" | sed -n 's/.*DLL Name: //p' | sort -u); echo "$needs"
  if echo "$needs" | grep -iE '^lib|vulkan'; then echo "links to something a PC doesn't have" >&2; exit 1; fi
  objdump -p "$lib" | grep -q mpv_render_context_render || { echo "no player functions in it" >&2; exit 1; }
else
  lib="$out/libmpv.so.2"
  cp -L "$prefix/lib/libmpv.so.2" "$lib"
  strip --strip-unneeded "$lib"
  readelf -d "$lib" | grep NEEDED
fi

# Their licences go into the app beside the library
mkdir -p "$out/licenses"
license() { local name=$1; shift; (cd "$work/src/$name" && cat "$@") > "$out/licenses/$name.txt"; }
license mpv Copyright LICENSE.LGPL
license ffmpeg LICENSE.md COPYING.LGPLv2.1 COPYING.LGPLv3 COPYING.GPLv3
license placebo LICENSE
license ass COPYING
license fribidi COPYING
license harfbuzz COPYING
license freetype LICENSE.TXT docs/FTL.TXT
license dav1d COPYING
license xml2 Copyright
{
  echo "The video player in this app is libmpv, built from these sources, all under the licences in this folder:"
  echo "$sources" | awk 'NF { print "- " $2 " " $3 }'
  echo "How it was built, and our changes: https://github.com/Hyperdsk/hyper-stream/tree/master/scripts/player-libs"
} > "$out/licenses/README.txt"
ls -laR "$out"
