#!/usr/bin/env bash
# Prepares an x86-64 Linux machine for building GrayPipe. Needs no root, only curl, tar and sha256sum.
# Usage: scripts/setup.sh [folder], then: source <folder>/env.sh
# It accepts the Android SDK license (https://developer.android.com/studio/terms) for whoever runs it.
set -euo pipefail

root="$(realpath -m "${1:-$HOME/.local/share/graypipe-build}")"
jdk="$root/jdk-25.0.5.1"
url=https://github.com/adoptium/temurin25-binaries/releases/download/jdk-25.0.5.1%2B2/OpenJDK25U-jdk_x64_linux_hotspot_25.0.5.1_2.tar.gz
sha256=760f91b22c3efc9bd1b64ff950598231be82928cc807e30691a0e7a2995a62c0

mkdir -p "$root/android/licenses"
if [ ! -e "$jdk" ]; then
  echo "Installing Temurin JDK 25.0.5.1"
  work="$(mktemp -d "$root/.setup.XXXX")"
  trap 'rm -rf "$work"' EXIT
  curl -fsSL --retry 3 "$url" -o "$work/jdk.tar.gz"
  echo "$sha256  $work/jdk.tar.gz" | sha256sum --check --quiet
  mkdir "$work/jdk"
  tar xzf "$work/jdk.tar.gz" --strip-components=1 -C "$work/jdk"
  mv "$work/jdk" "$jdk"
fi

# The hash of the license text. With it Gradle downloads the SDK parts itself.
echo 24333f8a63b6825ea9c5514f83c2829b004d1fee > "$root/android/licenses/android-sdk-license"

cat > "$root/env.sh" <<ENV
export JAVA_HOME="$jdk" ANDROID_HOME="$root/android"
export PATH="\$JAVA_HOME/bin:\$PATH"
ENV
echo "Ready. Run: source \"$root/env.sh\""
