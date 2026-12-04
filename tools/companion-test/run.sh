#!/bin/sh
# Builds and runs the Linux test for the companion core. Needs gcc, javac, python3.
set -e
here=$(cd "$(dirname "$0")" && pwd)
src="$here/../../app/src/main/java/app/gamenative/companion/core"
out=$(mktemp -d)
gcc -O0 -o "$out/fakegame.exe" "$here/fakegame.c"
javac -d "$out/classes" "$src"/*.java "$here/CompanionCoreTest.java"
java -DbundledPacks="$here/../../app/src/main/assets/companion_packs" -cp "$out/classes" app.gamenative.companion.core.CompanionCoreTest "$out/fakegame.exe" "$here/packs"
