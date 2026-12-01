#!/bin/sh
# Runs the tracking unit tests WITHOUT Minecraft: compiles the pure-Java parts of the mod against tiny stubs
# (Gson, FabricLoader, KitDetector, logger). Needs a JDK (javac) 17+.   Usage:  sh tools/tracking-tests/run.sh
set -e
cd "$(dirname "$0")"
SRC=../../src/main/java/com/gtltagger
OUT=$(mktemp -d)
javac -d "$OUT" $(find stubs -name '*.java') \
  $SRC/gamemode/Gamemodes.java $SRC/tag/TierText.java $SRC/tag/TierResolver.java $SRC/data/*.java \
  $SRC/config/GTLTaggerConfig.java $SRC/config/DisplaySurface.java $SRC/config/TierNameFormat.java $SRC/config/LeftRightMode.java \
  $SRC/tracking/*.java TrackingTest.java ServiceTest.java
java -cp "$OUT" TrackingTest
java -cp "$OUT" com.gtltagger.tracking.ServiceTest
