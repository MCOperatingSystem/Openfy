#!/bin/bash
# Lays out the installed files in out/stage, from out/lib (gradle -PnoAndroid :desktop:stage)
set -euo pipefail
cd "$(dirname "$0")/.."
stage=out/stage
rm -rf "$stage"
mkdir -p "$stage/usr/share/openfy"
cp -r out/lib "$stage/usr/share/openfy/lib"
install -Dm755 packaging/openfy "$stage/usr/bin/openfy"
install -Dm644 packaging/openfy.desktop "$stage/usr/share/applications/openfy.desktop"
install -Dm644 packaging/openfy.svg "$stage/usr/share/icons/hicolor/scalable/apps/openfy.svg"
install -Dm644 LICENSE "$stage/usr/share/licenses/openfy/LICENSE"
