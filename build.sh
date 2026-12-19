#!/usr/bin/env bash
# Builds RoleExplorer.zip, ready to upload in IdentityIQ (Gear menu > Plugins > New).
#
# Usage:  IIQ_LIB=/path/to/identityiq/WEB-INF/lib ./build.sh
#
# IIQ_LIB must point at your IdentityIQ install's WEB-INF/lib folder (it holds identityiq.jar
# and the JAX-RS jar). The plugin is compiled for Java 8 bytecode so it runs on IIQ 8.x.
set -euo pipefail
cd "$(dirname "$0")"

: "${IIQ_LIB:?Set IIQ_LIB to your IdentityIQ WEB-INF/lib folder}"
VERSION=$(sed -n 's/.*version="\([^"]*\)".*/\1/p' manifest.xml | tail -1)

rm -rf build && mkdir -p build/classes build/plugin/lib
javac -nowarn --release 8 -encoding UTF-8 -d build/classes -cp "$IIQ_LIB/*" $(find src -name '*.java')
jar cf build/plugin/lib/role-explorer-${VERSION}.jar -C build/classes .

cp manifest.xml build/plugin/
cp -r ui import build/plugin/
(cd build/plugin && zip -qr ../RoleExplorer-${VERSION}.zip .)
echo "Built build/RoleExplorer-${VERSION}.zip"
