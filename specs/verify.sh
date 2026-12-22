#!/bin/sh
# Verifies all specifications. Fails if a property does not hold.
set -eu
cd "$(dirname "$0")"

./quint.sh verify http/http1.qnt --inductive-invariant=inductive --invariant=safety
