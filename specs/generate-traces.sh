#!/bin/sh
# Regenerates the traces that the conformance tests replay. Run it after changing a specification.
# The result depends only on the specification, so that CI can detect outdated traces.
set -eu
cd "$(dirname "$0")/.."

target=modules/summar-http-server/src/test/resources/traces/http1
rm -rf "$target"
mkdir -p "$target"
./specs/quint.sh run specs/http/http1.qnt \
    --backend=typescript --seed=1 --step=traceStep --max-samples=100 --n-traces=100 --max-steps=25 \
    --invariant=safety --out-itf="$target/{seq}.itf.json"

# Remove the metadata, which contains the time of the generation
node -e '
    const fs = require("fs");
    for (const file of process.argv.slice(1)) {
        const { vars, states } = JSON.parse(fs.readFileSync(file, "utf8"));
        fs.writeFileSync(file, JSON.stringify({ vars, states }) + "\n");
    }
' "$target"/*.itf.json
