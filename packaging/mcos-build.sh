#!/usr/bin/bash
# Builds Openfy's package for this system from this code: the MCOS Store's "Build from source"
# (see mcos-build.json). Same steps as .github/workflows/build.yml.
# Needs MCOS_SYSTEM (rpm, deb or pacman), MCOS_VERSION (package version) and MCOS_OUT (where the package goes).
set -euo pipefail
root=$(cd "$(dirname -- "$0")/.." && pwd)
version=${MCOS_VERSION:?} out=${MCOS_OUT:?}
mkdir -p "$out"
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
cd "$root"

# A JDK (with javac) of version 17 or newer; prefer 21, then 17, then the newest
jdk=
for v in 21 17; do
    for d in /usr/lib/jvm/java-$v-openjdk* /usr/lib/jvm/java-$v-*; do
        [[ -x $d/bin/javac ]] && { jdk=$d; break 2; }
    done
done
# none: Eclipse Temurin 21, downloaded once into the user's cache (Fedora 45 only has JDK 25, too new
# for this Gradle)
if [[ -z $jdk ]]; then
    jdk=${XDG_CACHE_HOME:-$HOME/.cache}/mcos-build/temurin-21
    if [[ ! -x $jdk/bin/javac ]]; then
        arch=$(uname -m); [[ $arch == x86_64 ]] && arch=x64
        echo "No JDK 21 or 17 here: downloading Eclipse Temurin 21"
        rm -rf "$jdk" && mkdir -p "$jdk"
        curl -fL --retry 3 "https://api.adoptium.net/v3/binary/latest/21/ga/linux/$arch/jdk/hotspot/normal/eclipse" |
            tar -xz -C "$jdk" --strip-components=1 || jdk=
    fi
fi
if [[ -z $jdk ]]; then
    for d in $(ls -d /usr/lib/jvm/*/ 2>/dev/null | sort -rV); do
        d=${d%/}
        n=$("$d/bin/java" -XshowSettings:properties -version 2>&1 | sed -n 's/.*java.specification.version = //p')
        [[ -x $d/bin/javac && ${n%%.*} -ge 17 ]] 2>/dev/null && { jdk=$d; break; }
    done
fi
[[ -n $jdk ]] || { echo "No Java 17+ JDK (with javac) found in /usr/lib/jvm" >&2; exit 1; }
echo "Using JDK $jdk"
export JAVA_HOME=$jdk PATH=$jdk/bin:$PATH

# Gradle (many systems have none, or a very old one), downloaded once into the user's cache
gradle=${XDG_CACHE_HOME:-$HOME/.cache}/mcos-build/gradle-8.14.3
if [[ ! -x $gradle/bin/gradle ]]; then
    curl -fL --retry 3 -o "$work/gradle.zip" https://services.gradle.org/distributions/gradle-8.14.3-bin.zip
    rm -rf "$gradle" && mkdir -p "$(dirname "$gradle")" && unzip -q "$work/gradle.zip" -d "$(dirname "$gradle")"
fi
APP_VERSION=$version "$gradle/bin/gradle" --no-daemon -PnoAndroid :desktop:stage
packaging/stage.sh

case ${MCOS_SYSTEM:?} in
    pacman)
        cp packaging/arch/PKGBUILD "$work/"
        sed -i "s/^pkgver=.*/pkgver=$version/" "$work/PKGBUILD"
        (cd "$work" && OPENFY_STAGE="$root/out/stage" makepkg --nodeps --noconfirm -f)
        cp "$work"/*.pkg.tar.zst "$out/" ;;
    rpm)
        mkdir -p "$work"/{SOURCES,SPECS,BUILD,RPMS,SRPMS}
        rpmbuild -bb --define "_topdir $work" --define "app_version $version" \
            --define "stage_dir $root/out/stage" packaging/openfy.spec
        cp "$work"/RPMS/noarch/*.rpm "$out/" ;;
    deb)
        packaging/debian/build-deb.sh "$version"
        cp out/openfy_"$version"_all.deb "$out/" ;;
    *) echo "unknown system: $MCOS_SYSTEM" >&2; exit 2 ;;
esac
ls -l "$out"
