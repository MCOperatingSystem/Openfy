#!/bin/bash
# Wraps out/stage (made by packaging/stage.sh) into out/openfy_VERSION_all.deb
set -euo pipefail
version=${1:?version}
root=$(cd "$(dirname "$0")/../.." && pwd)
pkg=$(mktemp -d)
trap 'rm -rf -- "$pkg"' EXIT
chmod 755 "$pkg"
cp -a "$root/out/stage/." "$pkg/"
mkdir -p "$pkg/DEBIAN" "$pkg/usr/share/doc/openfy"
mv "$pkg/usr/share/licenses/openfy/LICENSE" "$pkg/usr/share/doc/openfy/copyright"
rm -r "$pkg/usr/share/licenses"
cat > "$pkg/DEBIAN/control" <<CONTROL
Package: openfy
Version: $version
Architecture: all
Maintainer: MCOperatingSystem <https://github.com/MCOperatingSystem/Openfy>
Installed-Size: $(du -sk "$pkg" | cut -f1)
Depends: openjdk-21-jre | openjdk-25-jre | openjdk-17-jre | java17-runtime | java21-runtime, libasound2t64 | libasound2
Recommends: pipewire-alsa | libasound2-plugins, pulseaudio-utils
Section: sound
Priority: optional
Homepage: https://github.com/MCOperatingSystem/Openfy
Description: Music from YouTube, with a small AI as your DJ
 Openfy plays music from YouTube. A small AI on your computer is the DJ: it
 learns from what you skip. With playlists, and any song as an MP3.
CONTROL
dpkg-deb --root-owner-group --build "$pkg" "$root/out/openfy_${version}_all.deb"
