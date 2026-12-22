#!/bin/sh
# Regenerates the traces that the conformance tests replay. Run it after changing a specification.
set -eu
cd "$(dirname "$0")/.."

target=modules/summar-http-server/src/test/resources/traces/http1
rm -rf "$target"
mkdir -p "$target"
npx --yes @informalsystems/quint@0.35.0 run specs/http/http1.qnt \
    --backend=typescript --seed=1 --step=traceStep --max-samples=100 --n-traces=100 --max-steps=25 \
    --invariant=safety --out-itf="$target/{seq}.itf.json"
