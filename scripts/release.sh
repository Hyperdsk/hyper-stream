#!/usr/bin/env bash
# Builds Hyper Stream on this Mac and publishes the builds as a GitHub release, without GitHub
# Actions: the version commit says [skip ci] and tags don't start a workflow.
#
#   scripts/release.sh            next patch version (1.1.1 -> 1.1.2)
#   scripts/release.sh 1.2.0      a given version
#   scripts/release.sh --dry-run  build and collect the files only: no commit, tag or release
#   --skip-tests                  don't run the desktop tests first
#   --draft                       publish the release as a draft, to check before it goes out
#   --mac-only                    build only the Apple silicon Mac app: no Android or Intel Mac build.
#                                 Android's updater skips a release with no APK, so it's safe to publish
#   --all-platforms               then have GitHub Actions build the Windows, Linux and Intel Mac apps
#                                 and add them to the release (about 15 minutes; uses Actions minutes)
#   --add-platforms v1.2.0        only that, for a release that's already published
#   --only macos-intel            with --add-platforms: just these (comma separated: macos-intel,
#                                 linux-x64, windows-x64)
#
# A run that stopped after pushing its tag (say, the upload failed) is finished by running the
# script again: it publishes the tagged version instead of starting the next one.
#
# Android-only releases are made by .github/workflows/android-release.yml from a tag such as
# v1.2.1-android. This script still makes the combined desktop and Android releases.
#
# What a Mac can build:
#   macOS Apple silicon (.dmg and a portable .zip) and Android/Android TV (.apk), always.
#   macOS Intel (.dmg and .zip) too, when an Intel (x86_64) JDK 17 is installed; it runs under Rosetta.
#   Windows and Linux installers can only be built on those systems: --all-platforms gets them from
#   GitHub Actions, otherwise local releases leave them out.
#
# Needs: JDK 17, the Android SDK, gh signed in, and the Android signing key in ~/.gradle/gradle.properties
# (see androidApp/ANDROID.md), so the APK updates earlier installs.
set -euo pipefail

cd "$(dirname "$0")/.."
REPO="Hyperdsk/hyper-stream"
# Put first in the next release's notes when it exists, then removed by the version commit
NOTICE="scripts/release-notice.md"
# The Hyper Stream signing key's certificate; an APK signed with any other key can't update installs
SIGNING_SHA256="9bce46dbbffe5c62cc818473c28a6025c353a47847ea3a195d75394e943a36dd"

dry_run=false
skip_tests=false
draft=false
mac_only=false
all_platforms=false
add_to=""
only=""
version=""
args=("$@")
for ((i = 0; i < ${#args[@]}; i++)); do
  arg="${args[$i]}"
  case "$arg" in
    --all-platforms) all_platforms=true ;;
    --add-platforms) i=$((i + 1)); add_to="${args[$i]:-}"; [ -n "$add_to" ] || { echo "--add-platforms needs a tag, like v1.2.0" >&2; exit 2; } ;;
    --only) i=$((i + 1)); only="${args[$i]:-}"; [ -n "$only" ] || { echo "--only needs platforms, like macos-intel" >&2; exit 2; } ;;
    --dry-run) dry_run=true ;;
    --skip-tests) skip_tests=true ;;
    --draft) draft=true ;;
    --mac-only) mac_only=true ;;
    -h|--help) awk 'NR > 1 && /^#/ { sub(/^# ?/, ""); print; next } NR > 1 { exit }' "$0"; exit 0 ;;
    [0-9]*.[0-9]*.[0-9]*) version="$arg" ;;
    *) echo "Unknown option: $arg (see --help)" >&2; exit 2 ;;
  esac
done

step() { printf '\n\033[1;34m==> %s\033[0m\n' "$*"; }
fail() { printf '\033[1;31mError: %s\033[0m\n' "$*" >&2; exit 1; }

# Has GitHub Actions build a release's Windows, Linux and Intel Mac apps and add them to it
other_platforms() {
  local tag="$1"
  gh release view "$tag" -R "$REPO" >/dev/null 2>&1 || fail "There's no release $tag on GitHub."
  step "Asking GitHub Actions for the ${only:-Windows, Linux and Intel Mac} builds of $tag"
  gh workflow run desktop.yml -R "$REPO" --ref master -f release_tag="$tag" -f platforms="$only"
  sleep 5
  gh run list -R "$REPO" --workflow desktop.yml --limit 1 --json url --jq '.[0].url'
  echo "They're added to the release as each finishes, in about 15 minutes."
}

if [ -n "$add_to" ]; then
  other_platforms "$add_to"
  exit 0
fi

# ---------- Checks ----------

step "Checking the repository"
[ "$(git rev-parse --abbrev-ref HEAD)" = "master" ] || fail "Switch to master first."
if ! $dry_run; then
  [ -z "$(git status --porcelain)" ] || fail "Commit or stash your changes first; the release is built from master as committed."
  git fetch -q origin master --tags
  [ "$(git rev-list --count HEAD..origin/master)" = "0" ] || fail "master is behind origin/master: pull first."
  gh auth status >/dev/null 2>&1 || fail "Sign in to GitHub with: gh auth login"
fi

last=$(git tag --list 'v*' --sort=-v:refname | grep -E '^v[0-9]+\.[0-9]+\.[0-9]+' | head -1)
# A version that was committed and tagged here but never published: finish it
resume=false
if [ -z "$version" ] && [ -n "$last" ] && ! $dry_run \
  && [ "$(git rev-parse "$last^{commit}")" = "$(git rev-parse HEAD)" ] \
  && ! gh release view "$last" -R "$REPO" >/dev/null 2>&1; then
  version="${last#v}"
  resume=true
  last=$(git tag --list 'v*' --sort=-v:refname | grep -E '^v[0-9]+\.[0-9]+\.[0-9]+' | grep -vx "v$version" | head -1)
  echo "v$version is tagged but was never published: publishing it now."
fi
if [ -z "$version" ]; then
  last_version="${last#v}"
  # An Android-only release tag is v1.2.1-android; use the same version for the next full release.
  IFS=. read -r major minor patch <<<"${last_version%%-*}"
  version="$major.$minor.$((patch + 1))"
fi
tag="v$version"
IFS=. read -r major minor patch <<<"$version"
(( major > 0 )) || fail "Installers need a version of 1.0.0 or later."
# Each release's version code is higher than the last one's, so Android installs it as an update.
# (GitHub's test builds use their run number, which stays far below.)
code=$((major * 10000 + minor * 100 + patch))
# Two digits each, or two versions get the same code (1.2.100 and 1.3.0) and Android won't update
(( minor < 100 && patch < 100 )) || fail "$version can't be released: the minor and patch numbers must stay under 100."
if ! $resume; then
  git rev-parse -q --verify "refs/tags/$tag" >/dev/null && fail "$tag already exists."
  [ -z "$(git tag --list "$tag-*")" ] || fail "$version is already used by another tag (Android-only release)."
fi
echo "Releasing $tag (Android version code $code), last release ${last:-none}"

$mac_only || grep -q '^hyperstream.keystorePassword=' "$HOME/.gradle/gradle.properties" 2>/dev/null \
  || fail "The Android signing key isn't set up in ~/.gradle/gradle.properties (see androidApp/ANDROID.md)."

# ---------- Build ----------

props=(-PappVersion="$version" -PappVersionCode="$code")
if ! $skip_tests; then
  step "Running the desktop tests"
  ./gradlew :appCore:jvmTest -q
fi

if ! $mac_only; then
  step "Building the Android app"
  ./gradlew :androidApp:assembleRelease "${props[@]}" -q
fi

step "Building the macOS app (Apple silicon)"
./gradlew :desktopApp:packageDmg :desktopApp:createDistributable "${props[@]}" -q

dist="dist/$version"
rm -rf "$dist"
mkdir -p "$dist"
out=desktopApp/build/compose/binaries/main

collect_mac() {
  local arch="$1"
  cp "$out"/dmg/*.dmg "$dist/HyperStream-$version-macos-$arch.dmg"
  # A portable copy that needs no installer
  ditto -c -k --keepParent "$out/app/HyperStream.app" "$dist/HyperStream-$version-macos-$arch.zip"
}
collect_mac apple-silicon
$mac_only || cp androidApp/build/outputs/apk/release/androidApp-release.apk "$dist/HyperStream-$version-android-and-tv.apk"

# An installed JDK 17 built for Intel. (java_home's -a flag is ignored here, so read each JDK's own release file.)
intel_jdk=""
for home in /Library/Java/JavaVirtualMachines/*/Contents/Home "$HOME"/Library/Java/JavaVirtualMachines/*/Contents/Home; do
  [ -f "$home/release" ] || continue
  if grep -q '^OS_ARCH="x86_64"' "$home/release" && grep -q '^JAVA_VERSION="17' "$home/release"; then
    intel_jdk="$home"
    break
  fi
done
if $mac_only; then
  :
elif [ -n "$intel_jdk" ] && /usr/bin/pgrep -q oahd; then
  step "Building the macOS app (Intel, under Rosetta)"
  # Its own Gradle daemon on the Intel JDK, so jpackage makes an Intel app. --rerun-tasks, or the
  # Apple silicon build's outputs would count as up to date
  JAVA_HOME="$intel_jdk" arch -x86_64 ./gradlew --no-daemon :desktopApp:createRuntimeImage :desktopApp:packageDmg :desktopApp:createDistributable \
    "${props[@]}" --rerun-tasks -q
  file "$out/app/HyperStream.app/Contents/MacOS/HyperStream" | grep -q x86_64 || fail "The Intel build came out for another architecture."
  collect_mac intel
  # Leave build/ with the Apple silicon app again, for running locally
  ./gradlew :desktopApp:createDistributable "${props[@]}" -q
else
  echo "No Intel JDK 17 (or no Rosetta): skipping the Intel Mac build."
fi

if ! $mac_only; then
  step "Checking the APK's signature"
  apksigner=$(ls -d "${ANDROID_HOME:-$HOME/Library/Android/sdk}"/build-tools/*/ | sort -V | tail -1)apksigner
  cert=$("$apksigner" verify --print-certs "$dist/HyperStream-$version-android-and-tv.apk" | sed -n 's/.*SHA-256 digest: //p' | head -1)
  [ "$cert" = "$SIGNING_SHA256" ] || fail "The APK is signed with another key ($cert); it wouldn't update existing installs."
fi

echo
ls -lh "$dist"

if $dry_run; then
  step "Dry run: built $tag into $dist, nothing committed or published"
  exit 0
fi

# ---------- Publish ----------

if $resume; then
  step "Pushing $tag (committed and tagged by the earlier run)"
  git push -q origin master "$tag"
else
step "Committing the version and tagging $tag"
sed -i '' -E "s/(findProperty\(\"appVersion\"\) as String\?\) \?: )\"[0-9.]+\"/\1\"$version\"/" \
  desktopApp/build.gradle.kts androidApp/build.gradle.kts appCore/build.gradle.kts
git add desktopApp/build.gradle.kts androidApp/build.gradle.kts appCore/build.gradle.kts
git rm -q --ignore-unmatch "$NOTICE"
# [skip ci]: GitHub doesn't start workflows for this push; the builds are already made
git commit -q -m "Hyper Stream $version [skip ci]"
git tag -a "$tag" -m "Hyper Stream $version"
git push -q origin master "$tag"
fi

step "Publishing the release"
notes=$(mktemp)
{
  # Something everyone must know before installing: scripts/release-notice.md, first on the page, as
  # the app's update screen shows only the start of these notes. The version commit removes it, so
  # it's in one release only; HEAD~1 still has it
  if git cat-file -e "HEAD~1:$NOTICE" 2>/dev/null; then git show "HEAD~1:$NOTICE"; echo; fi
  echo "## Download"
  echo
  echo "- **macOS:** \`-macos-apple-silicon.dmg\` for M-series Macs$( [ -f "$dist/HyperStream-$version-macos-intel.dmg" ] && echo ", \`-macos-intel.dmg\` for Intel Macs"). Needs [VLC](https://www.videolan.org/vlc/). The app isn't notarized, so macOS blocks it the first time: open it once, then choose Open Anyway in System Settings → Privacy & Security. The \`.zip\` is the same app without an installer."
  if [ -f "$dist/HyperStream-$version-android-and-tv.apk" ]; then
    echo "- **Android phones, tablets and TV:** \`-android-and-tv.apk\` (allow installs from unknown sources). It installs over releases after 2.0.0. Version 2.0.0 and older are a separate app: install this one beside it, then remove the old one."
  else
    echo "- **Android phones, tablets and TV:** not in this release; the last Android build is still the newest."
  fi
  if $all_platforms; then
    echo "- **Windows:** the \`.msi\` installer, or the portable \`.zip\`. **Linux:** the \`.flatpak\` (VLC included), the \`.deb\` package, or the portable \`.tar.gz\`. All but the Flatpak need VLC. These are added a few minutes after the release."
  else
    echo "- **Windows and Linux:** not in this release."
  fi
  echo
  echo "## Changes"
  echo
  git log --no-merges --format='- %s' "${last:+$last..}HEAD~1" | grep -v '\[skip ci\]' || true
} >"$notes"
gh release create "$tag" "$dist"/* -R "$REPO" --title "Hyper Stream $version" --notes-file "$notes" $($draft && echo --draft)
rm -f "$notes"
gh release view "$tag" -R "$REPO" --json url --jq .url
if $all_platforms; then other_platforms "$tag"; fi
