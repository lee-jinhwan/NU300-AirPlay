#!/bin/sh
# Desktop tests for the app's classes that need no Android (NowPlaying, Lrc). Usage: app/test.sh
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
export PATH=/opt/homebrew/opt/openjdk@21/bin:$PATH
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT
javac -nowarn -d "$OUT" "$HERE/java/net/root2/airplay/NowPlaying.java" "$HERE/java/net/root2/airplay/Lrc.java" \
  "$HERE/test/NowPlayingTest.java" "$HERE/test/LrcTest.java"
java -cp "$OUT" NowPlayingTest
java -cp "$OUT" LrcTest
