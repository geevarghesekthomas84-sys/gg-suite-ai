#!/usr/bin/env bash
# Builds the AI extension and runs its offline tests. Nothing reaches a real model.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT"
if [ -x "$ROOT/jdk/bin/javac" ]; then
    export JAVA_HOME="$ROOT/jdk"
    export PATH="$ROOT/jdk/bin:$PATH"
fi
case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) S=';' ;; *) S=':' ;; esac
bash extensions/ai/build-ai.sh
OUT=extensions/ai/build
mkdir -p "$OUT/tests"
javac -encoding UTF-8 -d "$OUT/tests" -cp "dist/opensuite.jar${S}$OUT/classes" extensions/ai/tests/aiassist/AiAssistTest.java
# The last argument is the bridge's own class path: the extension's classes only.
java -cp "dist/opensuite.jar${S}$OUT/classes${S}$OUT/tests" aiassist.AiAssistTest "$OUT/classes"
