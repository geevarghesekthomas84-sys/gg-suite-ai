#!/usr/bin/env bash
# Runs the AI assistant's offline tests. Nothing reaches a real model.
# Needs the suite built first (./build.sh at the top of the repository).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
if [ -x "$ROOT/jdk/bin/javac" ]; then
    export JAVA_HOME="$ROOT/jdk"
    export PATH="$ROOT/jdk/bin:$PATH"
fi
[ -f dist/ggsuite.jar ] || { echo "dist/ggsuite.jar is missing. Run ./build.sh first." >&2; exit 1; }
case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) S=';' ;; *) S=':' ;; esac
OUT=ai/build
rm -rf "$OUT" && mkdir -p "$OUT/classes" "$OUT/tests"
SRCS=(); while IFS= read -r f; do SRCS+=("$f"); done < <(find ai/src -name '*.java')
javac -encoding UTF-8 -d "$OUT/classes" -cp dist/ggsuite.jar "${SRCS[@]}"
javac -encoding UTF-8 -d "$OUT/tests" -cp "dist/ggsuite.jar${S}$OUT/classes" ai/tests/aiassist/AiAssistTest.java
# The last argument is the bridge's own class path: the assistant's classes only.
java -cp "dist/ggsuite.jar${S}$OUT/classes${S}$OUT/tests" aiassist.AiAssistTest "$OUT/classes"
