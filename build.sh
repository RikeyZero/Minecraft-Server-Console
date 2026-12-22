#!/usr/bin/env bash
set -euo pipefail

# Convenience wrapper for bash users. Maven is the canonical build tool.
cd "$(dirname "$0")"
exec ./mvnw -B clean verify "$@"
