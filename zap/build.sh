#!/usr/bin/env bash
# build.sh — Build the Insomnia ZAP add-on (.zap) with only a JDK (no Gradle).
#
# Downloads the ZAP core jar (compile-only) + the few compile deps we reference
# from Maven Central, compiles every .java under src/main/java, bundles the
# ZapAddOn.xml manifest, and packages dist/insomnia-alpha-1.zap — a loadable ZAP
# add-on (File -> Load Add-on File). The canonical/publish build is build.gradle.kts.
#
# Usage:  ./build.sh  [zap_version]
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$HERE"

ZAP_VERSION="${1:-2.16.1}"
# Use RELATIVE paths for lib/build/src so the classpath works with a Windows
# javac too (Git Bash absolute /c/... paths are not understood by javac on
# Windows). We cd into $HERE above, so relative paths resolve correctly.
LIB_DIR="lib"
BUILD_DIR="build/classes"
DIST_DIR="dist"
SRC_DIR="src/main/java"
RES_DIR="src/main/resources"
ZAP_NAME="insomnia-alpha-1.zap"

# Maven Central coordinates (compile-only). ZAP core + the transitive classes our
# sources actually touch (log4j-api logger, commons-httpclient URI, commons-config
# + commons-lang for OptionsParam config save()).
declare -a DEPS=(
  "org/zaproxy/zap/$ZAP_VERSION/zap-$ZAP_VERSION.jar"
  "org/apache/logging/log4j/log4j-api/2.23.1/log4j-api-2.23.1.jar"
  "commons-httpclient/commons-httpclient/3.1/commons-httpclient-3.1.jar"
  "commons-configuration/commons-configuration/1.10/commons-configuration-1.10.jar"
  "commons-lang/commons-lang/2.6/commons-lang-2.6.jar"
)

mkdir -p "$LIB_DIR" "$BUILD_DIR" "$DIST_DIR"

CP=""
for coord in "${DEPS[@]}"; do
    jar="$LIB_DIR/$(basename "$coord")"
    if [ ! -f "$jar" ]; then
        echo "[*] Downloading $(basename "$coord") ..."
        curl -fsSL "https://repo1.maven.org/maven2/$coord" -o "$jar"
    fi
    CP="$CP${CP:+;}$jar"
done

echo "[*] Compiling sources ..."
find "$BUILD_DIR" -type f -name '*.class' -delete 2>/dev/null || true
mapfile -t SOURCES < <(find "$SRC_DIR" -name '*.java')
javac -encoding UTF-8 --release 17 -cp "$CP" -d "$BUILD_DIR" "${SOURCES[@]}"

# Bundle the ZapAddOn.xml manifest (must be at the jar root) + any resources.
echo "[*] Bundling manifest + resources ..."
cp "$RES_DIR/ZapAddOn.xml" "$BUILD_DIR/ZapAddOn.xml"
if [ -d "$RES_DIR" ]; then
    (cd "$RES_DIR" && find . -type f ! -name 'ZapAddOn.xml' | while read -r f; do
        mkdir -p "$BUILD_DIR/$(dirname "$f")"
        cp "$f" "$BUILD_DIR/$f"
    done)
fi

echo "[*] Packaging $ZAP_NAME ..."
jar --create --file "$DIST_DIR/$ZAP_NAME" -C "$BUILD_DIR" .

echo ""
echo "[+] Built: $DIST_DIR/$ZAP_NAME"
echo "    Load in ZAP -> File -> Load Add-on File -> select this .zap."
