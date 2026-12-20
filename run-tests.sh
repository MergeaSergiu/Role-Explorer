#!/usr/bin/env bash
# Runs the Role Explorer test suite: Java unit tests (against test/stubs, no IdentityIQ needed)
# and the browser UI tests (needs Node 18+ and Google Chrome or Chromium).
set -euo pipefail
cd "$(dirname "$0")"
M=https://repo1.maven.org/maven2
LIB=test/.lib
mkdir -p "$LIB"
fetch() { [ -f "$LIB/$(basename "$1")" ] || curl -sSfL -o "$LIB/$(basename "$1")" "$M/$1"; }
fetch org/junit/platform/junit-platform-console-standalone/1.10.2/junit-platform-console-standalone-1.10.2.jar
fetch javax/ws/rs/javax.ws.rs-api/2.1.1/javax.ws.rs-api-2.1.1.jar
fetch commons-logging/commons-logging/1.2/commons-logging-1.2.jar
fetch org/glassfish/jersey/core/jersey-common/2.35/jersey-common-2.35.jar
fetch org/glassfish/hk2/external/jakarta.inject/2.6.1/jakarta.inject-2.6.1.jar
fetch jakarta/annotation/jakarta.annotation-api/1.3.5/jakarta.annotation-api-1.3.5.jar
fetch org/glassfish/hk2/osgi-resource-locator/1.0.3/osgi-resource-locator-1.0.3.jar

# Java uses ";" between classpath entries on Windows (Git Bash) and ":" elsewhere.
case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) SEP=";" ;; *) SEP=":" ;; esac

CP="test/.out"
for j in javax.ws.rs-api-2.1.1 commons-logging-1.2 jersey-common-2.35 jakarta.inject-2.6.1 jakarta.annotation-api-1.3.5 osgi-resource-locator-1.0.3; do
  CP="$CP$SEP$LIB/$j.jar"
done

echo "== Java unit tests"
rm -rf test/.out && mkdir -p test/.out
javac -nowarn -encoding UTF-8 -d test/.out -cp "$LIB/*" \
  $(find test/stubs src test/java -name '*.java')
java -jar "$LIB/junit-platform-console-standalone-1.10.2.jar" execute \
  -cp "$CP" \
  --select-package com.roleexplorer.rest --details=tree --disable-banner

echo "== UI tests"
[ -d test/ui/node_modules ] || (cd test/ui && npm install --silent)
node test/ui/ui.test.js
