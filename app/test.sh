#!/bin/sh
# Desktop tests for the app's classes that need no Android (NowPlaying). Usage: app/test.sh
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
export PATH=/opt/homebrew/opt/openjdk@21/bin:$PATH
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT
javac -nowarn -d "$OUT" "$HERE/java/net/root2/airplay/NowPlaying.java" "$HERE/test/NowPlayingTest.java"
java -cp "$OUT" NowPlayingTest
