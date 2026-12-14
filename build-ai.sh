#!/usr/bin/env bash
# Builds the optional AI assistant extension into dist/opensuite-ai.jar.
#
# The extension is not part of Open Suite: build.sh never compiles it, the
# release and package scripts never ship it, and the suite runs without it.
# Load the jar under Extensions > Installed > Add to use it.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT"
if [ -x "$ROOT/jdk/bin/javac" ]; then
    export JAVA_HOME="$ROOT/jdk"
    export PATH="$ROOT/jdk/bin:$PATH"
fi
[ -f dist/opensuite.jar ] || { echo "dist/opensuite.jar is missing. Run ./build.sh first." >&2; exit 1; }
OUT=extensions/ai/build
rm -rf "$OUT" && mkdir -p "$OUT/classes/META-INF/services"
SRCS=(); while IFS= read -r f; do SRCS+=("$f"); done < <(find extensions/ai/src -name '*.java')
javac -encoding UTF-8 -Xlint:-options -d "$OUT/classes" -cp dist/opensuite.jar "${SRCS[@]}"
echo "aiassist.AiExtension" > "$OUT/classes/META-INF/services/opensuite.core.ToolModule"
jar cf dist/opensuite-ai.jar -C "$OUT/classes" .
echo "Built dist/opensuite-ai.jar ($(du -h dist/opensuite-ai.jar | cut -f1))"
