#!/bin/sh
# Regenerates the traces that the conformance tests replay. Run it after changing a specification.
# The result depends only on the specification, so that CI can detect outdated traces.
set -eu
cd "$(dirname "$0")/.."

# generate SPECIFICATION MODULE STEPS
generate() {
    target=modules/$2/src/test/resources/traces/$(basename "$1")
    rm -rf "$target"
    mkdir -p "$target"
    ./specs/quint.sh run "specs/$1.qnt" \
        --backend=typescript --seed=1 --step=traceStep --max-samples=100 --n-traces=100 --max-steps="$3" \
        --invariant=safety --out-itf="$target/{seq}.itf.json"

    # Remove the metadata, which contains the time of the generation, and steps in which nothing happened
    node -e '
        const fs = require("fs");
        for (const file of process.argv.slice(1)) {
            const { vars, states } = JSON.parse(fs.readFileSync(file, "utf8"));
            fs.writeFileSync(file, JSON.stringify({ vars, states: states.filter(state => state.event !== "none") }) + "\n");
        }
    ' "$target"/*.itf.json
}

generate http/http1 summar-http-server 25
generate core/pool summar-core 60
generate mysql/session summar-mysql 40
generate postgres/session summar-postgres 40
generate redis/session summar-redis 40
generate redis/cluster summar-redis 40
generate web/session summar-web 40
