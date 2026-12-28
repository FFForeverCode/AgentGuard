#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

work=$(mktemp -d "${TMPDIR:-/tmp}/agentguard.XXXXXXXX")
printf 'Test directory: %s\n' "$work"
javac -version
java -version
javac --release 21 -encoding UTF-8 -Xlint:all -Werror -d "$work/classes" \
    src/main/java/agentguard/runtime/*.java src/test/java/agentguard/runtime/*.java
java -cp "$work/classes" agentguard.runtime.TaskExecutionTest
java -cp "$work/classes" agentguard.runtime.SnapshotStoreTest "$work/store-tests"
java -cp "$work/classes" agentguard.runtime.FileTaskIT create "$work/heading.txt"
java -cp "$work/classes" agentguard.runtime.FileTaskIT restart "$work/heading.txt"
java -cp "$work/classes" agentguard.runtime.SnapshotStoreIT write "$work/records"
java -cp "$work/classes" agentguard.runtime.SnapshotStoreIT read "$work/records"
