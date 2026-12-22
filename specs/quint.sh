#!/bin/sh
# Runs the version of Quint that this repository uses. Requires Node.js, and Java for verification.
exec npx --yes @informalsystems/quint@0.35.0 "$@"
