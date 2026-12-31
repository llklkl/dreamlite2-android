#!/usr/bin/env bash
# JDK 17+, com.microsoft.onnxruntime:onnxruntime:1.32.0 and org.json:json.
set -eu
if [[ $# -lt 2 || $# -gt 3 ]]; then
    echo "Usage: ORT_JAR=... JSON_JAR=... $0 unpacked-model-dir output-dir [512|768|1024]" >&2
    exit 2
fi
repo=$(cd "$(dirname "$0")/.." && pwd)
src=$repo/app/src/main/java/com/llklkl/dreamlite
classpath=${ORT_JAR:?Desktop ONNX Runtime jar required}:${JSON_JAR:?org.json jar required}
classes=$(mktemp -d)
trap 'rm -rf "$classes"' EXIT
javac --release 11 -encoding UTF-8 -Xlint:all -cp "$classpath" -d "$classes" \
    "$src"/{DreamPipeline,DreamTokenizer}.java "$repo/tests/PipelineSmoke.java"
ORT_DISABLE_TELEMETRY=1 java -Djava.awt.headless=true -cp "$classes:$classpath" com.llklkl.dreamlite.PipelineSmoke \
    "$1" "$2" "${3:-512}"
