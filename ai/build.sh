#!/usr/bin/env bash
# Builds the GG Suite AI extension into dist/ggsuite-ai.jar.
#
# It compiles against GG Suite's own jar. By default that is a checkout of
# gg-suite next to this one (../gg-suite/dist/ggsuite.jar, made by its
# ./build.sh); set GGSUITE to another checkout, or GGSUITE_JAR to the jar.
# Load the result under Extensions > Installed > Add in GG Suite.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"
GGSUITE="${GGSUITE:-$ROOT/../gg-suite}"
GGSUITE_JAR="${GGSUITE_JAR:-$GGSUITE/dist/ggsuite.jar}"
if [ -x "$GGSUITE/jdk/bin/javac" ]; then
    export JAVA_HOME="$GGSUITE/jdk"
    export PATH="$GGSUITE/jdk/bin:$PATH"
fi
[ -f "$GGSUITE_JAR" ] || {
    echo "GG Suite's jar was not found at $GGSUITE_JAR." >&2
    echo "Build gg-suite first (./build.sh there), or set GGSUITE or GGSUITE_JAR." >&2
    exit 1
}
OUT=build
rm -rf "$OUT" && mkdir -p "$OUT/classes/META-INF/services" dist
SRCS=(); while IFS= read -r f; do SRCS+=("$f"); done < <(find src -name '*.java')
javac -encoding UTF-8 -Xlint:-options --release 25 -d "$OUT/classes" -cp "$GGSUITE_JAR" "${SRCS[@]}"
echo "aiassist.AiExtension" > "$OUT/classes/META-INF/services/ggsuite.core.ToolModule"
jar cf dist/ggsuite-ai.jar -C "$OUT/classes" .
echo "Built dist/ggsuite-ai.jar ($(du -h dist/ggsuite-ai.jar | cut -f1))"
