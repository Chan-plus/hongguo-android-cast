#!/bin/bash
set -euo pipefail
OWN="$(cd "$(dirname "$0")/../.." && pwd)"
if [[ -n "${JAVA_HOME:-}" ]]; then
  JAVA="$JAVA_HOME/bin/java"; JAVAC="$JAVA_HOME/bin/javac"
elif [[ -x '/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin/javac' ]]; then
  JAVA='/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin/java'; JAVAC='/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin/javac'
else
  JAVA=java; JAVAC=javac
fi
JSON_JAR="${JSON_JAR:-$HOME/.m2/repository/com/vaadin/external/google/android-json/0.0.20131108.vaadin1/android-json-0.0.20131108.vaadin1.jar}"
TMP="$(mktemp -d -t hongguo-tv-enhancements.XXXXXX)"
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$TMP/classes"
SRC="$OWN/android/app/src/main/java/io/github/jackotom/hongguo/android"
"$JAVAC" --release 11 -encoding UTF-8 -cp "$JSON_JAR" -d "$TMP/classes" \
  "$SRC/PlaybackFallbackPolicy.java" \
  "$SRC/TvDownloadGroups.java" \
  "$SRC/UpdatePolicy.java" \
  "$OWN/android/tests/TvEnhancementsTest.java"
"$JAVA" -cp "$TMP/classes:$JSON_JAR" io.github.jackotom.hongguo.android.TvEnhancementsTest
