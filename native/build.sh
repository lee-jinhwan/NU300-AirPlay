#!/bin/sh
# Build the engine (libshairport_sync.so) and NQPTP (libnqptp.so) with docker, into build/jniLibs.
# Usage: native/build.sh [extra "docker buildx build" options, e.g. --no-cache --progress=plain]
# DOCKER_CONTEXT_NAME: docker context to build on (default: the current one). OUT: output directory.
# The sources are copied to a local temporary directory first: docker cannot read the ._* files
# macOS keeps on network volumes ("failed to xattr"), and older BuildKit versions fail on a tar from stdin.
set -eu
ROOT=$(cd "$(dirname "$0")/.." && pwd)
OUT=${OUT:-$ROOT/build/jniLibs}
unset HTTPS_PROXY HTTP_PROXY https_proxy http_proxy ALL_PROXY all_proxy NODE_USE_ENV_PROXY
CTX=$(mktemp -d)
trap 'rm -rf "$CTX"' EXIT
(cd "$ROOT" && COPYFILE_DISABLE=1 tar --exclude '._*' --exclude @eaDir -cf "$CTX.tar" .dockerignore Dockerfile native)
tar -xf "$CTX.tar" -C "$CTX" && rm -f "$CTX.tar"
docker ${DOCKER_CONTEXT_NAME:+--context "$DOCKER_CONTEXT_NAME"} buildx build --platform linux/amd64 --target jnilibs \
  --output "type=local,dest=$OUT" "$@" "$CTX"
ls -l "$OUT"/armeabi-v7a/*.so
