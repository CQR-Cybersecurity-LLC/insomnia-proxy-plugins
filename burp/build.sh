#!/usr/bin/env bash
# build.sh — Build insomnia-burp.jar with only a JDK (no Gradle/Maven needed).
#
# Downloads the Burp Montoya API jar (compile-only) from Maven Central, compiles
# every .java under src/main/java, and packages dist/insomnia-burp.jar.
#
# Usage:  ./build.sh  [montoya_version]
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$HERE"

MONTOYA_VERSION="${1:-2025.5}"
LIB_DIR="$HERE/lib"
BUILD_DIR="$HERE/build/classes"
DIST_DIR="$HERE/dist"
SRC_DIR="$HERE/src/main/java"
JAR_NAME="insomnia-burp.jar"
MONTOYA_JAR="$LIB_DIR/montoya-api-$MONTOYA_VERSION.jar"
MONTOYA_URL="https://repo1.maven.org/maven2/net/portswigger/burp/extensions/montoya-api/$MONTOYA_VERSION/montoya-api-$MONTOYA_VERSION.jar"

mkdir -p "$LIB_DIR" "$BUILD_DIR" "$DIST_DIR"

if [ ! -f "$MONTOYA_JAR" ]; then
    echo "[*] Downloading Montoya API $MONTOYA_VERSION ..."
    if command -v curl >/dev/null 2>&1; then
        curl -fsSL "$MONTOYA_URL" -o "$MONTOYA_JAR"
    else
        wget -q "$MONTOYA_URL" -O "$MONTOYA_JAR"
    fi
else
    echo "[*] Using cached $MONTOYA_JAR"
fi

echo "[*] Compiling sources ..."
rm -rf "${BUILD_DIR:?}/"* 2>/dev/null || true
mapfile -t SOURCES < <(find "$SRC_DIR" -name '*.java')
javac -encoding UTF-8 --release 17 -cp "$MONTOYA_JAR" -d "$BUILD_DIR" "${SOURCES[@]}"

# Copy non-code resources (META-INF/services service descriptor, etc.)
RES_DIR="$HERE/src/main/resources"
if [ -d "$RES_DIR" ]; then
    echo "[*] Copying resources ..."
    (cd "$RES_DIR" && find . -type f | while read -r f; do
        mkdir -p "$BUILD_DIR/$(dirname "$f")"
        cp "$f" "$BUILD_DIR/$f"
    done)
fi

echo "[*] Packaging $JAR_NAME ..."
MANIFEST="$HERE/build/MANIFEST.MF"
cat > "$MANIFEST" <<'EOF'
Manifest-Version: 1.0
Implementation-Title: Insomnia MCP Burp Extension
Implementation-Version: 1.0.0

EOF

jar --create --file "$DIST_DIR/$JAR_NAME" --manifest "$MANIFEST" -C "$BUILD_DIR" .

echo ""
echo "[+] Built: $DIST_DIR/$JAR_NAME"
echo "    Load in Burp -> Extensions -> Add -> Java -> select this jar."
