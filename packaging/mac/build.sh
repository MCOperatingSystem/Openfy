#!/bin/bash
# Makes dist/Openfy.app from out/lib (gradle -PnoAndroid :desktop:stage) with its own Java inside. Needs a
# JDK 17 or newer in JAVA_HOME. The Mac kit (MCOS-store/mac-kit) signs it, tries it and packs it.
set -euo pipefail
version=$1
cd "$(dirname "$0")/../.."
rm -rf dist build-mac
mkdir -p build-mac/icon.iconset
for size in 16 32 128 256 512; do
  "$JAVA_HOME/bin/java" -cp "out/lib/*" org.mcos.openfy.MainKt --icon "build-mac/icon.iconset/icon_${size}x${size}.png" $size
done
iconutil -c icns -o build-mac/openfy.icns build-mac/icon.iconset
# (a Mac app's version can't start with 0)
"$JAVA_HOME/bin/jpackage" --type app-image --name Openfy --dest dist \
  --app-version "$(sed 's/^0\./1./' <<<"$version")" --vendor "MC OS" --mac-package-identifier io.github.mcoperatingsystem.openfy \
  --input out/lib --main-jar openfy.jar --main-class org.mcos.openfy.MainKt \
  --java-options -Xmx700m --java-options "-Dapple.awt.application.name=Openfy" --icon build-mac/openfy.icns \
  --add-modules ALL-MODULE-PATH --jlink-options "--strip-debug --no-header-files --no-man-pages"
/usr/libexec/PlistBuddy -c "Set :CFBundleShortVersionString $version" -c "Set :CFBundleVersion $version" dist/Openfy.app/Contents/Info.plist
