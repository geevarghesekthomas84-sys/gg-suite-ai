#!/usr/bin/env bash
# Builds the Open Suite AI extension into dist/opensuite-ai.jar.
#
# It compiles against Open Suite's own jar. By default that is a checkout of
# open-suite next to this one (../open-suite/dist/opensuite.jar, made by its
# ./build.sh); set OPENSUITE to another checkout, or OPENSUITE_JAR to the jar.
# Load the result under Extensions > Installed > Add in Open Suite.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"
OPENSUITE="${OPENSUITE:-$ROOT/../open-suite}"
OPENSUITE_JAR="${OPENSUITE_JAR:-$OPENSUITE/dist/opensuite.jar}"
if [ -x "$OPENSUITE/jdk/bin/javac" ]; then
    export JAVA_HOME="$OPENSUITE/jdk"
    export PATH="$OPENSUITE/jdk/bin:$PATH"
fi
[ -f "$OPENSUITE_JAR" ] || {
    echo "Open Suite's jar was not found at $OPENSUITE_JAR." >&2
    echo "Build open-suite first (./build.sh there), or set OPENSUITE or OPENSUITE_JAR." >&2
    exit 1
}
OUT=build
rm -rf "$OUT" && mkdir -p "$OUT/classes/META-INF/services" dist
SRCS=(); while IFS= read -r f; do SRCS+=("$f"); done < <(find src -name '*.java')
javac -encoding UTF-8 -Xlint:-options --release 25 -d "$OUT/classes" -cp "$OPENSUITE_JAR" "${SRCS[@]}"
echo "aiassist.AiExtension" > "$OUT/classes/META-INF/services/opensuite.core.ToolModule"
jar cf dist/opensuite-ai.jar -C "$OUT/classes" .
echo "Built dist/opensuite-ai.jar ($(du -h dist/opensuite-ai.jar | cut -f1))"
