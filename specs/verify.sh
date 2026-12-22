#!/bin/sh
# Verifies all specifications at the same time. Fails if a property does not hold.
set -eu
cd "$(dirname "$0")"
logs=$(mktemp -d)
trap 'rm -rf "$logs"' EXIT

# Installs Quint and the model checker first, so that the processes below do not do it concurrently
./quint.sh verify http/http1.qnt --inductive-invariant=inductive --invariant=safety

port=8830
running=

# start SPECIFICATION OPTIONS...
start() {
    spec=$1
    shift
    port=$((port + 1))
    ./quint.sh verify "$spec.qnt" --server-endpoint="localhost:$port" "$@" >"$logs/$port" 2>&1 &
    running="$running $!:$port:$spec"
}

for spec in http/server core/pool mysql/session postgres/session redis/session redis/cluster web/session; do
    start "$spec" --inductive-invariant=inductive --invariant=safety
done
# What happens in the end can only be checked by TLC
start http/server --backend=tlc --temporal=progress

failed=0
for entry in $running; do
    pid=${entry%%:*}
    rest=${entry#*:}
    if wait "$pid"; then
        echo "[ok] ${rest#*:}"
    else
        echo "[failed] ${rest#*:}"
        cat "$logs/${rest%%:*}"
        failed=1
    fi
done
exit "$failed"
