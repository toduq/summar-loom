#!/bin/sh
# Runs a single server and a cluster of three masters and three replicas until it is stopped:
# servers.sh DIRECTORY PORT CLUSTER_PORT
#
# The directory must contain the files of certificates.sh. Adding 1000 to a port gives the one for TLS.
# Servers that end are started again after some seconds, so that tests can stop them.
set -eu
cd "$1"
port=$2
cluster_port=$3

run() {
    mkdir -p "node-$1"
    (
        trap 'kill $server; exit' TERM INT
        while true; do
            redis-server --port "$1" --tls-port $(($1 + 1000)) --bind 127.0.0.1 127.0.0.2 --dir "$PWD/node-$1" \
                --tls-cert-file "$PWD/server.pem" --tls-key-file "$PWD/server.key" --tls-ca-cert-file "$PWD/ca.pem" \
                --tls-auth-clients no --save '' --appendonly no --requirepass secret --masterauth secret \
                --enable-debug-command yes $2 >>"node-$1/log" 2>&1 &
            server=$!
            wait $server || true
            sleep 6
        done
    ) &
    children="$children $!"
}

children=
trap 'kill $children; wait; exit' TERM INT
run "$port" ''
nodes=
for i in 0 1 2 3 4 5; do
    run $((cluster_port + i)) '--cluster-enabled yes --tls-cluster yes --cluster-node-timeout 2000 --repl-diskless-sync-delay 0'
    nodes="$nodes 127.0.0.1:$((cluster_port + 1000 + i))"
done

export REDISCLI_AUTH=secret
tls='--tls --cacert ca.pem'
for node in 127.0.0.1:$((port + 1000)) $nodes; do
    until redis-cli $tls -p "${node#*:}" PING 2>/dev/null | grep -q PONG; do
        sleep 0.2
    done
done
redis-cli -p "$port" ACL SETUSER test on '>secret' '~*' '&*' +@all >/dev/null
redis-cli $tls --cluster create $nodes --cluster-replicas 1 --cluster-yes >cluster.log
until [ "$(for node in $nodes; do redis-cli $tls -p "${node#*:}" CLUSTER INFO; done | grep -c cluster_state:ok)" = 6 ]; do
    sleep 0.2
done
touch ready
wait
